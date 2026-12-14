package com.example

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertToneSynthesizer
import com.example.auto.TopRightAlertHudView
import com.example.phone.AboutScreen
import com.example.phone.ActiveBandBogeyTelemetryCard
import com.example.phone.HELP_GUIDE_TOPICS
import com.example.phone.PAYPAL_DONATE_URL
import com.example.phone.SUPPORT_EMAIL
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.BogeyTelemetryStatus
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.DriverMode
import com.example.state.GpsLossMuteState
import com.example.state.LaserJammerState
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RadarMuteReason
import com.example.state.ThreatBanner
import com.example.state.TrackedBogey
import com.example.state.UnidenAlert
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.trip.TripSessionTracker
import com.example.ui.theme.RadarHudTheme
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenAdapter
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class Step1115VerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetSharedTestState()
    }

    @After
    fun tearDown() {
        resetSharedTestState()
    }

    private fun resetSharedTestState() {
        RadarAppState.clearTransientLaserJammerState()
        RadarAppState.updateActiveNormalizedBogeys(emptyList())
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.setR8Muted(false, dispatchHardwareCommand = false)
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.UNIDEN_R8)
        RadarAppState.clearRoutingFallbackNotice()
    }

    // -------------------------------------------------------------------------
    // 1. R9W 8-Slot Parsing, <= 3 MHz & Gun-ID Dedupe, and Trailing-9th Guard
    // -------------------------------------------------------------------------

    @Test
    fun r9wEightSlotParsingAndDeduplication_keepsStrongestLockoutAndJamming() {
        // Slot 4 active (slot index 4 in 8-slot `&` frame) across both 4-slot antenna groups
        val slot5Only = "0&0&0&0&1,00,K,1,54,24.1410,R,1,&0&0&0"
        val parsedSingle = UnidenPacketParser.parseAlertPacket(
            slot5Only.toByteArray(StandardCharsets.US_ASCII)
        ) as UnidenPacketParser.ParsedR8Packet.Alert
        assertEquals(1, parsedSingle.allAlerts.size)
        assertEquals(RadarBand.K, parsedSingle.alert.band)
        assertEquals(24_141, parsedSingle.frequencyMhz)
        assertEquals(RadarDirection.REAR, parsedSingle.alert.direction)
        assertFalse(parsedSingle.laserJammerConnected)

        // Two duplicate K alerts within <= 3 MHz (24.1400 S2/40 vs 24.1420 S6/88 with slot 0 locked out code 3),
        // plus two duplicate LASER alerts with same Gun ID 16 (slot 2 DISARMED 01 vs slot 6 JAMMING 02 S5).
        val r9wEightSlotFrame = listOf(
            "1,00,K,2,40,24.1400,F,3",       // slot 0: locked out (3), weaker
            "0",                              // slot 1
            "1,01,LASER,3,80,16,F,1,0",       // slot 2: Gun 16, DISARMED (01), weaker
            "0",                              // slot 3
            "1,00,K,6,88,24.1420,R,1,",       // slot 4: stronger K within 2 MHz + trailing empty 9th field
            "0",                              // slot 5
            "1,02,LASER,7,127,16,R,1,0",      // slot 6: Gun 16, JAMMING (02), stronger
            "1,00,KA,4,70,34.7120,F,1"        // slot 7: Ka distinct slot
        ).joinToString("&")

        val parsedMulti = UnidenPacketParser.parseAlertPacket(
            r9wEightSlotFrame.toByteArray(StandardCharsets.US_ASCII)
        ) as UnidenPacketParser.ParsedR8Packet.Alert

        assertEquals(3, parsedMulti.allAlerts.size)

        val kAlert = parsedMulti.allAlerts[0]
        val kMeta = parsedMulti.allSlotMetadata[0]
        assertEquals(RadarBand.K, kAlert.band)
        assertEquals(6, kAlert.signalBars)
        assertEquals(24_142, kAlert.frequencyMhz)
        assertEquals(RadarDirection.REAR, kAlert.direction)
        assertTrue("Duplicate merge must preserve hardware lockout (code 3)", kAlert.isMuted)
        assertEquals(3, kMeta.hardwareMuteCode)
        assertEquals(RadarMuteReason.LOCKOUT, kAlert.hardwareMuteReason)
        assertFalse("Radar slot trailing empty 9th field must NEVER set laserJammerConnected", kMeta.laserJammerConnected)

        val laserAlert = parsedMulti.allAlerts[1]
        val laserMeta = parsedMulti.allSlotMetadata[1]
        assertEquals(RadarBand.LASER, laserAlert.band)
        assertEquals(RadarDirection.REAR, laserAlert.direction)
        assertTrue(laserMeta.laserJammerConnected)
        assertEquals(LaserJammerState.JAMMING, laserMeta.laserJammerState)
        assertEquals(16, laserMeta.laserGunIdCode)
        assertEquals("LIDAR #16", laserMeta.laserGunName)

        val kaAlert = parsedMulti.allAlerts[2]
        assertEquals(RadarBand.KA, kaAlert.band)
        assertEquals(34_712, kaAlert.frequencyMhz)
        assertEquals(4, kaAlert.signalBars)

        // Normalized bogeys keep trailing-comma safety for radar slots 0 & 4
        val radarTrailingComma = "1,00,K,4,60,24.1500,F,1,&0&0&0&1,00,KA,5,80,34.7000,R,1,&0&0&0"
        val normalizedRadarOnly = UnidenPacketParser.parseNormalizedBogeyFrame(
            radarTrailingComma.toByteArray(StandardCharsets.US_ASCII),
            DetectorCapabilities.UNIDEN_R9
        )
        assertEquals(2, normalizedRadarOnly.size)
        assertTrue(normalizedRadarOnly.none { it.laserJammerConnected })
        assertTrue(normalizedRadarOnly.all { it.laserJammerState == LaserJammerState.NONE })
    }

    // -------------------------------------------------------------------------
    // 2. 9-Field LASER Jammer Frames, Gun ID & DragonEye Collapse
    // -------------------------------------------------------------------------

    @Test
    fun nineFieldLaserJammerFrames_extractStatesDirectionsAndDragonEyeCollapse() {
        val jammingFrame = "1,02,LASER,5,127,16,F,1,0"
        val disarmedFrame = "1,01,LASER,5,127,16,R,1,0"
        val radar9FieldShouldBeIgnored = "1,00,K,5,90,24.1500,F,1,"

        val jammingBogeys = UnidenPacketParser.parseNormalizedBogeyFrame(
            jammingFrame.toByteArray(StandardCharsets.US_ASCII),
            DetectorCapabilities.UNIDEN_R9
        )
        assertEquals(1, jammingBogeys.size)
        assertEquals(RadarBand.LASER, jammingBogeys[0].band)
        assertEquals(RadarDirection.FRONT, jammingBogeys[0].direction)
        assertTrue(jammingBogeys[0].laserJammerConnected)
        assertEquals(LaserJammerState.JAMMING, jammingBogeys[0].laserJammerState)
        assertEquals(16, jammingBogeys[0].laserGunIdCode)
        assertEquals("LIDAR #16", jammingBogeys[0].laserGunName)
        assertFalse(jammingBogeys[0].isMuted)

        val disarmedBogeys = UnidenPacketParser.parseNormalizedBogeyFrame(
            disarmedFrame.toByteArray(StandardCharsets.US_ASCII),
            DetectorCapabilities.UNIDEN_R9
        )
        assertEquals(1, disarmedBogeys.size)
        assertEquals(RadarDirection.REAR, disarmedBogeys[0].direction)
        assertTrue(disarmedBogeys[0].laserJammerConnected)
        assertEquals(LaserJammerState.DISARMED, disarmedBogeys[0].laserJammerState)
        assertFalse("01 in LASER slot field[1] means DISARMED, not audio muted", disarmedBogeys[0].isMuted)

        val radarTrailing = UnidenPacketParser.parseNormalizedBogeyFrame(
            radar9FieldShouldBeIgnored.toByteArray(StandardCharsets.US_ASCII),
            DetectorCapabilities.UNIDEN_R9
        )
        assertEquals(1, radarTrailing.size)
        assertFalse(radarTrailing[0].laserJammerConnected)
        assertEquals(LaserJammerState.NONE, radarTrailing[0].laserJammerState)

        // DragonEye variants collapse strictly to "DragonEye"
        assertEquals("DragonEye", UnidenPacketParser.resolveLaserGunDisplayName("DragonEye PL-3"))
        assertEquals("DragonEye", UnidenPacketParser.resolveLaserGunDisplayName("DRAGON EYE"))
        assertEquals("DragonEye", UnidenPacketParser.resolveLaserGunDisplayName("DE Compact"))
        assertEquals("DragonEye", UnidenPacketParser.resolveLaserGunDisplayName("DE-Laser"))
        assertEquals("ProLaser III", UnidenPacketParser.resolveLaserGunDisplayName("ProLaser III"))
        assertEquals("LIDAR #16", UnidenPacketParser.resolveLaserGunDisplayName("16"))
        assertNull(UnidenPacketParser.resolveLaserGunDisplayName("0"))
        assertNull(UnidenPacketParser.resolveLaserGunDisplayName("00"))

        val dragonFrame = "1,02,LASER,5,127,DragonEye PL-3,F,1,0"
        val dragonBogeys = UnidenPacketParser.parseNormalizedBogeyFrame(
            dragonFrame.toByteArray(StandardCharsets.US_ASCII),
            DetectorCapabilities.UNIDEN_R9
        )
        assertEquals("DragonEye", dragonBogeys.single().laserGunName)
    }

    // -------------------------------------------------------------------------
    // 3. MRCD +5000, BTreqMMEM:0 Unlock, Ka/Laser/POP Protection & Dual Prefixes
    // -------------------------------------------------------------------------

    @Test
    fun mrcdPlus5000MmemUnlockProtectedBandsAndDualCommandResponses_workCorrectly() {
        // MRCD +5000 offset for both lock (BTreqMMEM:1) and unlock (BTreqMMEM:0)
        assertEquals(
            "BTreqMMEM:1,24150",
            UnidenPacketParser.buildR8wAddMuteMemoryCommand(24.1500, RadarBand.K)!!.toString(StandardCharsets.UTF_8)
        )
        assertEquals(
            "BTreqMMEM:1,29150",
            UnidenPacketParser.buildR8wAddMuteMemoryCommand(24.1500, RadarBand.MRCD)!!.toString(StandardCharsets.UTF_8)
        )
        assertEquals(
            "BTreqMMEM:0,24150",
            UnidenPacketParser.buildR8wRemoveMuteMemoryCommand(24.1500, RadarBand.K)!!.toString(StandardCharsets.UTF_8)
        )
        assertEquals(
            "BTreqMMEM:0,29150",
            UnidenPacketParser.buildR8wRemoveMuteMemoryCommand(24.1500, RadarBand.MRCD)!!.toString(StandardCharsets.UTF_8)
        )

        // Ka, Laser, and POP permanently protected from BTreqMMEM lock and unlock
        listOf(RadarBand.KA, RadarBand.LASER, RadarBand.POP).forEach { protectedBand ->
            assertNull(UnidenPacketParser.buildR8wAddMuteMemoryCommand(34.7000, protectedBand))
            assertNull(UnidenPacketParser.buildR8wRemoveMuteMemoryCommand(34.7000, protectedBand))
            assertTrue(
                UnidenPacketParser.buildAddMuteMemoryCommandsForProfile(
                    "Uniden R9w Native (6EB675AB)",
                    34.7000,
                    protectedBand
                ).isEmpty()
            )
            assertTrue(
                UnidenPacketParser.buildRemoveMuteMemoryCommandsForProfile(
                    "Uniden R9w Native (6EB675AB)",
                    34.7000,
                    protectedBand
                ).isEmpty()
            )
        }

        // Adapter-level sendCommand verification for MRCD lock/unlock + protected band refusal
        val sentFrames = mutableListOf<Pair<String, String>>()
        val adapter = UnidenAdapter(
            initialModel = UnidenDetectorModel.R9,
            activeProfileLabel = "Uniden R9w Native (6EB675AB)",
            bleCommandTransport = { frames, label ->
                frames.forEach { sentFrames.add(label to String(it, StandardCharsets.UTF_8)) }
                true
            }
        )
        assertTrue(adapter.sendCommand(DetectorCommand.AddMuteMemory(24.1500, RadarBand.MRCD)))
        assertTrue(adapter.sendCommand(DetectorCommand.RemoveMuteMemory(24.1500, RadarBand.MRCD)))
        assertFalse(adapter.sendCommand(DetectorCommand.AddMuteMemory(34.7000, RadarBand.KA)))
        assertFalse(adapter.sendCommand(DetectorCommand.RemoveMuteMemory(34.7000, RadarBand.KA)))
        assertFalse(adapter.sendCommand(DetectorCommand.AddMuteMemory(24.1500, RadarBand.LASER)))
        assertFalse(adapter.sendCommand(DetectorCommand.RemoveMuteMemory(24.1500, RadarBand.POP)))

        assertEquals(
            listOf("BTreqMMEM:1,29150", "BTreqMMEM:0,29150"),
            sentFrames.map { it.second }
        )

        // Dual response prefix decoding: BTdnGDEND / BTdnSDEND alongside RDrptMUTE / RDrptMMEM
        val btdnQuietRefusal = UnidenPacketParser.parseCommandResponse(
            "BTdnGDEND:1=0".toByteArray(StandardCharsets.UTF_8)
        )
        assertTrue(btdnQuietRefusal.isMuteReport)
        assertTrue(btdnQuietRefusal.isMuteRefused)
        assertNull(btdnQuietRefusal.reportedMuted)
        assertEquals("BTdnGDEND", btdnQuietRefusal.responsePrefix)

        val rdrptMmemUnlock = UnidenPacketParser.parseCommandResponse(
            "RDrptMMEM:0=1,29150".toByteArray(StandardCharsets.UTF_8)
        )
        assertTrue(rdrptMmemUnlock.isMmemReport)
        assertTrue(rdrptMmemUnlock.mmemUnlock)
        assertEquals(1, rdrptMmemUnlock.mmemResultCode)
        assertEquals(29_150, rdrptMmemUnlock.reportedMmemFreqMhz)
        assertEquals("RDrptMMEM", rdrptMmemUnlock.responsePrefix)

        val btdnSmemAdd = UnidenPacketParser.parseCommandResponse(
            "BTdnSDEND:1=1,24150".toByteArray(StandardCharsets.UTF_8)
        )
        assertTrue(btdnSmemAdd.isMmemReport)
        assertFalse(btdnSmemAdd.mmemUnlock)
        assertEquals(1, btdnSmemAdd.mmemResultCode)
        assertEquals(24_150, btdnSmemAdd.reportedMmemFreqMhz)
        assertEquals("BTdnSDEND", btdnSmemAdd.responsePrefix)

        // Unprompted 4=1 (Receive-Only) and RX-only 3=1 (physical button re-arm) updates via adapter
        val cmdRespCharUuid = UUID.fromString("5987b4ef-0000-1000-8000-00805f9b34fb")
        val reportedEvents = mutableListOf<Pair<LaserJammerState?, Boolean>>()
        adapter.onLaserJammerModeReport = { state, rearmed ->
            reportedEvents.add(state to rearmed)
        }
        assertTrue(
            adapter.onBleNotification(
                characteristicUuid = cmdRespCharUuid,
                bytes = "BTdnGDEND:4=1".toByteArray(StandardCharsets.UTF_8)
            )
        )
        assertEquals(LaserJammerState.RECEIVE_ONLY, adapter.hardwareJammerMode.value)
        assertEquals(LaserJammerState.RECEIVE_ONLY to false, reportedEvents.last())

        // Physical detector button re-arms (3=1) -> clears RECEIVE_ONLY back to NONE (RX-only)
        assertTrue(
            adapter.onBleNotification(
                characteristicUuid = cmdRespCharUuid,
                bytes = "RDrptMUTE:3=1".toByteArray(StandardCharsets.UTF_8)
            )
        )
        assertEquals(LaserJammerState.NONE, adapter.hardwareJammerMode.value)
        assertEquals(null to true, reportedEvents.last())

        adapter.disconnect()
    }

    // -------------------------------------------------------------------------
    // 4. One-Way Disarm Invariant (BTreqMUTE:4 Only; Zero BTreqMUTE:3 / Re-Arm)
    // -------------------------------------------------------------------------

    @Test
    fun oneWayLaserJammerDisarm_emitsBtreqMute4AndZeroBtreqMute3OrReArmAnywhereInMainSource() {
        val sentCommands = mutableListOf<String>()
        val adapter = UnidenAdapter(
            initialModel = UnidenDetectorModel.R9,
            activeProfileLabel = "Uniden R9w Native (6EB675AB)",
            bleCommandTransport = { frames, _ ->
                frames.forEach { sentCommands.add(String(it, StandardCharsets.UTF_8)) }
                true
            }
        )
        assertTrue(adapter.sendCommand(DetectorCommand.DisarmLaserJammer))
        assertEquals(listOf("BTreqMUTE:4"), sentCommands)

        // Static source scan of app/src/main verifying safety invariant:
        // zero outbound BTreqMUTE:3 writes anywhere and zero Re-Arm jammer UI/command actions.
        val mainSrcDir = locateMainSourceDir()
        assertNotNull("Could not locate app/src/main directory for safety invariant scan", mainSrcDir)
        val kotlinAndXmlFiles = mainSrcDir!!.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
            .toList()
        assertTrue(kotlinAndXmlFiles.isNotEmpty())

        val violations = mutableListOf<String>()
        val forbiddenOutboundPattern = Regex("""BTreqMUTE\s*:\s*3""")
        val forbiddenCodeReArmPattern = Regex(
            """jammer_action_rearm|jammer_rearm|rearmJammer|ReArmJammer|sendReArm|DetectorCommand\.ReArm|"(?:RE-ARM|Re-Arm(?:\s+Jammer)?|Re-arm\s+Jammer|Rearm\s+Jammer)""""
        )
        val forbiddenXmlReArmPattern = Regex(
            """jammer_action_rearm|>\s*(?:RE-ARM|Re-Arm(?:\s+Jammer)?|Re-arm\s+Jammer|Rearm\s+Jammer)\s*<"""
        )
        kotlinAndXmlFiles.forEach { file ->
            val rawText = file.readText()
            if (forbiddenOutboundPattern.containsMatchIn(rawText)) {
                violations.add("${file.name} contains BTreqMUTE:3")
            }
            if (file.extension == "kt") {
                val strippedComments = rawText
                    .replace(Regex("""/\*[\s\S]*?\*/"""), "")
                    .lines()
                    .filterNot { it.trimStart().startsWith("//") }
                    .joinToString("\n")
                if (forbiddenCodeReArmPattern.containsMatchIn(strippedComments)) {
                    violations.add("${file.name} contains forbidden Re-Arm command/UI token")
                }
            } else if (forbiddenXmlReArmPattern.containsMatchIn(rawText)) {
                violations.add("${file.name} contains forbidden Re-Arm XML string")
            }
        }
        assertTrue("Safety invariant violation(s): $violations", violations.isEmpty())
    }

    // -------------------------------------------------------------------------
    // 5. Returning-Lockout (1 -> 3) Anti-Flash Cache & Quiet-Ride Mute-TX Block
    // -------------------------------------------------------------------------

    @Test
    fun returningLockoutAntiFlashCacheAndQuietRideMuteTxBlock_holdWithoutBleWriteOrFlash() {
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
            RadarAppState.updateSettings(
                RadarHudSettings(
                    autoLockoutsEnabled = true,
                    bsmFilterEnabled = false,
                    lowSpeedQuietMph = 0,
                    silentLowLevelAlerts = false,
                    autoAiR8ThreatSummary = false
                )
            )
            RadarAppState.updateLocation(
                android.location.Location("test").apply {
                    latitude = 34.05
                    longitude = -118.25
                    speed = 18f
                }
            )

            // 5a. K-band hardware lockout (code 3) promoted past 1,500 ms debounce -> brief drop -> returning code 1 within 1,250 ms & <= 3 MHz
            val kLockoutBogey = Bogey(
                id = "r9_K_24150_FRONT",
                band = RadarBand.K,
                frequencyMhz = 24_150,
                signalStrength = 4,
                direction = RadarDirection.FRONT,
                isPriority = true,
                isMuted = true,
                hardwareMuteCode = 3
            )
            coordinator.handleBogeyFrame(
                bogeys = listOf(kLockoutBogey),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R9,
                nowMs = 10_000L
            ) {}
            coordinator.handleBogeyFrame(
                bogeys = listOf(kLockoutBogey),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R9,
                nowMs = 11_600L
            ) {}
            assertEquals(3, RadarAppState.activeRadarAlert.value?.hardwareMuteCode)

            // Drop signal briefly then return with unmuted hardwareMuteCode = 1 at 24.152 GHz (+2 MHz) within 1,250 ms of 11_600L
            coordinator.handleBogeyFrame(
                bogeys = emptyList(),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R9,
                nowMs = 12_100L
            ) {}
            val kReturningUnmuted = kLockoutBogey.copy(
                frequencyMhz = 24_152,
                isMuted = false,
                hardwareMuteCode = 1
            )
            coordinator.handleBogeyFrame(
                bogeys = listOf(kReturningUnmuted),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R9,
                nowMs = 12_700L
            ) {}
            val heldK = RadarAppState.activeRadarAlert.value
            assertNotNull(heldK)
            assertTrue("Returning K lockout within 1,250 ms & <= 3 MHz must stay locked out", heldK!!.isMuted)
            assertEquals(3, heldK.hardwareMuteCode)
            assertEquals(RadarMuteReason.LOCKOUT, heldK.hardwareMuteReason)

            // After > 1,250 ms from last code=3 observation (11_600L -> 13_000L = 1,400 ms), returning code 1 stays unmuted
            coordinator.handleBogeyFrame(
                bogeys = emptyList(),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R9,
                nowMs = 12_900L
            ) {}
            coordinator.handleBogeyFrame(
                bogeys = listOf(kReturningUnmuted),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R9,
                nowMs = 13_000L
            ) {}
            val expiredK = RadarAppState.activeRadarAlert.value
            assertNotNull(expiredK)
            assertFalse("Returning K code 1 after > 1,250 ms must promote unmuted", expiredK!!.isMuted)
            assertEquals(1, expiredK.hardwareMuteCode)

            // Ka, Laser, and POP are strictly exempt from returning-lockout anti-flash cache
            val kaBogeyCode3 = Bogey(
                id = "ka_34700",
                band = RadarBand.KA,
                frequencyMhz = 34_700,
                signalStrength = 6,
                direction = RadarDirection.FRONT,
                isPriority = true,
                isMuted = true,
                hardwareMuteCode = 3
            )
            coordinator.handleBogeyFrame(
                bogeys = listOf(kaBogeyCode3),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R9,
                nowMs = 20_000L
            ) {}
            coordinator.handleBogeyFrame(
                bogeys = emptyList(),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R9,
                nowMs = 20_100L
            ) {}
            coordinator.handleBogeyFrame(
                bogeys = listOf(kaBogeyCode3.copy(isMuted = false, hardwareMuteCode = 1)),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R9,
                nowMs = 20_300L
            ) {}
            val liveKa = RadarAppState.activeRadarAlert.value
            assertNotNull(liveKa)
            assertFalse("Ka must remain permanently exempt from returning-lockout cache", liveKa!!.isMuted)
            assertEquals(1, liveKa.hardwareMuteCode)

            // 5b. Quiet-Ride (hardwareMuteCode == 6) mute-TX block on UnidenAdapter & UnidenTelemetryCoordinator
            txCommands.clear()
            RadarAppState.updateGpsLossMuteState(
                GpsLossMuteState(
                    isGpsLost = true,
                    isMutedForGpsLoss = true,
                    matchedZoneLabel = "Test Garage"
                )
            )
            val quietRideK = Bogey(
                id = "r9_K_24180_QR",
                band = RadarBand.K,
                frequencyMhz = 24_180,
                signalStrength = 5,
                direction = RadarDirection.FRONT,
                isPriority = true,
                isMuted = true,
                hardwareMuteCode = 6
            )
            coordinator.handleBogeyFrame(
                bogeys = listOf(quietRideK),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R9,
                nowMs = 30_000L
            ) {}
            assertTrue(
                "GPS-Loss mute TX must be blocked when priority alert is already Quiet-Ride muted (code 6)",
                txCommands.none { it == DetectorCommand.Mute }
            )

            val adapterTxFrames = mutableListOf<String>()
            val adapter = UnidenAdapter(
                initialModel = UnidenDetectorModel.R9,
                activeProfileLabel = "Uniden R9w Native (6EB675AB)",
                bleCommandTransport = { frames, _ ->
                    frames.forEach { adapterTxFrames.add(String(it, StandardCharsets.UTF_8)) }
                    true
                }
            )
            adapter.onBleNotification(
                UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                "1,00,K,4,80,24.1600,F,6&0&0&0".toByteArray(StandardCharsets.US_ASCII)
            )
            assertFalse(
                "UnidenAdapter must suppress BTreqMUTE:1 TX when active priority alert has Quiet-Ride (6)",
                adapter.sendCommand(DetectorCommand.Mute)
            )
            assertTrue(adapterTxFrames.isEmpty())
            adapter.disconnect()
        } finally {
            coordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 6. R4/R4W Arrow Omission, Minor-Bogey Row Behavior, AA HUD & Cockpit Cards
    // -------------------------------------------------------------------------

    @Test
    fun r4wArrowOmissionLaserJammerUiStateMachineAndHeaderFit_workAcrossAaAndPhoneCockpit() {
        // 6a. R4W adapter strips arrows (`RadarDirection.UNKNOWN`) on both radar & laser while preserving jammer/Gun ID
        val r4Adapter = UnidenAdapter(
            initialModel = UnidenDetectorModel.R4,
            initialAdvertisedName = "R4W@1234",
            activeProfileLabel = "Uniden R8w Native (6EB675AB)"
        )
        assertFalse(r4Adapter.capabilities.supportsArrows)
        assertTrue(
            r4Adapter.onBleNotification(
                UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                "1,02,LASER,5,127,16,F,1,0&1,00,K,3,50,24.1500,R,1".toByteArray(StandardCharsets.US_ASCII)
            )
        )
        val r4Bogeys = r4Adapter.activeBogeys
        assertEquals(2, r4Bogeys.size)
        assertTrue(r4Bogeys.all { it.direction == RadarDirection.UNKNOWN })
        assertTrue(r4Bogeys[0].laserJammerConnected)
        assertEquals(LaserJammerState.JAMMING, r4Bogeys[0].laserJammerState)
        assertEquals("LIDAR #16", r4Bogeys[0].laserGunName)
        r4Adapter.disconnect()

        // 6b. TopRightAlertHudView: R4W omits left arrow pod AND minor-bogey miniArrowView (child 1),
        // while keeping laser jammer badge + Gun ID + DISARM -> MUTE control visible.
        val hudView = TopRightAlertHudView(context)
        val trackedLaser = TrackedBogey(
            key = "laser_16",
            alertId = "laser_16",
            band = RadarBand.LASER,
            frequencyGhz = null,
            direction = RadarDirection.FRONT, // Must still stay hidden on R4W!
            signalBars = 8,
            maxBars = 8,
            status = BogeyTelemetryStatus.LIVE_THREAT,
            isPriority = true
        )
        val trackedSecondaryK = TrackedBogey(
            key = "K_24150",
            alertId = "K_24150",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            direction = RadarDirection.REAR, // Must be omitted on R4W minor bogey row!
            signalBars = 4,
            maxBars = 8,
            status = BogeyTelemetryStatus.LIVE_THREAT,
            isPriority = false
        )
        var disarmCalls = 0
        var muteCalls = 0
        hudView.onDisarmLaserJammer = { disarmCalls++ }
        hudView.onMuteAlert = { muteCalls++ }

        hudView.updateRadarBogeys(
            isDetectorConnected = true,
            activeBogeys = listOf(trackedLaser, trackedSecondaryK),
            isNight = true,
            capabilities = DetectorCapabilities.UNIDEN_R4,
            laserJammerConnected = true,
            laserJammerState = LaserJammerState.JAMMING,
            laserGunIdCode = 16,
            laserGunName = "DragonEye PL-3"
        )
        assertFalse("R4W must hide V1 arrow pod", hudView.isArrowPodVisible)
        assertTrue(hudView.isShowingLaserJammerRow)
        assertEquals("JAMMING", hudView.laserJammerStatusText)
        assertEquals("DragonEye", hudView.laserGunLabelText)
        assertTrue(hudView.isShowingDisarmAction)
        assertEquals("DISARM", hudView.laserJammerActionText)

        // Inspect secondary bogey row minor arrow view (index 1 inside SecondaryBogeyRowView)
        val minorRow = findSecondaryBogeyRows(hudView).first()
        assertEquals(View.VISIBLE, minorRow.visibility)
        val minorArrowView = minorRow.getChildAt(1) as TextView
        assertEquals("R4W minor-bogey arrow must stay View.GONE", View.GONE, minorArrowView.visibility)

        // Tap-anywhere while JAMMING dispatches one-way disarm and optimistically transitions UI to DISARMED + MUTE
        assertTrue(hudView.handlePrimaryCardTap())
        assertEquals(1, disarmCalls)
        assertEquals(LaserJammerState.DISARMED, hudView.activeLaserJammerState)
        assertEquals("DISARMED", hudView.laserJammerStatusText)
        assertTrue(hudView.isShowingMuteActionChip)
        assertEquals("MUTE", hudView.laserJammerActionText)

        // Tapping again once DISARMED triggers MUTE (never Re-Arm)
        assertFalse(hudView.handlePrimaryCardTap())
        assertEquals(1, muteCalls)
        assertEquals(1, disarmCalls)

        // RECEIVE_ONLY renders compact "RCV ONLY" on compact low-DPI 720p Android Auto width
        hudView.setCompactLowDpiMode(true)
        hudView.updateRadarBogeys(
            isDetectorConnected = true,
            activeBogeys = listOf(trackedLaser),
            isNight = true,
            capabilities = DetectorCapabilities.UNIDEN_R9,
            laserJammerConnected = true,
            laserJammerState = LaserJammerState.RECEIVE_ONLY,
            laserGunIdCode = 16,
            laserGunName = "LIDAR #16"
        )
        hudView.measure(
            View.MeasureSpec.makeMeasureSpec(hudView.maxCardWidthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        hudView.layout(0, 0, hudView.measuredWidth, hudView.measuredHeight)
        assertTrue("R9W must display V1 arrow pod", hudView.isArrowPodVisible)
        assertEquals("RCV ONLY", hudView.laserJammerStatusText)
        assertEquals("MUTE", hudView.laserJammerActionText)

        // R9W secondary bogey row illuminates mini arrow when supportsArrows == true
        hudView.updateRadarBogeys(
            isDetectorConnected = true,
            activeBogeys = listOf(trackedLaser, trackedSecondaryK),
            isNight = true,
            capabilities = DetectorCapabilities.UNIDEN_R9,
            laserJammerConnected = true,
            laserJammerState = LaserJammerState.DISARMED,
            laserGunName = "LIDAR #16"
        )
        val r9MinorRow = findSecondaryBogeyRows(hudView).first()
        val r9MinorArrowView = r9MinorRow.getChildAt(1) as TextView
        assertEquals(View.VISIBLE, r9MinorArrowView.visibility)

        // CONFIRMED + IO HIT • 10s width fit under compact 720p layout without mid-word clip
        hudView.updateBanner(
            ThreatBanner(
                id = "io_conf",
                title = "Ka 34.712 • Ahead",
                subtitle = "Signal 7/8",
                isRadar = true,
                isCritical = true,
                isSilent = false,
                radarBand = RadarBand.KA,
                radarFrequencyGhz = 34.712,
                radarSignalBars = 7,
                radarMaxBars = 8,
                radarDirection = RadarDirection.FRONT,
                isInstantOnHit = true,
                isGhostTail = true,
                ghostTailRemainingSec = 10,
                isCorrelatedThreat = true
            ),
            isNight = true
        )
        hudView.measure(
            View.MeasureSpec.makeMeasureSpec(hudView.maxCardWidthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        assertTrue(hudView.isShowingConfirmedThreat)
        assertTrue(hudView.isShowingIoHitBadge)
        assertTrue(hudView.confirmedThreatBadgeText in setOf("CONFIRMED", "CONF", "✓"))
        assertTrue(hudView.ioHitBadgeText in setOf("IO HIT • 10s", "IO • 10s"))

        // 6c. Phone Cockpit ActiveBandBogeyTelemetryCard: R4W omits arrow pills on bogey rows while preserving jammer strip & Gun ID
        val normLaserR4 = Bogey(
            id = "laser_16",
            band = RadarBand.LASER,
            frequencyMhz = null,
            signalStrength = 8,
            direction = RadarDirection.UNKNOWN,
            isPriority = true,
            laserJammerConnected = true,
            laserJammerState = LaserJammerState.JAMMING,
            laserGunIdCode = 16,
            laserGunName = "DragonEye PL-3"
        )
        composeRule.setContent {
            RadarHudTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ActiveBandBogeyTelemetryCard(
                        connectionState = UnidenConnectionState.Connected("R4W@1234", "AA:BB:CC:DD:EE:FF"),
                        isMuted = false,
                        trackedBogeys = listOf(trackedLaser, trackedSecondaryK),
                        lastHitRecord = null,
                        automationState = UnidenAutomationState(),
                        settings = RadarHudSettings(),
                        currentSpeedMph = 55.0,
                        activeMuteRemainingSec = 0,
                        onPruneStaleBogeys = {},
                        onMuteBogey = {},
                        onLockoutActive = {},
                        onCycleR8Mode = {},
                        onOpenDevices = {},
                        onOpenDiagnostics = {},
                        detectorCapabilities = DetectorCapabilities.UNIDEN_R4,
                        normalizedBogeys = listOf(normLaserR4),
                        laserJammerState = LaserJammerState.JAMMING
                    )
                }
            }
        }
        composeRule.onNodeWithTag("cockpit_laser_jammer_strip").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("cockpit_laser_jammer_status_badge", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("cockpit_laser_jammer_disarm_button").assertIsDisplayed()
        composeRule.onNodeWithText("DragonEye", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("bogey_direction_pill_front").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("bogey_direction_pill_rear").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("bogey_direction_pill_unknown").fetchSemanticsNodes().size)
    }

    // -------------------------------------------------------------------------
    // 7. Build 85 AboutScreen Supporter Card, Version Pill, Help Guide & Spoiler Audit
    // -------------------------------------------------------------------------

    @Test
    fun aboutScreenBuild85SupporterCardVersionPillAndR9wHelpStrings_stayIntactAndSpoilerFree() {
        assertEquals("radarhud@gmail.com", SUPPORT_EMAIL)
        assertTrue(PAYPAL_DONATE_URL.contains("radarhud%40gmail.com"))

        // Verify Help Guide 11.14e subtitles & 11.15c-2 R9W/jammer strings are clean and spoiler-free
        val r9wStrings = listOf(
            R.string.about_help_setup_subtitle,
            R.string.about_help_garage_subtitle,
            R.string.about_help_heatmap_subtitle,
            R.string.about_help_settings_subtitle,
            R.string.about_help_r9w_jammer_title,
            R.string.about_help_r9w_jammer_badge,
            R.string.about_help_r9w_jammer_summary,
            R.string.about_help_r9w_jammer_b1,
            R.string.about_help_r9w_jammer_b2,
            R.string.about_help_r9w_jammer_b3
        )
        val spoilers = listOf("diagnostics", "7-tap", "seven tap", "seven-tap", "easter egg", "debug menu", "secret tap")
        r9wStrings.forEach { resId ->
            val value = context.getString(resId)
            assertTrue(value.isNotBlank())
            val lower = value.lowercase()
            spoilers.forEach { spoiler ->
                assertFalse("Spoiler '$spoiler' leaked in string $resId: $value", lower.contains(spoiler))
            }
        }
        assertEquals(7, HELP_GUIDE_TOPICS.size)

        // Render AboutScreen and confirm Supporter card + single-word "Version" pill render cleanly
        composeRule.setContent {
            RadarHudTheme {
                AboutScreen(
                    isExpandedWidth = false,
                    hasMarkedSupportGiven = false,
                    onMarkSupportGiven = {}
                )
            }
        }
        composeRule.onNodeWithTag("about_version_row").assertIsDisplayed()
        composeRule.onNodeWithText("Version").assertIsDisplayed()
        if (!BuildConfig.IS_PLAY_STORE) {
            composeRule.onNodeWithTag("about_support_project_card").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("about_support_paypal_button").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("about_support_zelle_button").performScrollTo().assertIsDisplayed()
        }
    }

    // -------------------------------------------------------------------------
    // 8. Conditional Replay of `app/src/test/resources/uniden_vectors/`
    // -------------------------------------------------------------------------

    @Test
    fun unidenVectorsDirectoryReplay_parsesAllVectorsCleanlyWhenPresent() {
        val candidates = listOf(
            File("src/test/resources/uniden_vectors"),
            File("app/src/test/resources/uniden_vectors")
        )
        val vectorDir = candidates.firstOrNull { it.exists() && it.isDirectory } ?: return
        val vectorFiles = vectorDir.walkTopDown().filter { it.isFile }.toList()
        if (vectorFiles.isEmpty()) return

        vectorFiles.forEach { file ->
            file.readLines().forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val bytes = line.toByteArray(StandardCharsets.US_ASCII)
                val valid = UnidenPacketParser.validateUnidenFrame(bytes)
                assertTrue("Vector line in ${file.name} failed validation: $line", valid)
                UnidenPacketParser.parseAlertPacket(bytes)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun locateMainSourceDir(): File? {
        val candidates = listOf(
            File("src/main"),
            File("app/src/main")
        )
        return candidates.firstOrNull { it.exists() && it.isDirectory }
    }

    private fun findSecondaryBogeyRows(root: ViewGroup): List<ViewGroup> {
        val matches = mutableListOf<ViewGroup>()
        fun walk(vg: ViewGroup) {
            for (i in 0 until vg.childCount) {
                val child = vg.getChildAt(i)
                if (child.javaClass.simpleName == "SecondaryBogeyRowView" && child is ViewGroup) {
                    matches.add(child)
                } else if (child is ViewGroup) {
                    walk(child)
                }
            }
        }
        walk(root)
        return matches
    }
}
