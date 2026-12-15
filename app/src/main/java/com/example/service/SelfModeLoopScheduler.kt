package com.example.service

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.state.ActiveNavigationState
import com.example.state.Bogey
import com.example.state.BogeyTelemetryStatus
import com.example.state.DeadReckoningState
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.DetectorSessionMode
import com.example.state.DriverModeSilo
import com.example.state.EnforcementRiskState
import com.example.state.FilterMode
import com.example.state.FreeDriveLocationInfo
import com.example.state.GpsLossMuteState
import com.example.state.LaserJammerState
import com.example.state.LatLngPoint
import com.example.state.NavSdkStatus
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarDirection
import com.example.state.RiskTier
import com.example.state.RoadAlert
import com.example.state.TelemetryRenderDataHub
import com.example.state.ThreatDistanceFormatter
import com.example.state.TrackedBogey
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.state.UpcomingHotspotAlert
import com.example.uniden.UnidenAdapter
import com.example.uniden.UnidenPacketParser
import com.example.uniden.V1EspPacketCodec
import com.example.uniden.V1Gen2Adapter
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class LoopBogeyFrameSpec(
    val band: RadarBand,
    val frequencyMhz: Int,
    val signalBars: Int,
    val direction: RadarDirection,
    val isPriority: Boolean = false,
    val isJunked: Boolean = false
)

/**
 * Handles script-driven Segment 1–3 loop execution (`LoopScriptDefinition`), real raw 11.15
 * checksummed packet synthesis (`UnidenAdapter` / `V1Gen2Adapter`), interactive one-way
 * `DISARM` / `MUTE` command loopback, arrival hold/timeout gating, manual replay lifecycle,
 * and fault-injection timers for [SelfModeDriveReplayEngine].
 *
 * Safety invariants:
 * - One-Way Disarm Only: Never synthesizes or emits an outbound re-arm command. Physical
 *   detector `3=1` re-arm prior to cycle reset is simulated strictly as an inbound RX frame
 *   (`BTdnGDEND:3=1`) fed into [ephemeralLoopAdapter].
 * - Strict Ephemeral Isolation: Never writes to Room DB, persistent trip/telemetry/lockout
 *   stores, or physical BLE GATT characteristics.
 */
internal object SelfModeLoopScheduler {

    private enum class LoopSegmentKind {
        NAV,
        ARRIVAL,
        FREE_DRIVE
    }

    private sealed interface LoopJumpCommand {
        data class JumpToNavSec(val targetSec: Int, val forcedBeatId: String? = null) : LoopJumpCommand
        data object EnterArrival : LoopJumpCommand
        data class EnterFreeDrive(val startSec: Int = 0) : LoopJumpCommand
        data object WrapToCycleStart : LoopJumpCommand
    }

    private val LOCKOUT_PROTECTED_BANDS: Set<RadarBand> = setOf(
        RadarBand.KA,
        RadarBand.LASER,
        RadarBand.POP
    )

    private const val RETURNING_LOCKOUT_TRANSITION_MS: Long = 850L

    @Volatile
    private var ephemeralAdapterInitialized: Boolean = false

    @Volatile
    private var ephemeralV1AdapterInitialized: Boolean = false

    @Volatile
    private var commandLoopbackJob: Job? = null

    @Volatile
    private var lockoutTransitionJob: Job? = null

    @Volatile
    private var simulatedJammerReceiveOnlyLatched: Boolean = false

    @Volatile
    private var simulatedUserMutedOverride: Boolean? = null

    @Volatile
    private var currentActiveLaserAction: LoopBeatAction? = null

    @Volatile
    private var isQuietRideGuardCurrentlyActive: Boolean = false

    @Volatile
    private var activeLoopSegment: LoopSegmentKind = LoopSegmentKind.NAV

    @Volatile
    private var currentNavSec: Int = 0

    @Volatile
    private var currentFreeDriveSec: Int = 0

    @Volatile
    private var currentCycleStartedAtMs: Long = 0L

    private val beatStateLock = Any()
    private val beatActivatedAtSec = HashMap<String, Int>()
    private val completedBeatIdsInCycle = LinkedHashSet<String>()
    private val hardwareRearmRxFiredIds = HashSet<String>()
    private val lockoutTransitionFiredIds = HashSet<String>()
    private val autoDisarmFiredIds = HashSet<String>()

    private val jumpChannel = Channel<LoopJumpCommand>(Channel.CONFLATED)

    private val ephemeralLoopAdapter: UnidenAdapter by lazy {
        ephemeralAdapterInitialized = true
        UnidenAdapter(
            context = null,
            scope = null,
            initialModel = UnidenDetectorModel.R8,
            bleCommandTransport = null,
            onMuteStateUpdated = { muted ->
                RadarAppState.setR8Muted(muted, dispatchHardwareCommand = false)
            }
        ).apply {
            onLaserJammerModeReport = { jammerMode, isHardwareRearmed ->
                if (isHardwareRearmed) {
                    simulatedJammerReceiveOnlyLatched = false
                    RadarAppState.updateLaserJammerState(LaserJammerState.NONE)
                    recordLoopbackEvent("RX BTdnGDEND:3=1 -> Jammer Re-Armed (Hardware RX)")
                } else if (jammerMode == LaserJammerState.RECEIVE_ONLY || jammerMode == LaserJammerState.DISARMED) {
                    simulatedJammerReceiveOnlyLatched = true
                    RadarAppState.updateLaserJammerState(LaserJammerState.RECEIVE_ONLY)
                    recordLoopbackEvent("RX BTdnGDEND:4=1 -> Jammer DISARMED (Receive-Only)")
                } else if (jammerMode != null) {
                    RadarAppState.updateLaserJammerState(jammerMode)
                }
            }
        }
    }

    private val ephemeralV1LoopAdapter: V1Gen2Adapter by lazy {
        ephemeralV1AdapterInitialized = true
        V1Gen2Adapter(
            context = null,
            scope = null,
            onMuteStateUpdated = { muted ->
                RadarAppState.setR8Muted(muted, dispatchHardwareCommand = false)
            },
            onAnalyzerModeUpdated = { mode ->
                RadarAppState.updateV1AnalyzerMode(mode)
            }
        )
    }

    fun resetEphemeralLoopAdapter() {
        lockoutTransitionJob?.cancel()
        lockoutTransitionJob = null
        commandLoopbackJob?.cancel()
        commandLoopbackJob = null
        simulatedJammerReceiveOnlyLatched = false
        simulatedUserMutedOverride = null
        currentActiveLaserAction = null
        isQuietRideGuardCurrentlyActive = false
        if (ephemeralAdapterInitialized) {
            ephemeralLoopAdapter.disconnect()
            ephemeralLoopAdapter.clearListeners()
        }
        if (ephemeralV1AdapterInitialized) {
            ephemeralV1LoopAdapter.disconnect()
            ephemeralV1LoopAdapter.clearListeners()
        }
    }

    fun setLoopDetectorProfile(profile: LoopDetectorProfile) {
        val current = SelfModeDriveReplayEngine._state.value
        if (current.detectorProfile == profile && !current.isSimulationLoopActive) return
        SelfModeDriveReplayEngine._state.value = current.copy(detectorProfile = profile)
        RadarAppState.appendLog("REPLAY", "Open Headunit Loop Detector switched to ${profile.label}")
        if (current.isSimulationLoopActive || RadarAppState.isSimulationLoopActive.value) {
            applyDetectorProfileNow(profile)
        }
    }

    fun importLoopScriptJson(rawJson: String): LoopParseOutcome {
        val outcome = LoopScriptCodec.parseAndValidate(rawJson)
        val current = SelfModeDriveReplayEngine._state.value
        val resolvedProfile = if (outcome.isSuccess) {
            LoopDetectorProfile.fromWireName(outcome.script.defaultDetectorProfile) ?: current.detectorProfile
        } else {
            current.detectorProfile
        }

        SelfModeDriveReplayEngine.updateReplayState(
            current.copy(
                activeScript = outcome.script,
                isCustomScriptImported = outcome.isSuccess,
                scriptParseWarnings = outcome.warnings,
                lastImportError = outcome.fatalError,
                detectorProfile = resolvedProfile,
                activeBeatId = null,
                activeBeatLabel = null,
                completedBeatIds = emptySet()
            )
        )

        if (outcome.isSuccess) {
            RadarAppState.appendLog(
                "REPLAY",
                "Imported Loop Script '${outcome.script.title}' (${outcome.script.enabledActions.size}/${outcome.script.actions.size} beats, profile=${resolvedProfile.label}, warnings=${outcome.warnings.size})"
            )
        } else {
            RadarAppState.appendLog(
                "REPLAY",
                "Loop Script import fallback: ${outcome.fatalError ?: "invalid JSON"}",
                isWarning = true
            )
        }

        if (current.isSimulationLoopActive || RadarAppState.isSimulationLoopActive.value) {
            applyDetectorProfileNow(resolvedProfile)
            jumpChannel.trySend(LoopJumpCommand.WrapToCycleStart)
        }
        return outcome
    }

    fun resetLoopScriptToDefault() {
        val defaultScript = LoopScriptSchema.defaultFullCoverageScript()
        val current = SelfModeDriveReplayEngine._state.value
        val defaultProfile = LoopDetectorProfile.fromWireName(defaultScript.defaultDetectorProfile)
            ?: LoopDetectorProfile.R8W

        SelfModeDriveReplayEngine.updateReplayState(
            current.copy(
                activeScript = defaultScript,
                isCustomScriptImported = false,
                scriptParseWarnings = emptyList(),
                lastImportError = null,
                detectorProfile = defaultProfile,
                activeBeatId = null,
                activeBeatLabel = null,
                completedBeatIds = emptySet(),
                lastLoopbackEvent = null
            )
        )
        RadarAppState.appendLog("REPLAY", "Reset Loop Script to built-in Full-Coverage AA Test Loop (${defaultProfile.label})")

        if (current.isSimulationLoopActive || RadarAppState.isSimulationLoopActive.value) {
            applyDetectorProfileNow(defaultProfile)
            jumpChannel.trySend(LoopJumpCommand.WrapToCycleStart)
        }
    }

    fun setLoopActionEnabled(actionId: String, enabled: Boolean) {
        val current = SelfModeDriveReplayEngine._state.value
        val existingAction = current.activeScript.actions.firstOrNull { it.id == actionId } ?: return
        if (existingAction.enabled == enabled) return

        val updatedActions = current.activeScript.actions.map { action ->
            if (action.id == actionId) action.copy(enabled = enabled) else action
        }
        val updatedScript = current.activeScript.copy(actions = updatedActions)
        val wasActiveBeat = current.activeBeatId == actionId || synchronized(beatStateLock) {
            actionId in beatActivatedAtSec && actionId !in completedBeatIdsInCycle
        }

        SelfModeDriveReplayEngine.updateReplayState(
            current.copy(
                activeScript = updatedScript,
                activeBeatId = if (!enabled && current.activeBeatId == actionId) null else current.activeBeatId,
                activeBeatLabel = if (!enabled && current.activeBeatId == actionId) null else current.activeBeatLabel
            )
        )
        RadarAppState.appendLog(
            "REPLAY",
            "Loop beat '${existingAction.label}' (${existingAction.id}) ${if (enabled) "enabled" else "disabled"}"
        )

        if (!enabled && (current.isSimulationLoopActive || RadarAppState.isSimulationLoopActive.value) && wasActiveBeat) {
            synchronized(beatStateLock) {
                beatActivatedAtSec.remove(actionId)
                completedBeatIdsInCycle.add(actionId)
            }
            clearTransientStateForDisabledAction(existingAction, current.detectorProfile)
        }
    }

    /**
     * Advances the active simulation loop cleanly to the next enabled [LoopBeatAction] trigger point:
     * - Nav -> next enabled Nav beat (jumping polyline & clearing trail so zero diagonal line renders).
     * - Last enabled Nav beat -> Gated Arrival (if enabled), else Free-Drive (if enabled), else cycle reset.
     * - Arrival hold -> dismisses Arrival card and advances to Free-Drive (if enabled), else cycle reset.
     * - Free-Drive (or final enabled beat) -> fires simulated inbound `3=1` RX re-arm (if enabled)
     *   and wraps cleanly to Segment 1 beat 0.
     */
    fun skipToNextBeat() {
        val current = SelfModeDriveReplayEngine._state.value
        if (!current.isSimulationLoopActive && !RadarAppState.isSimulationLoopActive.value) return

        val script = current.activeScript
        val orderedNavBeats = orderedEnabledNavActions(script)
        val arrivalBeat = script.enabledActions.firstOrNull { it.actionType == LoopActionType.GATED_ARRIVAL_DEBRIEF }
        val freeDriveBeat = script.enabledActions.firstOrNull { it.actionType == LoopActionType.MOVING_FREE_DRIVE }
        val navDurationSec = resolveNavDurationSec(script, freeDriveBeat)

        clearTransientBeatOverlays(current.detectorProfile)

        when (activeLoopSegment) {
            LoopSegmentKind.NAV -> {
                val activeId = current.activeBeatId
                val activeIdx = orderedNavBeats.indexOfFirst { it.id == activeId }
                val nextBeat = if (activeIdx >= 0) {
                    orderedNavBeats.getOrNull(activeIdx + 1)
                } else {
                    orderedNavBeats.firstOrNull { beat ->
                        val alreadyDone = synchronized(beatStateLock) { beat.id in completedBeatIdsInCycle }
                        !alreadyDone && resolveBeatStartSec(beat) > currentNavSec
                    }
                }

                if (nextBeat != null) {
                    val targetSec = resolveBeatStartSec(nextBeat).coerceIn(0, (navDurationSec - 1).coerceAtLeast(0))
                    synchronized(beatStateLock) {
                        for (beat in orderedNavBeats) {
                            if (beat.id == nextBeat.id) break
                            completedBeatIdsInCycle.add(beat.id)
                            beatActivatedAtSec.remove(beat.id)
                        }
                    }
                    syncCorridorPositionForJump(nextBeat, targetSec, navDurationSec)
                    RadarAppState.appendLog("REPLAY", "Next Beat -> '${nextBeat.label}' (t=${targetSec}s)")
                    jumpChannel.trySend(LoopJumpCommand.JumpToNavSec(targetSec, forcedBeatId = nextBeat.id))
                } else {
                    synchronized(beatStateLock) {
                        orderedNavBeats.forEach { completedBeatIdsInCycle.add(it.id) }
                    }
                    when {
                        arrivalBeat != null -> {
                            RadarAppState.appendLog("REPLAY", "Next Beat -> Gated Arrival Debrief")
                            jumpChannel.trySend(LoopJumpCommand.EnterArrival)
                        }
                        freeDriveBeat != null -> {
                            RadarAppState.appendLog("REPLAY", "Next Beat -> Moving Free-Drive")
                            jumpChannel.trySend(LoopJumpCommand.EnterFreeDrive(0))
                        }
                        else -> {
                            RadarAppState.appendLog("REPLAY", "Next Beat -> Cycle Reset (Segment 1)")
                            jumpChannel.trySend(LoopJumpCommand.WrapToCycleStart)
                        }
                    }
                }
            }

            LoopSegmentKind.ARRIVAL -> {
                RadarAppState.dismissCompletedTripSummary()
                arrivalBeat?.let { beat ->
                    synchronized(beatStateLock) { completedBeatIdsInCycle.add(beat.id) }
                }
                if (freeDriveBeat != null) {
                    RadarAppState.appendLog("REPLAY", "Next Beat -> Dismissed Arrival, advancing to Free-Drive")
                    jumpChannel.trySend(LoopJumpCommand.EnterFreeDrive(0))
                } else {
                    RadarAppState.appendLog("REPLAY", "Next Beat -> Dismissed Arrival, wrapping to Segment 1")
                    jumpChannel.trySend(LoopJumpCommand.WrapToCycleStart)
                }
            }

            LoopSegmentKind.FREE_DRIVE -> {
                freeDriveBeat?.let { beat ->
                    synchronized(beatStateLock) { completedBeatIdsInCycle.add(beat.id) }
                }
                RadarAppState.appendLog("REPLAY", "Next Beat -> Wrapping cycle cleanly to Segment 1")
                jumpChannel.trySend(LoopJumpCommand.WrapToCycleStart)
            }
        }
    }

    /**
     * Interactive loopback for `DISARM` (`DetectorCommand.DisarmLaserJammer`) and `MUTE`/`UNMUTE`
     * commands during an active simulation loop. Never writes to real BLE GATT and never exposes
     * or emits an outbound re-arm command.
     */
    fun handleSimulatedDetectorCommand(command: DetectorCommand): Boolean {
        val state = SelfModeDriveReplayEngine._state.value
        if (!state.isSimulationLoopActive && !RadarAppState.isSimulationLoopActive.value) return false
        val profile = state.detectorProfile

        return when (command) {
            DetectorCommand.DisarmLaserJammer -> {
                if (!profile.isUnidenProfile) {
                    recordLoopbackEvent("DISARM ignored (${profile.label} has no Uniden laser jammer)")
                    RadarAppState.publishR8CommandFeedback(
                        RadarAppState.R8CommandFeedback(
                            command = "JAMMER DISARM",
                            deliveredToHardware = false,
                            message = "${profile.label} does not support Uniden laser jammer disarm"
                        )
                    )
                    return true
                }
                feedEphemeralUnidenCommandResponseRx(profile, "BTdnGDEND:4=1")
                simulatedJammerReceiveOnlyLatched = true
                RadarAppState.updateLaserJammerState(LaserJammerState.RECEIVE_ONLY)

                // Immediately push updated 9-field LASER `01` (DISARMED / RECEIVE_ONLY) frame so
                // Android Auto and Phone Cockpit reflect the disarm transition instantaneously.
                val activeLaser = currentActiveLaserAction
                if (activeLaser != null) {
                    val nowMs = System.currentTimeMillis()
                    val dir = SelfModeCorridorFixtures.parseScriptDirection(activeLaser.direction, RadarDirection.FRONT)
                    val isMutedNow = resolveEffectiveMuted(nowMs)
                    val disarmedBytes = SelfModeCorridorFixtures.buildUnidenLaserJammerNineFieldPacket(
                        profile = profile,
                        jammerState = LaserJammerState.RECEIVE_ONLY,
                        gunIdToken = activeLaser.laserGunId,
                        direction = dir,
                        isMuted = isMutedNow
                    )
                    val bogeys = feedEphemeralUnidenRawPacket(profile, disarmedBytes)
                    val alert = SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
                        bogeys = bogeys,
                        nowMs = nowMs,
                        overrideJammerState = LaserJammerState.RECEIVE_ONLY
                    )
                    val loc = SelfModeDriveReplayEngine.lastValidReplayLocation
                    if (loc != null) {
                        SelfModeDriveReplayEngine.recomputeUnifiedThreats(
                            carPoint = LatLngPoint(loc.latitude, loc.longitude),
                            headingDeg = loc.bearing.toDouble(),
                            activeRadar = alert,
                            aheadAlerts = RadarAppState.filteredSabreAlerts.value,
                            upcomingHotspot = RadarAppState.activeHotspotAlert.value,
                            nowMs = nowMs
                        )
                    }
                }
                recordLoopbackEvent("DISARM -> RX BTdnGDEND:4=1 + LASER 01 (Receive-Only)")
                RadarAppState.publishR8CommandFeedback(
                    RadarAppState.R8CommandFeedback(
                        command = "JAMMER DISARM",
                        deliveredToHardware = true,
                        message = "Simulated jammer disarmed (Receive-Only) on ${profile.label}"
                    )
                )
                RadarAppState.appendLog("REPLAY", "Interactive DISARM loopback -> RX BTdnGDEND:4=1 (${profile.label})")
                true
            }

            DetectorCommand.Mute -> handleSimulatedMuteCommand(targetMuted = true)
            DetectorCommand.Unmute -> handleSimulatedMuteCommand(targetMuted = false)

            is DetectorCommand.V1AnalyzerMode -> {
                RadarAppState.updateV1AnalyzerMode(command.mode)
                recordLoopbackEvent("V1 Mode -> ${command.mode.name} (Simulated)")
                true
            }

            is DetectorCommand.AddMuteMemory -> {
                if (command.band in LOCKOUT_PROTECTED_BANDS) {
                    recordLoopbackEvent("Lockout blocked for protected band ${command.band.name}")
                } else {
                    recordLoopbackEvent("Simulated Lockout ignored (ephemeral isolation)")
                }
                true
            }

            else -> true
        }
    }

    private fun handleSimulatedMuteCommand(targetMuted: Boolean): Boolean {
        val state = SelfModeDriveReplayEngine._state.value
        if (!state.isSimulationLoopActive && !RadarAppState.isSimulationLoopActive.value) return false
        val profile = state.detectorProfile
        val verb = if (targetMuted) "MUTE" else "UNMUTE"

        if (profile == LoopDetectorProfile.STANDALONE_GPS) {
            simulatedUserMutedOverride = targetMuted
            RadarAppState.setR8Muted(targetMuted, dispatchHardwareCommand = false)
            recordLoopbackEvent("$verb -> Standalone GPS audio gate")
            return true
        }

        if (profile == LoopDetectorProfile.V1_GEN2) {
            simulatedUserMutedOverride = targetMuted
            val displayFrame = V1EspPacketCodec.encodeInfDisplayData(
                isMuted = targetMuted,
                analyzerMode = RadarAppState.v1AnalyzerMode.value,
                isLaserActive = RadarAppState.activeRadarAlert.value?.band == RadarBand.LASER,
                signalStrengthBarMask = if (RadarAppState.activeRadarAlert.value != null) 0x7F else 0x00
            )
            ephemeralV1LoopAdapter.feedRawPacketForTest(displayFrame)
            RadarAppState.setR8Muted(targetMuted, dispatchHardwareCommand = false)
            refreshConnectedMuteBadge(profile, targetMuted)
            RadarAppState.activeRadarAlert.value?.let { active ->
                RadarAppState.updateActiveRadarAlert(active.copy(isMuted = targetMuted))
            }
            recordLoopbackEvent("$verb -> V1 ESP Display (${if (targetMuted) "Muted" else "Live"})")
            RadarAppState.publishR8CommandFeedback(
                RadarAppState.R8CommandFeedback(
                    command = verb,
                    deliveredToHardware = true,
                    message = "Simulated $verb confirmed on ${profile.label}"
                )
            )
            return true
        }

        // Uniden R4W / R8W / R9W loopback
        if (targetMuted && isQuietRideGuardCurrentlyActive) {
            // Preserve Quiet-Ride field[7]==6 guard: feed RX 1=0 (refused) without flipping mute state
            feedEphemeralUnidenCommandResponseRx(profile, "BTdnGDEND:1=0")
            RadarAppState.dispatch(RadarCommand.SilenceAudio)
            recordLoopbackEvent("MUTE -> RX BTdnGDEND:1=0 (Quiet-Ride Guard Preserved)")
            RadarAppState.publishR8CommandFeedback(
                RadarAppState.R8CommandFeedback(
                    command = "MUTE",
                    deliveredToHardware = true,
                    message = "Quiet-Ride guard active (RX 1=0) on ${profile.label}"
                )
            )
            RadarAppState.appendLog("REPLAY", "Interactive MUTE loopback -> RX BTdnGDEND:1=0 (Quiet-Ride guard preserved)")
            return true
        }

        val rxCode = if (targetMuted) "BTdnGDEND:1=1" else "BTdnGDEND:0=1"
        simulatedUserMutedOverride = targetMuted
        feedEphemeralUnidenCommandResponseRx(profile, rxCode)
        RadarAppState.setR8Muted(targetMuted, dispatchHardwareCommand = false)
        refreshConnectedMuteBadge(profile, targetMuted)
        RadarAppState.activeRadarAlert.value?.let { active ->
            RadarAppState.updateActiveRadarAlert(active.copy(isMuted = targetMuted))
        }
        recordLoopbackEvent("$verb -> RX $rxCode")
        RadarAppState.publishR8CommandFeedback(
            RadarAppState.R8CommandFeedback(
                command = verb,
                deliveredToHardware = true,
                message = "Simulated $verb ACK ($rxCode) on ${profile.label}"
            )
        )
        RadarAppState.appendLog("REPLAY", "Interactive $verb loopback -> RX $rxCode (${profile.label})")
        return true
    }

    private fun startCommandLoopbackCollector() {
        commandLoopbackJob?.cancel()
        commandLoopbackJob = SelfModeDriveReplayEngine.scope.launch {
            RadarAppState.commands.collect { cmd ->
                if (!SelfModeDriveReplayEngine._state.value.isSimulationLoopActive &&
                    !RadarAppState.isSimulationLoopActive.value
                ) {
                    return@collect
                }
                when (cmd) {
                    is RadarCommand.MuteR8 -> {
                        val target = cmd.targetMuted ?: !RadarAppState.r8Muted.value
                        handleSimulatedMuteCommand(targetMuted = target)
                    }
                    is RadarCommand.SendDetectorCommand -> {
                        handleSimulatedDetectorCommand(cmd.command)
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun recordLoopbackEvent(summary: String) {
        val current = SelfModeDriveReplayEngine._state.value
        SelfModeDriveReplayEngine._state.value = current.copy(lastLoopbackEvent = summary)
    }

    private fun refreshConnectedMuteBadge(profile: LoopDetectorProfile, isMuted: Boolean) {
        val existing = RadarAppState.unidenConnectionState.value as? UnidenConnectionState.Connected ?: return
        RadarAppState.updateUnidenConnectionState(
            existing.copy(
                deviceName = profile.deviceName ?: existing.deviceName,
                isMuted = isMuted
            )
        )
    }

    internal fun applyDetectorProfileNow(profile: LoopDetectorProfile) {
        val nowMs = System.currentTimeMillis()
        if (profile == LoopDetectorProfile.STANDALONE_GPS) {
            if (ephemeralAdapterInitialized) {
                ephemeralLoopAdapter.disconnect()
                ephemeralLoopAdapter.clearListeners()
            }
            if (ephemeralV1AdapterInitialized) {
                ephemeralV1LoopAdapter.disconnect()
                ephemeralV1LoopAdapter.clearListeners()
            }
            RadarAppState.updateActiveRadarAlert(null)
            RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
            RadarAppState.updateRfIntelligence(bogeys = 0, instantOn = false, suppressionReason = null)
            RadarAppState.updateActiveNormalizedBogeys(emptyList())
            RadarAppState.updateDetectorHardwareMuteReason(null)
            RadarAppState.updateLaserJammerState(LaserJammerState.NONE)
            RadarAppState.setWasDetectorConnectedThisSession(false)
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
            RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
            RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.GENERIC_DETECTOR)
            return
        }
        val isMutedNow = resolveEffectiveMuted(nowMs)
        RadarAppState.setWasDetectorConnectedThisSession(true)

        if (profile == LoopDetectorProfile.V1_GEN2) {
            if (ephemeralAdapterInitialized) {
                ephemeralLoopAdapter.disconnect()
                ephemeralLoopAdapter.clearListeners()
            }
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Connected(
                    deviceName = profile.deviceName ?: "Valentine One V1 Gen2 (Loop)",
                    deviceAddress = "00:V1:ES:P2:79:4C",
                    isMuted = isMutedNow
                )
            )
            RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
            RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.VALENTINE_V1_GEN2)
            return
        }

        if (ephemeralV1AdapterInitialized) {
            ephemeralV1LoopAdapter.disconnect()
            ephemeralV1LoopAdapter.clearListeners()
        }
        val model = profile.unidenModel ?: UnidenDetectorModel.R8
        RadarAppState.updateUnidenConnectionState(
            UnidenConnectionState.Connected(
                deviceName = profile.deviceName ?: "Uniden ${model.capabilities.shortName} (Loop)",
                deviceAddress = "00:R8:LO:OP:79:4C",
                isMuted = isMutedNow
            )
        )
        RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
        ephemeralLoopAdapter.setUserSelectedModel(model)
        RadarAppState.updateActiveDetectorCapabilities(model.capabilities)
    }

    internal fun feedEphemeralUnidenRawPacket(
        profile: LoopDetectorProfile,
        rawBytes: ByteArray
    ): List<Bogey> {
        val model = profile.unidenModel ?: return emptyList()
        if (ephemeralLoopAdapter.detectedModel != model) {
            ephemeralLoopAdapter.setUserSelectedModel(model)
        }
        ephemeralLoopAdapter.feedRawPacketForTest(rawBytes)
        return ephemeralLoopAdapter.activeBogeys
    }

    internal fun feedEphemeralUnidenCommandResponseRx(
        profile: LoopDetectorProfile,
        rxText: String
    ) {
        val model = profile.unidenModel ?: return
        if (ephemeralLoopAdapter.detectedModel != model) {
            ephemeralLoopAdapter.setUserSelectedModel(model)
        }
        val bytes = SelfModeCorridorFixtures.buildUnidenCommandResponseRxPacket(rxText)
        ephemeralLoopAdapter.feedRawPacketForTest(bytes)
    }

    internal fun clearEphemeralUnidenAlerts(profile: LoopDetectorProfile) {
        if (!ephemeralAdapterInitialized || !profile.isUnidenProfile) return
        val clearBytes = SelfModeCorridorFixtures.buildUnidenAlertClearPacket(profile)
        ephemeralLoopAdapter.feedRawPacketForTest(clearBytes)
    }

    internal fun feedEphemeralV1EspPayload(rawEspBytes: ByteArray): List<Bogey> {
        ephemeralV1LoopAdapter.feedRawPacketForTest(rawEspBytes)
        return ephemeralV1LoopAdapter.activeBogeys
    }

    internal fun clearEphemeralV1LoopTableIfActive() {
        if (!ephemeralV1AdapterInitialized) return
        val clearPayload = V1EspPacketCodec.concatFrames(
            V1EspPacketCodec.encodeInfDisplayData(
                isMuted = RadarAppState.r8Muted.value,
                analyzerMode = RadarAppState.v1AnalyzerMode.value,
                isLaserActive = false,
                signalStrengthBarMask = 0x00
            ),
            V1EspPacketCodec.encodeEmptyAlertTable()
        )
        ephemeralV1LoopAdapter.feedRawPacketForTest(clearPayload)
    }

    private fun barsToV1RawStrength(signalBars: Int): Int {
        if (signalBars <= 0) return 0
        return (((signalBars.coerceIn(1, 8) - 1) * 254 + 6) / 7 + 1).coerceIn(1, 255)
    }

    internal fun feedEphemeralLoopMultiBogeyFrames(
        profile: LoopDetectorProfile,
        bogeys: List<LoopBogeyFrameSpec>,
        isMuted: Boolean
    ): List<Bogey> {
        if (profile != LoopDetectorProfile.V1_GEN2) return emptyList()
        if (bogeys.isEmpty()) {
            clearEphemeralV1LoopTableIfActive()
            return emptyList()
        }
        val count = bogeys.size.coerceAtMost(15)
        val hasLaser = bogeys.any { it.band == RadarBand.LASER }
        val laserDir = bogeys.firstOrNull { it.band == RadarBand.LASER }?.direction ?: RadarDirection.UNKNOWN
        val frames = ArrayList<ByteArray>(count + 1)
        frames += V1EspPacketCodec.encodeInfDisplayData(
            isMuted = isMuted,
            analyzerMode = RadarAppState.v1AnalyzerMode.value,
            isLaserActive = hasLaser,
            laserDirection = laserDir,
            signalStrengthBarMask = 0x7F
        )
        bogeys.take(count).forEachIndexed { idx, spec ->
            val raw = barsToV1RawStrength(spec.signalBars)
            val isRear = spec.direction == RadarDirection.REAR
            frames += V1EspPacketCodec.encodeInfAlertData(
                index = idx + 1,
                count = count,
                band = spec.band,
                frequencyMhz = spec.frequencyMhz,
                frontRawStrength = if (isRear) 0 else raw,
                rearRawStrength = if (isRear) raw else 0,
                direction = spec.direction,
                isPriority = spec.isPriority,
                isJunked = spec.isJunked
            )
        }
        return feedEphemeralV1EspPayload(V1EspPacketCodec.concatFrames(*frames.toTypedArray()))
    }

    internal fun feedEphemeralLoopAlertFrame(
        profile: LoopDetectorProfile,
        bandByte: Int,
        signalBars: Int,
        directionByte: Int,
        isMuted: Boolean,
        frequencyMhz: Int
    ): List<Bogey> {
        if (profile == LoopDetectorProfile.V1_GEN2) {
            val band = when (bandByte) {
                0x01 -> RadarBand.X
                0x02 -> RadarBand.K
                0x03 -> RadarBand.KA
                0x04 -> RadarBand.LASER
                else -> RadarBand.KA
            }
            val direction = when (directionByte) {
                0x01 -> RadarDirection.FRONT
                0x02 -> RadarDirection.SIDE
                0x04 -> RadarDirection.REAR
                else -> RadarDirection.FRONT
            }
            return feedEphemeralLoopMultiBogeyFrames(
                profile = profile,
                bogeys = listOf(
                    LoopBogeyFrameSpec(
                        band = band,
                        frequencyMhz = frequencyMhz,
                        signalBars = signalBars,
                        direction = direction,
                        isPriority = true,
                        isJunked = false
                    )
                ),
                isMuted = isMuted
            )
        }
        val model = profile.unidenModel ?: return emptyList()
        if (ephemeralLoopAdapter.detectedModel != model) {
            ephemeralLoopAdapter.setUserSelectedModel(model)
        }
        val frame = UnidenPacketParser.buildChecksummedAlertFrame(
            bandByte = bandByte,
            signalBars = signalBars,
            directionByte = directionByte,
            isMuted = isMuted,
            frequencyMhz = frequencyMhz
        )
        ephemeralLoopAdapter.feedRawPacketForTest(frame)
        return ephemeralLoopAdapter.activeBogeys
    }

    fun toggleOpenHeadunitLoop() {
        if (SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) {
            stopOpenHeadunitLoop()
        } else {
            startOpenHeadunitLoop()
        }
    }

    fun startOpenHeadunitLoop() {
        if (SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) return
        SelfModeDriveReplayEngine.replayJob?.cancel()
        SelfModeDriveReplayEngine.replayJob = null
        SelfModeDriveReplayEngine.faultResetJob?.cancel()
        SelfModeDriveReplayEngine.faultResetJob = null
        SelfModeDriveReplayEngine.loopJob?.cancel()
        lockoutTransitionJob?.cancel()
        lockoutTransitionJob = null
        SelfModeDriveReplayEngine.faultExpiresAtMs = 0L
        SelfModeDriveReplayEngine.hasSyntheticThreatOverride = true
        drainJumpChannel()

        val prevState = SelfModeDriveReplayEngine._state.value
        val selectedProfile = prevState.detectorProfile
        val activeScript = prevState.activeScript
        val nowMs = System.currentTimeMillis()
        currentCycleStartedAtMs = nowMs
        RadarAppState.updateSimulationLoopActive(true)
        SelfModeDriveReplayEngine._isRunning.value = true
        startCommandLoopbackCollector()
        resetLoopCycleEphemeralState(nowMs, firePreResetHardwareRearm = false)

        val navDurationSec = resolveNavDurationSec(
            activeScript,
            activeScript.enabledActions.firstOrNull { it.actionType == LoopActionType.MOVING_FREE_DRIVE }
        )

        SelfModeDriveReplayEngine.updateReplayState(
            prevState.copy(
                isRunning = false,
                isSimulationLoopActive = true,
                loopPhaseLabel = formatSegmentPhaseLabel("NAV", 0, navDurationSec),
                isFreeDrive = false,
                activeFault = ReplayFaultMode.NONE,
                faultRemainingSec = 0,
                bogeyPreset = ReplayBogeyPreset.CLEAR_0,
                detectorProfile = selectedProfile,
                corridorSegmentLabel = "NY-9A N • Launch",
                simulatedSpeedMph = 0.0,
                simulatedAltitudeFeet = 120,
                stepDistanceLabel = "1.8 mi",
                killSwitchNotice = null,
                activeBeatId = null,
                activeBeatLabel = null,
                completedBeatIds = emptySet(),
                lastLoopbackEvent = null
            )
        )
        RadarAppState.appendLog(
            "REPLAY",
            "Started Scripted AA Test Loop ('${activeScript.title}' • ${selectedProfile.label} • ${activeScript.enabledActions.size} beats)"
        )

        // Emit t=0s immediately so HUD, map, gauges, and Diagnostics reflect live state without waiting 1s
        activeLoopSegment = LoopSegmentKind.NAV
        currentNavSec = 0
        emitLoopNavSecond(sec = 0, navDurationSec = navDurationSec, cycleStartedAtMs = nowMs, nowMs = nowMs)

        SelfModeDriveReplayEngine.loopJob = SelfModeDriveReplayEngine.scope.launch {
            var isFirstCycle = true
            var pendingEntryCommand: LoopJumpCommand? = null

            while (isActive && SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) {
                val script = SelfModeDriveReplayEngine._state.value.activeScript
                val arrivalBeat = script.enabledActions.firstOrNull { it.actionType == LoopActionType.GATED_ARRIVAL_DEBRIEF }
                val freeDriveBeat = script.enabledActions.firstOrNull { it.actionType == LoopActionType.MOVING_FREE_DRIVE }
                val cycleNavDurationSec = resolveNavDurationSec(script, freeDriveBeat)
                val cycleFreeDriveDurationSec = resolveFreeDriveDurationSec(freeDriveBeat)
                val cycleArrivalMaxWaitMs = resolveArrivalMaxWaitMs(arrivalBeat)

                if (!isFirstCycle) {
                    val resetNowMs = System.currentTimeMillis()
                    currentCycleStartedAtMs = resetNowMs
                    resetLoopCycleEphemeralState(resetNowMs, firePreResetHardwareRearm = true)
                    activeLoopSegment = LoopSegmentKind.NAV
                    currentNavSec = 0
                    emitLoopNavSecond(
                        sec = 0,
                        navDurationSec = cycleNavDurationSec,
                        cycleStartedAtMs = currentCycleStartedAtMs,
                        nowMs = resetNowMs
                    )
                }
                isFirstCycle = false

                // Segment 1 — Active Navigation (script-driven)
                var sec = 1
                var skipToArrival = false
                var skipToFreeDriveSec: Int? = null
                var wrapCycleNow = false

                if (pendingEntryCommand != null) {
                    when (val cmd = pendingEntryCommand) {
                        is LoopJumpCommand.JumpToNavSec -> sec = cmd.targetSec.coerceIn(0, (cycleNavDurationSec - 1).coerceAtLeast(0))
                        LoopJumpCommand.EnterArrival -> skipToArrival = true
                        is LoopJumpCommand.EnterFreeDrive -> skipToFreeDriveSec = cmd.startSec
                        LoopJumpCommand.WrapToCycleStart -> wrapCycleNow = true
                        null -> Unit
                    }
                    pendingEntryCommand = null
                }

                while (
                    !skipToArrival &&
                    skipToFreeDriveSec == null &&
                    !wrapCycleNow &&
                    sec < cycleNavDurationSec &&
                    isActive &&
                    SelfModeDriveReplayEngine._state.value.isSimulationLoopActive
                ) {
                    val jump = withTimeoutOrNull(SelfModeDriveReplayEngine.REPLAY_TICK_MS) {
                        jumpChannel.receive()
                    }
                    if (!isActive || !SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) return@launch

                    if (jump != null) {
                        when (jump) {
                            is LoopJumpCommand.JumpToNavSec -> {
                                sec = jump.targetSec.coerceIn(0, (cycleNavDurationSec - 1).coerceAtLeast(0))
                                activeLoopSegment = LoopSegmentKind.NAV
                                currentNavSec = sec
                                emitLoopNavSecond(
                                    sec = sec,
                                    navDurationSec = cycleNavDurationSec,
                                    cycleStartedAtMs = currentCycleStartedAtMs,
                                    nowMs = System.currentTimeMillis(),
                                    forcedBeatId = jump.forcedBeatId
                                )
                                sec++
                                continue
                            }
                            LoopJumpCommand.EnterArrival -> {
                                skipToArrival = true
                                break
                            }
                            is LoopJumpCommand.EnterFreeDrive -> {
                                skipToFreeDriveSec = jump.startSec
                                break
                            }
                            LoopJumpCommand.WrapToCycleStart -> {
                                wrapCycleNow = true
                                break
                            }
                        }
                    }

                    activeLoopSegment = LoopSegmentKind.NAV
                    currentNavSec = sec
                    emitLoopNavSecond(
                        sec = sec,
                        navDurationSec = cycleNavDurationSec,
                        cycleStartedAtMs = currentCycleStartedAtMs,
                        nowMs = System.currentTimeMillis()
                    )
                    sec++
                }

                if (!isActive || !SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) return@launch
                if (wrapCycleNow) continue

                // Re-read enabled Arrival & Free-Drive beats in case user toggled them live during Nav
                val latestScript = SelfModeDriveReplayEngine._state.value.activeScript
                val latestArrivalBeat = latestScript.enabledActions.firstOrNull { it.actionType == LoopActionType.GATED_ARRIVAL_DEBRIEF }
                val latestFreeDriveBeat = latestScript.enabledActions.firstOrNull { it.actionType == LoopActionType.MOVING_FREE_DRIVE }

                // Segment 2 — Gated Arrival Debrief Card (if enabled and not skipped directly to Free-Drive)
                if (skipToFreeDriveSec == null && latestArrivalBeat != null) {
                    val arrivalNowMs = System.currentTimeMillis()
                    activeLoopSegment = LoopSegmentKind.ARRIVAL
                    emitLoopArrivalSegment(
                        arrivalAction = latestArrivalBeat,
                        cycleStartedAtMs = currentCycleStartedAtMs,
                        nowMs = arrivalNowMs
                    )
                    val arrivalGateStartMs = System.currentTimeMillis()
                    while (
                        isActive &&
                        SelfModeDriveReplayEngine._state.value.isSimulationLoopActive &&
                        RadarAppState.completedTripSummary.value != null
                    ) {
                        val waitedMs = System.currentTimeMillis() - arrivalGateStartMs
                        if (waitedMs >= cycleArrivalMaxWaitMs) {
                            RadarAppState.dismissCompletedTripSummary()
                            break
                        }
                        val jump = withTimeoutOrNull(200L) { jumpChannel.receive() }
                        if (jump != null) {
                            RadarAppState.dismissCompletedTripSummary()
                            when (jump) {
                                is LoopJumpCommand.EnterFreeDrive -> {
                                    skipToFreeDriveSec = jump.startSec
                                    break
                                }
                                LoopJumpCommand.WrapToCycleStart -> {
                                    wrapCycleNow = true
                                    break
                                }
                                is LoopJumpCommand.JumpToNavSec -> {
                                    pendingEntryCommand = jump
                                    wrapCycleNow = true
                                    break
                                }
                                LoopJumpCommand.EnterArrival -> Unit
                            }
                        }
                    }
                    synchronized(beatStateLock) {
                        completedBeatIdsInCycle.add(latestArrivalBeat.id)
                    }
                }

                if (!isActive || !SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) return@launch
                if (wrapCycleNow) continue

                // Segment 3 — Moving Free-Drive (if enabled)
                val postArrivalScript = SelfModeDriveReplayEngine._state.value.activeScript
                val activeFreeDriveBeat = postArrivalScript.enabledActions.firstOrNull { it.actionType == LoopActionType.MOVING_FREE_DRIVE }
                if (activeFreeDriveBeat != null) {
                    val effFreeDuration = resolveFreeDriveDurationSec(activeFreeDriveBeat)
                    var freeSec = (skipToFreeDriveSec ?: 0).coerceIn(0, (effFreeDuration - 1).coerceAtLeast(0))
                    while (
                        freeSec < effFreeDuration &&
                        isActive &&
                        SelfModeDriveReplayEngine._state.value.isSimulationLoopActive
                    ) {
                        if (freeSec > (skipToFreeDriveSec ?: 0)) {
                            val jump = withTimeoutOrNull(SelfModeDriveReplayEngine.REPLAY_TICK_MS) {
                                jumpChannel.receive()
                            }
                            if (!isActive || !SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) return@launch
                            if (jump != null) {
                                when (jump) {
                                    LoopJumpCommand.WrapToCycleStart -> {
                                        wrapCycleNow = true
                                        break
                                    }
                                    is LoopJumpCommand.JumpToNavSec -> {
                                        pendingEntryCommand = jump
                                        wrapCycleNow = true
                                        break
                                    }
                                    else -> {
                                        wrapCycleNow = true
                                        break
                                    }
                                }
                            }
                        }
                        activeLoopSegment = LoopSegmentKind.FREE_DRIVE
                        currentFreeDriveSec = freeSec
                        emitLoopFreeDriveSecond(
                            sec = freeSec,
                            freeDriveDurationSec = effFreeDuration,
                            freeDriveAction = activeFreeDriveBeat,
                            cycleStartedAtMs = currentCycleStartedAtMs,
                            nowMs = System.currentTimeMillis()
                        )
                        freeSec++
                    }
                    synchronized(beatStateLock) {
                        completedBeatIdsInCycle.add(activeFreeDriveBeat.id)
                    }
                    if (!wrapCycleNow) {
                        withTimeoutOrNull(SelfModeDriveReplayEngine.REPLAY_TICK_MS) {
                            jumpChannel.receive()
                        }
                    }
                }
            }
        }
    }

    fun stopOpenHeadunitLoop(killSwitchReason: String? = null) {
        SelfModeDriveReplayEngine.loopJob?.cancel()
        SelfModeDriveReplayEngine.loopJob = null
        SelfModeDriveReplayEngine.replayJob?.cancel()
        SelfModeDriveReplayEngine.replayJob = null
        SelfModeDriveReplayEngine.faultResetJob?.cancel()
        SelfModeDriveReplayEngine.faultResetJob = null
        lockoutTransitionJob?.cancel()
        lockoutTransitionJob = null
        commandLoopbackJob?.cancel()
        commandLoopbackJob = null
        SelfModeDriveReplayEngine.faultExpiresAtMs = 0L
        SelfModeDriveReplayEngine.hasSyntheticThreatOverride = false
        drainJumpChannel()

        synchronized(beatStateLock) {
            beatActivatedAtSec.clear()
            completedBeatIdsInCycle.clear()
            hardwareRearmRxFiredIds.clear()
            lockoutTransitionFiredIds.clear()
            autoDisarmFiredIds.clear()
        }
        synchronized(SelfModeDriveReplayEngine.loopTrailPoints) {
            SelfModeDriveReplayEngine.loopTrailPoints.clear()
        }
        RadarAppState.updateSimulationLoopActive(false)
        SelfModeDriveReplayEngine._isRunning.value = false
        RadarAppState.updateEphemeralSimulationEncounters(emptyList())
        RadarAppState.clearDriverReportedAlerts()
        RadarAppState.updateBreadcrumbs7Day(emptyList(), 0)
        RadarAppState.dismissCompletedTripSummary()

        // Clear all synthetic navigation, threat, GPS-loss, Road Controls, cameras, and radar overrides
        SelfModeDriveReplayEngine.loopDistanceAlongRouteMeters = 0.0
        SelfModeDriveReplayEngine.freeDriveDistanceAlongPathMeters = 0.0
        SelfModeDriveReplayEngine.loopActiveStepIndex = 0
        SelfModeDriveReplayEngine.loopWatchdog.reset()
        RadarAppState.updateActiveDestination(null)
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateRoutePoints(emptyList())
        RadarAppState.updateRouteAlternatives(emptyList(), 0)
        RadarAppState.updateActiveRouteStepState(null, 0)
        RadarAppState.clearActiveNavigationState()
        RadarAppState.updateDeadReckoningState(DeadReckoningState())
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
        RadarAppState.updateEnforcementRisk(EnforcementRiskState())
        RadarAppState.updateUpcomingRoadControls(emptyList())
        RadarAppState.updateActiveCameraAlert(null)
        RadarAppState.updateDetectorHardwareMuteReason(null)
        RadarAppState.updateLaserJammerState(LaserJammerState.NONE)
        RadarAppState.cancelInstantMute()
        RadarAppState.setR8Muted(false, dispatchHardwareCommand = false)
        SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = false)
        RadarAppState.updateActiveNormalizedBogeys(emptyList())
        resetEphemeralLoopAdapter()
        SelfModeDriveReplayEngine.resetEphemeralLiveGaugeAndMotion()
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "TomTom Navigation Ready")
        if (!RadarAppState.carSessionActive.value) {
            ClusterPacketMirrorBus.resetToIdle()
        }

        val prev = SelfModeDriveReplayEngine._state.value
        SelfModeDriveReplayEngine.updateReplayState(
            prev.copy(
                isRunning = false,
                isSimulationLoopActive = false,
                loopPhaseLabel = "Standby",
                isFreeDrive = false,
                activeFault = ReplayFaultMode.NONE,
                faultRemainingSec = 0,
                bogeyPreset = ReplayBogeyPreset.CLEAR_0,
                corridorSegmentLabel = "Standby",
                simulatedSpeedMph = 0.0,
                simulatedAltitudeFeet = 120,
                stepDistanceLabel = "--",
                killSwitchNotice = killSwitchReason,
                activeBeatId = null,
                activeBeatLabel = null,
                completedBeatIds = emptySet(),
                lastLoopbackEvent = null
            )
        )
        RadarAppState.appendLog(
            "REPLAY",
            killSwitchReason ?: "Stopped Open Headunit Continuous Scripted Loop",
            isWarning = killSwitchReason != null
        )
    }

    fun startReplay() {
        if (SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) {
            stopOpenHeadunitLoop()
        }
        if (SelfModeDriveReplayEngine._state.value.isRunning) return
        SelfModeDriveReplayEngine.corridorFrameIndex = 0
        SelfModeDriveReplayEngine.loopDistanceAlongRouteMeters = 0.0
        SelfModeDriveReplayEngine.freeDriveDistanceAlongPathMeters = 0.0
        SelfModeDriveReplayEngine.loopActiveStepIndex = 0
        SelfModeDriveReplayEngine.loopWatchdog.reset()
        SelfModeDriveReplayEngine.faultExpiresAtMs = 0L
        SelfModeDriveReplayEngine.resetEphemeralLiveGaugeAndMotion()
        SelfModeDriveReplayEngine.updateReplayState(
            SelfModeDriveReplayEngine._state.value.copy(
                isRunning = true,
                isSimulationLoopActive = false,
                loopPhaseLabel = "Standby",
                activeFault = ReplayFaultMode.NONE,
                faultRemainingSec = 0,
                killSwitchNotice = null
            )
        )
        RadarAppState.appendLog("REPLAY", "Started SYNC 4A Self-Mode Drive Replay (NY-9A -> W 79th -> Columbus -> E 84th)")

        if (!SelfModeDriveReplayEngine._state.value.isFreeDrive) {
            RadarAppState.updateActiveDestination(SelfModeCorridorFixtures.ny9aDestination)
            RadarAppState.updateRoutePoints(SelfModeCorridorFixtures.corridorRoutePlan.points)
            RadarAppState.updateRouteAlternatives(listOf(SelfModeCorridorFixtures.corridorRoutePlan), 0)
            RadarAppState.updateActiveRouteStepState(SelfModeCorridorFixtures.corridorRoutePlan, 0)
        }

        SelfModeDriveReplayEngine.emitCorridorTick()

        SelfModeDriveReplayEngine.replayJob?.cancel()
        SelfModeDriveReplayEngine.replayJob = SelfModeDriveReplayEngine.scope.launch {
            while (isActive && SelfModeDriveReplayEngine._state.value.isRunning) {
                delay(SelfModeDriveReplayEngine.REPLAY_TICK_MS)
                if (!SelfModeDriveReplayEngine._state.value.isRunning) break
                SelfModeDriveReplayEngine.corridorFrameIndex =
                    (SelfModeDriveReplayEngine.corridorFrameIndex + 1) % SelfModeDriveReplayEngine.LOOP_NAV_DURATION_SEC
                SelfModeDriveReplayEngine.emitCorridorTick()
            }
        }
    }

    fun stopReplay(killSwitchReason: String? = null) {
        if (SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) {
            stopOpenHeadunitLoop(killSwitchReason)
            return
        }
        SelfModeDriveReplayEngine.replayJob?.cancel()
        SelfModeDriveReplayEngine.replayJob = null
        SelfModeDriveReplayEngine.faultResetJob?.cancel()
        SelfModeDriveReplayEngine.faultResetJob = null
        SelfModeDriveReplayEngine.faultExpiresAtMs = 0L
        SelfModeDriveReplayEngine.loopDistanceAlongRouteMeters = 0.0
        SelfModeDriveReplayEngine.freeDriveDistanceAlongPathMeters = 0.0
        SelfModeDriveReplayEngine.loopActiveStepIndex = 0
        SelfModeDriveReplayEngine.loopWatchdog.reset()
        SelfModeDriveReplayEngine.hasSyntheticThreatOverride = false

        RadarAppState.updateActiveDestination(null)
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateRoutePoints(emptyList())
        RadarAppState.updateRouteAlternatives(emptyList(), 0)
        RadarAppState.updateActiveRouteStepState(null, 0)
        RadarAppState.clearActiveNavigationState()
        RadarAppState.updateDeadReckoningState(DeadReckoningState())
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
        SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = false)
        SelfModeDriveReplayEngine.resetEphemeralLiveGaugeAndMotion()
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "TomTom Navigation Ready")
        if (!RadarAppState.carSessionActive.value) {
            ClusterPacketMirrorBus.resetToIdle()
        }

        val prev = SelfModeDriveReplayEngine._state.value
        SelfModeDriveReplayEngine.updateReplayState(
            prev.copy(
                isRunning = false,
                isSimulationLoopActive = false,
                loopPhaseLabel = "Standby",
                isFreeDrive = false,
                activeFault = ReplayFaultMode.NONE,
                faultRemainingSec = 0,
                bogeyPreset = ReplayBogeyPreset.CLEAR_0,
                corridorSegmentLabel = "Standby",
                simulatedSpeedMph = 0.0,
                simulatedAltitudeFeet = 120,
                stepDistanceLabel = "--",
                killSwitchNotice = killSwitchReason
            )
        )
        RadarAppState.appendLog(
            "REPLAY",
            killSwitchReason ?: "Stopped SYNC 4A Self-Mode Drive Replay",
            isWarning = killSwitchReason != null
        )
    }

    fun toggleFreeDrive() {
        val nextFreeDrive = !SelfModeDriveReplayEngine._state.value.isFreeDrive
        SelfModeDriveReplayEngine._state.value = SelfModeDriveReplayEngine._state.value.copy(
            isFreeDrive = nextFreeDrive,
            activeFault = if (nextFreeDrive) ReplayFaultMode.NONE else SelfModeDriveReplayEngine._state.value.activeFault,
            faultRemainingSec = if (nextFreeDrive) 0 else SelfModeDriveReplayEngine._state.value.faultRemainingSec
        )
        if (!SelfModeDriveReplayEngine._state.value.isRunning) {
            startReplay()
            SelfModeDriveReplayEngine._state.value = SelfModeDriveReplayEngine._state.value.copy(isFreeDrive = nextFreeDrive)
        }
        if (nextFreeDrive) {
            RadarAppState.updateActiveDestination(null)
            RadarAppState.updateNavStepPreview(null)
            RadarAppState.updateRoutePoints(emptyList())
            RadarAppState.updateRouteAlternatives(emptyList(), 0)
            RadarAppState.updateActiveRouteStepState(null, 0)
            RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Self-Mode Free-Drive")
            if (!RadarAppState.carSessionActive.value) {
                ClusterPacketMirrorBus.resetToIdle()
            }
            RadarAppState.appendLog("REPLAY", "Switched to Free-Drive mode (live road/city/state/heading/alt active)")
        } else {
            RadarAppState.appendLog("REPLAY", "Restored NY-9A Corridor active route guidance")
        }
        SelfModeDriveReplayEngine.emitCorridorTick()
    }

    fun triggerRapidCompoundTurns() {
        ensureRunningInGuidedMode()
        val nowMs = System.currentTimeMillis()
        SelfModeDriveReplayEngine.faultExpiresAtMs = nowMs + SelfModeDriveReplayEngine.RAPID_TURNS_DURATION_MS
        SelfModeDriveReplayEngine._state.value = SelfModeDriveReplayEngine._state.value.copy(
            activeFault = ReplayFaultMode.RAPID_COMPOUND_TURNS,
            faultRemainingSec = (SelfModeDriveReplayEngine.RAPID_TURNS_DURATION_MS / 1000L).toInt()
        )
        RadarAppState.appendLog("REPLAY", "Injected Rapid Compound Turns (<350 ft Primary -> NEXT -> THEN cascade)")
        SelfModeDriveReplayEngine.emitCorridorTick()
        scheduleFaultAutoClear(ReplayFaultMode.RAPID_COMPOUND_TURNS, SelfModeDriveReplayEngine.RAPID_TURNS_DURATION_MS)
    }

    fun triggerBriefReroute() {
        ensureRunningInGuidedMode()
        val nowMs = System.currentTimeMillis()
        SelfModeDriveReplayEngine.faultExpiresAtMs = nowMs + SelfModeDriveReplayEngine.BRIEF_REROUTE_DURATION_MS
        SelfModeDriveReplayEngine._state.value = SelfModeDriveReplayEngine._state.value.copy(
            activeFault = ReplayFaultMode.BRIEF_REROUTE,
            faultRemainingSec = 3
        )
        RadarAppState.appendLog("REPLAY", "Injected Brief Reroute burst (2.5s)")
        SelfModeDriveReplayEngine.emitCorridorTick()
        scheduleFaultAutoClear(ReplayFaultMode.BRIEF_REROUTE, SelfModeDriveReplayEngine.BRIEF_REROUTE_DURATION_MS)
    }

    fun triggerTransverseGpsDropout() {
        if (!SelfModeDriveReplayEngine._state.value.isRunning) {
            startReplay()
        }
        val nowMs = System.currentTimeMillis()
        SelfModeDriveReplayEngine.faultExpiresAtMs = nowMs + SelfModeDriveReplayEngine.GPS_DROPOUT_DURATION_MS
        SelfModeDriveReplayEngine._state.value = SelfModeDriveReplayEngine._state.value.copy(
            activeFault = ReplayFaultMode.GPS_DROPOUT,
            faultRemainingSec = (SelfModeDriveReplayEngine.GPS_DROPOUT_DURATION_MS / 1000L).toInt()
        )
        RadarAppState.appendLog("REPLAY", "Injected Transverse GPS Dropout (12s GNSS loss -> <15m lock recovery)", isWarning = true)
        SelfModeDriveReplayEngine.emitCorridorTick()
        scheduleFaultAutoClear(ReplayFaultMode.GPS_DROPOUT, SelfModeDriveReplayEngine.GPS_DROPOUT_DURATION_MS)
    }

    private fun ensureRunningInGuidedMode() {
        if (!SelfModeDriveReplayEngine._state.value.isRunning) {
            startReplay()
        }
        if (SelfModeDriveReplayEngine._state.value.isFreeDrive) {
            SelfModeDriveReplayEngine._state.value = SelfModeDriveReplayEngine._state.value.copy(isFreeDrive = false)
        }
    }

    private fun scheduleFaultAutoClear(fault: ReplayFaultMode, durationMs: Long) {
        SelfModeDriveReplayEngine.faultResetJob?.cancel()
        SelfModeDriveReplayEngine.faultResetJob = SelfModeDriveReplayEngine.scope.launch {
            delay(durationMs)
            if (SelfModeDriveReplayEngine._state.value.activeFault == fault) {
                val nowMs = System.currentTimeMillis()
                SelfModeDriveReplayEngine.faultExpiresAtMs = 0L
                if (fault == ReplayFaultMode.GPS_DROPOUT) {
                    RadarAppState.updateDeadReckoningState(DeadReckoningState(isActive = false, isReconciling = false))
                    RadarAppState.updateGpsLossMuteState(GpsLossMuteState(isGpsLost = false, isMutedForGpsLoss = false))
                    RadarAppState.appendLog("REPLAY", "Transverse GPS Dropout recovered: valid GNSS lock (±6.5m < 15m)")
                } else if (fault == ReplayFaultMode.BRIEF_REROUTE) {
                    RadarAppState.appendLog("REPLAY", "Brief Reroute completed: resumed NY-9A guidance")
                }
                SelfModeDriveReplayEngine._state.value = SelfModeDriveReplayEngine._state.value.copy(
                    activeFault = ReplayFaultMode.NONE,
                    faultRemainingSec = 0
                )
                if (SelfModeDriveReplayEngine._state.value.isRunning) {
                    SelfModeDriveReplayEngine.emitCorridorTick(nowMs)
                }
            }
        }
    }

    private fun resetLoopCycleEphemeralState(nowMs: Long, firePreResetHardwareRearm: Boolean) {
        lockoutTransitionJob?.cancel()
        lockoutTransitionJob = null
        currentActiveLaserAction = null
        isQuietRideGuardCurrentlyActive = false
        simulatedUserMutedOverride = null

        val currentState = SelfModeDriveReplayEngine._state.value
        val selectedProfile = currentState.detectorProfile
        val hasEnabledRearmRx = currentState.activeScript.enabledActions.any {
            it.actionType == LoopActionType.LASER_JAMMER_HARDWARE_REARM_RX
        }
        if (firePreResetHardwareRearm && hasEnabledRearmRx && simulatedJammerReceiveOnlyLatched) {
            if (selectedProfile.isUnidenProfile) {
                // Strictly inbound RX 3=1 hardware re-arm frame prior to cycle reset
                feedEphemeralUnidenCommandResponseRx(selectedProfile, "BTdnGDEND:3=1")
            }
            simulatedJammerReceiveOnlyLatched = false
            RadarAppState.updateLaserJammerState(LaserJammerState.NONE)
        } else if (!firePreResetHardwareRearm) {
            simulatedJammerReceiveOnlyLatched = false
            RadarAppState.updateLaserJammerState(LaserJammerState.NONE)
        }

        synchronized(beatStateLock) {
            beatActivatedAtSec.clear()
            completedBeatIdsInCycle.clear()
            hardwareRearmRxFiredIds.clear()
            lockoutTransitionFiredIds.clear()
            autoDisarmFiredIds.clear()
        }
        synchronized(SelfModeDriveReplayEngine.loopTrailPoints) {
            SelfModeDriveReplayEngine.loopTrailPoints.clear()
        }
        SelfModeDriveReplayEngine.loopDistanceAlongRouteMeters = 0.0
        SelfModeDriveReplayEngine.freeDriveDistanceAlongPathMeters = 0.0
        SelfModeDriveReplayEngine.loopActiveStepIndex = 0
        SelfModeDriveReplayEngine.loopWatchdog.reset()

        RadarAppState.updateBreadcrumbs7Day(emptyList(), 0)
        RadarAppState.clearDriverReportedAlerts()
        RadarAppState.dismissCompletedTripSummary()
        RadarAppState.cancelInstantMute()
        RadarAppState.setR8Muted(false, dispatchHardwareCommand = false)
        RadarAppState.updateDeadReckoningState(DeadReckoningState())
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
        RadarAppState.updateUpcomingRoadControls(emptyList())
        RadarAppState.updateActiveCameraAlert(null)
        RadarAppState.updateDetectorHardwareMuteReason(null)
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
        RadarAppState.updateActiveNormalizedBogeys(emptyList())
        RadarAppState.updateRfIntelligence(bogeys = 0, instantOn = false, suppressionReason = null)
        RadarAppState.updateActiveHotspotAlert(null)
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.ROUTE_CORRIDOR)
        clearEphemeralUnidenAlerts(selectedProfile)
        clearEphemeralV1LoopTableIfActive()
        SelfModeDriveReplayEngine.resetEphemeralLiveGaugeAndMotion()

        // Seed active route polyline immediately so step 0 interpolates directly along RadarAppState.routePoints
        RadarAppState.updateActiveDestination(SelfModeCorridorFixtures.ny9aDestination)
        RadarAppState.updateRoutePoints(SelfModeCorridorFixtures.corridorRoutePlan.points)
        RadarAppState.updateRouteAlternatives(listOf(SelfModeCorridorFixtures.corridorRoutePlan), 0)
        RadarAppState.updateActiveRouteStepState(SelfModeCorridorFixtures.corridorRoutePlan, 0)

        applyDetectorProfileNow(selectedProfile)
        RadarAppState.updateEphemeralSimulationEncounters(
            SelfModeCorridorFixtures.buildLoopEphemeralHeatmapEncounters(nowMs)
        )
    }

    /**
     * Segment 1 — Script-Driven Active Navigation:
     * Evaluates enabled [LoopBeatAction] time (`elapsedSec`/`segmentSec`) and Haversine geofence
     * triggers (`lat`/`lon` within `radiusMeters`), synthesizing real raw 11.15 packets into
     * ephemeral adapters while honoring active user Settings and Garage profile.
     */
    private fun emitLoopNavSecond(
        sec: Int,
        navDurationSec: Int,
        cycleStartedAtMs: Long,
        nowMs: Long,
        forcedBeatId: String? = null
    ) {
        val scaledPoseSec = if (navDurationSec == SelfModeDriveReplayEngine.LOOP_NAV_DURATION_SEC) {
            sec.coerceIn(0, SelfModeDriveReplayEngine.LOOP_NAV_DURATION_SEC - 1)
        } else {
            ((sec.toDouble() / max(navDurationSec - 1, 1).toDouble()) *
                (SelfModeDriveReplayEngine.LOOP_NAV_DURATION_SEC - 1))
                .roundToInt()
                .coerceIn(0, SelfModeDriveReplayEngine.LOOP_NAV_DURATION_SEC - 1)
        }
        val basePose = SelfModeDriveReplayEngine.interpolateLoopCorridorPose(scaledPoseSec)
        val carPoint = LatLngPoint(basePose.lat, basePose.lng)
        val headingDeg = basePose.bearingDeg.toDouble()

        val currentState = SelfModeDriveReplayEngine._state.value
        val activeScript = currentState.activeScript
        val selectedProfile = currentState.detectorProfile
        applyDetectorProfileNow(selectedProfile)

        // Evaluate all enabled Nav-phase beats (time + Haversine location triggers)
        val activeBeats = evaluateActiveNavBeats(
            script = activeScript,
            sec = sec,
            carPoint = carPoint,
            forcedBeatId = forcedBeatId
        )

        val navBaselineBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.NAV_CORRIDOR_START }
        val wazeBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.WAZE_HAZARD }
        val overspeedBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.OVERSPEED_RISK_SPIKE }
        val roadControlBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.ROAD_CONTROL_CAMERA }
        val multiBogeyBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.MULTI_BOGEY_STACK }
        val ioGhostBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.IO_KA_GHOST_TAIL }
        val laserJammerBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.LASER_JAMMER_SEQUENCE }
        val rearmRxBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.LASER_JAMMER_HARDWARE_REARM_RX }
        val lockoutOrQuietRideBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE }
        val rerouteBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.ROUTE_OFF_COURSE_REROUTE }
        val gpsLossBeat = activeBeats.firstOrNull { it.action.actionType == LoopActionType.GPS_LOSS_RECOVERY }

        // Resolve speed & speed limit (honoring OVERSPEED_RISK_SPIKE beat)
        val effectiveSpeedMph = overspeedBeat?.action?.speedMph ?: basePose.speedMph
        val effectiveSpeedLimitMph = if (overspeedBeat != null && effectiveSpeedMph > 45.0) {
            50
        } else {
            basePose.speedLimitMph
        }
        val pose = basePose.copy(
            speedMph = effectiveSpeedMph,
            speedLimitMph = effectiveSpeedLimitMph
        )

        val isRapidCompoundTurns = navBaselineBeat != null && scaledPoseSec in 45..69
        val isBriefReroute = rerouteBeat != null
        val isRecalculatingNow = rerouteBeat != null && rerouteBeat.elapsedInBeatSec < 3
        val isGpsDropout = gpsLossBeat != null

        val accuracyMeters = if (isGpsDropout) 48.0f else 6.5f
        val location = SelfModeDriveReplayEngine.buildReplayLocation(pose, nowMs, accuracyMeters)
        if (!isGpsDropout) {
            SelfModeDriveReplayEngine.lastValidReplayLocation = location
        }

        // Publish Location, Road, Speed Limit, and Free-Drive Info
        RadarAppState.updateLocation(location)
        RadarAppState.updateCurrentRoadName(pose.currentRoad)
        RadarAppState.updateSpeedLimitMph(pose.speedLimitMph)
        RadarAppState.updateFreeDriveLocationInfo(
            FreeDriveLocationInfo(
                streetName = pose.currentRoad,
                city = "New York",
                state = "NY",
                altitudeFeet = if (isGpsDropout) null else pose.altitudeFeet,
                updatedAtMs = nowMs
            )
        )

        // GPS Dropout & < 15m Recovery
        if (isGpsDropout) {
            val elapsedLossMs = ((gpsLossBeat!!.elapsedInBeatSec) + 1) * 1000L
            RadarAppState.updateDeadReckoningState(
                DeadReckoningState(
                    isActive = true,
                    isReconciling = false,
                    isRouteSnapped = true,
                    elapsedMs = elapsedLossMs,
                    imputedDistanceMeters = (elapsedLossMs / 1000.0) * (pose.speedMph * SelfModeDriveReplayEngine.MPH_TO_MPS),
                    speedMps = pose.speedMph * SelfModeDriveReplayEngine.MPH_TO_MPS,
                    speedSource = "Open Headunit Loop DR"
                )
            )
            RadarAppState.updateGpsLossMuteState(
                GpsLossMuteState(
                    isGpsLost = true,
                    isMutedForGpsLoss = true,
                    entryLat = pose.lat,
                    entryLng = pose.lng,
                    entryRoadName = pose.currentRoad,
                    lostSinceMs = nowMs - elapsedLossMs,
                    shouldPromptSaveZone = true
                )
            )
        } else {
            if (RadarAppState.deadReckoningState.value.isActive) {
                RadarAppState.updateDeadReckoningState(DeadReckoningState())
            }
            if (RadarAppState.gpsLossMuteState.value.isGpsLost || RadarAppState.gpsLossMuteState.value.shouldPromptSaveZone) {
                RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
            }
        }

        // Active Route & Step Preview
        val activePlan = SelfModeCorridorFixtures.corridorRoutePlan
        val activeStepIdx = pose.stepIndex
        if (RadarAppState.activeDestination.value?.placeId != SelfModeCorridorFixtures.ny9aDestination.placeId) {
            RadarAppState.updateActiveDestination(SelfModeCorridorFixtures.ny9aDestination)
        }
        RadarAppState.updateRoutePoints(activePlan.points)
        RadarAppState.updateRouteAlternatives(listOf(activePlan), 0)
        RadarAppState.updateActiveRouteStepState(activePlan, activeStepIdx)

        val initialStepMeters = ActiveNavigationState.resolveFixedLegDistanceMeters(
            steps = activePlan.steps,
            stepIndex = activeStepIdx
        ).coerceAtLeast(150)
        val preview = NavStepPreview(
            instruction = if (isRecalculatingNow) "Recalculating route..." else pose.instruction,
            roadName = pose.maneuverRoad,
            distanceMeters = pose.stepDistanceMeters,
            remainingMeters = pose.remainingMeters,
            remainingSeconds = pose.remainingSeconds,
            maneuverDirection = pose.maneuverDirection,
            isRecalculating = isRecalculatingNow,
            routingProvider = "Open Headunit Loop",
            stepInitialDistanceMeters = initialStepMeters,
            laneGuidance = pose.laneGuidance,
            exitNumber = pose.exitNumber,
            isHighwayRoad = pose.isHighway,
            nextStep = pose.nextStep
        )
        RadarAppState.updateNavStepPreview(preview)
        RadarAppState.updateActiveNavigationState(
            ActiveNavigationState.fromRoute(
                destination = SelfModeCorridorFixtures.ny9aDestination,
                steps = activePlan.steps,
                requestedStepIndex = activeStepIdx,
                remainingManeuverDistanceMeters = preview.distanceMeters,
                laneGuidance = preview.laneGuidance,
                destinationRemainingMeters = preview.remainingMeters,
                destinationRemainingSeconds = preview.remainingSeconds,
                currentRoad = pose.currentRoad,
                isRerouting = isRecalculatingNow,
                activeStepPreview = preview,
                nowEpochMs = nowMs
            )
        )
        RadarAppState.updateNavSdkStatus(
            NavSdkStatus.NAVIGATING,
            if (isRecalculatingNow) "Recalculating (Loop Reroute)..." else "Open Headunit Loop -> ${SelfModeCorridorFixtures.ny9aDestination.name}"
        )

        // 1. Hardware RX 3=1 Re-Arm (strictly inbound RX telemetry prior to cycle reset)
        if (rearmRxBeat != null) {
            val shouldFire = synchronized(beatStateLock) {
                hardwareRearmRxFiredIds.add(rearmRxBeat.action.id)
            }
            if (shouldFire) {
                if (selectedProfile.isUnidenProfile) {
                    feedEphemeralUnidenCommandResponseRx(selectedProfile, "BTdnGDEND:3=1")
                }
                simulatedJammerReceiveOnlyLatched = false
                RadarAppState.updateLaserJammerState(LaserJammerState.NONE)
                RadarAppState.appendLog(
                    "REPLAY",
                    "Simulated Hardware RX 3=1 Jammer Re-Arm (${selectedProfile.label}) prior to cycle reset"
                )
            }
        }

        // 2. Road Controls (Traffic Light + Stop Sign) + Co-located MRCD / RLC Camera (all profiles incl. STANDALONE_GPS)
        if (roadControlBeat != null) {
            val (controls, cameraAlert) = SelfModeCorridorFixtures.buildRoadControlAndCameraFixtures(
                action = roadControlBeat.action,
                carPoint = carPoint,
                headingDeg = headingDeg,
                nowMs = nowMs,
                isStandaloneGps = selectedProfile == LoopDetectorProfile.STANDALONE_GPS
            )
            RadarAppState.updateUpcomingRoadControls(controls)
            RadarAppState.updateActiveCameraAlert(cameraAlert)
        } else {
            if (RadarAppState.upcomingRoadControls.value.isNotEmpty()) {
                RadarAppState.updateUpcomingRoadControls(emptyList())
            }
            if (RadarAppState.activeCameraAlert.value != null) {
                RadarAppState.updateActiveCameraAlert(null)
            }
        }

        // 3. Waze Hazards & Hotspot Overlays (works across all profiles incl. STANDALONE_GPS)
        var wazeAlerts: List<RoadAlert> = emptyList()
        var hotspotAlert: UpcomingHotspotAlert? = null
        if (wazeBeat != null) {
            wazeAlerts = SelfModeCorridorFixtures.buildWazeHazardOverHeatmapFixtures(
                action = wazeBeat.action,
                carPoint = carPoint,
                cycleStartedAtMs = cycleStartedAtMs
            )
            RadarAppState.updateSabreAlerts(wazeAlerts, wazeAlerts, FilterMode.ROUTE_CORRIDOR)
            RadarAppState.updateActiveHotspotAlert(null)
        } else if (multiBogeyBeat != null) {
            val (multiWaze, multiHotspot) = SelfModeCorridorFixtures.buildMultiThreatWazeAndHotspotFixtures(
                carPoint = carPoint,
                headingDeg = headingDeg,
                elapsedInBeatSec = multiBogeyBeat.elapsedInBeatSec,
                durationSec = multiBogeyBeat.totalWindowSec,
                nowMs = nowMs
            )
            wazeAlerts = multiWaze
            hotspotAlert = multiHotspot
            RadarAppState.updateSabreAlerts(wazeAlerts, wazeAlerts, FilterMode.ROUTE_CORRIDOR)
            RadarAppState.updateActiveHotspotAlert(hotspotAlert)
        } else {
            RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.ROUTE_CORRIDOR)
            RadarAppState.updateActiveHotspotAlert(null)
        }

        // 4. Radar / Laser RF Frame Synthesis via Ephemeral Adapters
        val effectiveMuted = resolveEffectiveMuted(nowMs)
        isQuietRideGuardCurrentlyActive = false
        currentActiveLaserAction = null

        var activeRadar: UnidenAlert? = null
        var activePreset = if (selectedProfile == LoopDetectorProfile.STANDALONE_GPS) {
            ReplayBogeyPreset.DISCONNECTED_NO_R8
        } else {
            ReplayBogeyPreset.CLEAR_0
        }

        if (selectedProfile != LoopDetectorProfile.STANDALONE_GPS) {
            when {
                laserJammerBeat != null -> {
                    activeRadar = applyLaserJammerBeat(
                        beat = laserJammerBeat,
                        profile = selectedProfile,
                        effectiveMuted = effectiveMuted,
                        nowMs = nowMs
                    )
                    activePreset = if (selectedProfile.supportsDirectionalArrows) {
                        ReplayBogeyPreset.SINGLE_R8
                    } else {
                        ReplayBogeyPreset.R4_OMNI
                    }
                }

                ioGhostBeat != null -> {
                    activeRadar = applyIoKaGhostTailBeat(
                        beat = ioGhostBeat,
                        profile = selectedProfile,
                        effectiveMuted = effectiveMuted,
                        nowMs = nowMs
                    )
                    activePreset = if (activeRadar != null) {
                        if (selectedProfile.supportsDirectionalArrows) ReplayBogeyPreset.SINGLE_R8 else ReplayBogeyPreset.R4_OMNI
                    } else {
                        ReplayBogeyPreset.CLEAR_0
                    }
                }

                multiBogeyBeat != null -> {
                    activeRadar = applyMultiBogeyStackBeat(
                        beat = multiBogeyBeat,
                        profile = selectedProfile,
                        effectiveMuted = effectiveMuted,
                        nowMs = nowMs
                    )
                    activePreset = if (selectedProfile.supportsDirectionalArrows) {
                        ReplayBogeyPreset.MULTI_3_R8
                    } else {
                        ReplayBogeyPreset.R4_OMNI
                    }
                }

                lockoutOrQuietRideBeat != null -> {
                    activeRadar = applyLockoutOrQuietRideBeat(
                        beat = lockoutOrQuietRideBeat,
                        profile = selectedProfile,
                        effectiveMuted = effectiveMuted,
                        nowMs = nowMs
                    )
                    activePreset = if (selectedProfile.supportsDirectionalArrows) {
                        ReplayBogeyPreset.SINGLE_R8
                    } else {
                        ReplayBogeyPreset.R4_OMNI
                    }
                }

                roadControlBeat != null -> {
                    activeRadar = applyRoadControlMrcdCorroboration(
                        beat = roadControlBeat,
                        profile = selectedProfile,
                        effectiveMuted = effectiveMuted,
                        nowMs = nowMs
                    )
                    activePreset = if (selectedProfile.supportsDirectionalArrows) {
                        ReplayBogeyPreset.SINGLE_R8
                    } else {
                        ReplayBogeyPreset.R4_OMNI
                    }
                }

                else -> {
                    clearRadarOnly(selectedProfile, nowMs)
                }
            }
        } else {
            clearRadarOnly(selectedProfile, nowMs)
        }

        // 5. Enforcement Risk calculation reflecting overspeed, radar, Waze, and camera beats
        val riskState = buildNavEnforcementRisk(
            overspeedBeat = overspeedBeat,
            wazeBeat = wazeBeat,
            roadControlBeat = roadControlBeat,
            activeRadar = activeRadar,
            effectiveSpeedMph = effectiveSpeedMph,
            effectiveSpeedLimitMph = effectiveSpeedLimitMph,
            profile = selectedProfile,
            nowMs = nowMs
        )
        RadarAppState.updateEnforcementRisk(riskState)

        // Append any ephemeral in-memory user-reported alerts created via REPORT button during the loop
        val driverReports = RadarAppState.driverReportedAlerts.value
        val combinedWaze = if (driverReports.isEmpty()) wazeAlerts else (wazeAlerts + driverReports)
        if (driverReports.isNotEmpty()) {
            RadarAppState.updateSabreAlerts(combinedWaze, combinedWaze, FilterMode.ROUTE_CORRIDOR)
        }

        SelfModeDriveReplayEngine.recomputeUnifiedThreats(
            carPoint = carPoint,
            headingDeg = headingDeg,
            activeRadar = activeRadar,
            aheadAlerts = combinedWaze,
            upcomingHotspot = hotspotAlert,
            nowMs = nowMs
        )

        val completedSnapshot = synchronized(beatStateLock) { completedBeatIdsInCycle.toSet() }
        val focalBeat = selectFocalActiveBeat(activeBeats)

        val radarCountSoFar = if (selectedProfile == LoopDetectorProfile.STANDALONE_GPS) {
            0
        } else {
            completedSnapshot.count { id ->
                activeScript.actions.firstOrNull { it.id == id }?.actionType in setOf(
                    LoopActionType.MULTI_BOGEY_STACK,
                    LoopActionType.IO_KA_GHOST_TAIL,
                    LoopActionType.LASER_JAMMER_SEQUENCE,
                    LoopActionType.LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE
                )
            } + (if (activeRadar != null) 1 else 0)
        }
        val hazardCountSoFar = completedSnapshot.count { id ->
            activeScript.actions.firstOrNull { it.id == id }?.actionType in setOf(
                LoopActionType.WAZE_HAZARD,
                LoopActionType.ROAD_CONTROL_CAMERA
            )
        } + (if (wazeBeat != null || roadControlBeat != null) 1 else 0) + driverReports.size

        SelfModeDriveReplayEngine.recordEphemeralLoopStepTelemetry(
            lat = pose.lat,
            lng = pose.lng,
            speedMph = pose.speedMph,
            bearingDeg = pose.bearingDeg,
            altitudeFeet = pose.altitudeFeet,
            isGpsDropout = isGpsDropout,
            elapsedCycleSec = sec,
            activeDestinationName = SelfModeCorridorFixtures.ny9aDestination.name,
            radarHitsCount = radarCountSoFar,
            hazardHitsCount = hazardCountSoFar,
            nowMs = nowMs
        )

        if (!RadarAppState.carSessionActive.value) {
            SelfModeDriveReplayEngine.emitBenchClusterPacketPreview(
                destination = SelfModeCorridorFixtures.ny9aDestination,
                step = preview,
                currentRoad = pose.currentRoad,
                speedMps = pose.speedMph * SelfModeDriveReplayEngine.MPH_TO_MPS,
                activePlan = activePlan,
                nowMs = nowMs
            )
        }

        val activeFault = when {
            isGpsDropout -> ReplayFaultMode.GPS_DROPOUT
            isBriefReroute -> ReplayFaultMode.BRIEF_REROUTE
            isRapidCompoundTurns -> ReplayFaultMode.RAPID_COMPOUND_TURNS
            else -> ReplayFaultMode.NONE
        }
        val faultRemSec = when {
            isGpsDropout -> (gpsLossBeat!!.totalWindowSec - gpsLossBeat.elapsedInBeatSec).coerceAtLeast(1)
            isBriefReroute -> (rerouteBeat!!.totalWindowSec - rerouteBeat.elapsedInBeatSec).coerceAtLeast(1)
            isRapidCompoundTurns -> (70 - scaledPoseSec).coerceAtLeast(1)
            else -> 0
        }
        val navPhaseLabel = formatSegmentPhaseLabel("NAV", sec, navDurationSec)
        val stepDistLabel = ThreatDistanceFormatter.formatDistanceMeters(preview.distanceMeters.toDouble())

        SelfModeDriveReplayEngine.updateReplayState(
            SelfModeDriveReplayEngine._state.value.copy(
                isSimulationLoopActive = true,
                loopPhaseLabel = navPhaseLabel,
                isFreeDrive = false,
                activeFault = activeFault,
                faultRemainingSec = faultRemSec,
                bogeyPreset = activePreset,
                corridorSegmentLabel = when {
                    isGpsDropout -> "${pose.currentRoad} • GPS LOST"
                    isRecalculatingNow -> "${pose.segmentLabel} • Rerouting"
                    isRapidCompoundTurns -> "W 79th -> Columbus • Compound Turns"
                    else -> pose.segmentLabel
                },
                simulatedSpeedMph = pose.speedMph,
                simulatedAltitudeFeet = pose.altitudeFeet,
                stepDistanceLabel = stepDistLabel,
                activeBeatId = focalBeat?.action?.id,
                activeBeatLabel = focalBeat?.action?.label,
                completedBeatIds = completedSnapshot,
                tickCount = SelfModeDriveReplayEngine._state.value.tickCount + 1L
            )
        )
    }

    /**
     * Segment 2 — Gated Arrival Debrief Card:
     * Enters `ARRIVED` state cleanly, sends `navigationEnded()` to cluster, animates North-up
     * full-route overview camera with encounter-only pins, and displays the debrief card up to
     * `durationSec` (default `20s`) or early tap-dismiss / Next Beat skip.
     */
    private fun emitLoopArrivalSegment(
        arrivalAction: LoopBeatAction,
        cycleStartedAtMs: Long,
        nowMs: Long
    ) {
        lockoutTransitionJob?.cancel()
        lockoutTransitionJob = null
        currentActiveLaserAction = null
        isQuietRideGuardCurrentlyActive = false
        SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = false)
        clearEphemeralUnidenAlerts(SelfModeDriveReplayEngine._state.value.detectorProfile)
        clearEphemeralV1LoopTableIfActive()
        RadarAppState.updateActiveNormalizedBogeys(emptyList())
        RadarAppState.updateDeadReckoningState(DeadReckoningState())
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())

        val arrivalLoc = Location(SelfModeDriveReplayEngine.PROVIDER_SIMULATION_REPLAY).apply {
            latitude = arrivalAction.lat ?: SelfModeCorridorFixtures.ny9aDestination.lat
            longitude = arrivalAction.lon ?: SelfModeCorridorFixtures.ny9aDestination.lng
            bearing = 118f
            speed = 0f
            altitude = 165 * SelfModeDriveReplayEngine.FEET_TO_METERS
            accuracy = 5.5f
            time = nowMs
        }
        SelfModeDriveReplayEngine.lastValidReplayLocation = arrivalLoc
        SelfModeDriveReplayEngine.lastSimulatedSpeedMph = 0.0
        RadarAppState.updateLocation(arrivalLoc)
        RadarAppState.updateCurrentRoadName("E 84th St")
        RadarAppState.updateSpeedLimitMph(25)

        // End active navigation so ClusterNavigationController emits navigationEnded()
        RadarAppState.updateActiveDestination(null)
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateRoutePoints(emptyList())
        RadarAppState.updateRouteAlternatives(emptyList(), 0)
        RadarAppState.updateActiveRouteStepState(null, 0)
        RadarAppState.clearActiveNavigationState()
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Arrived at ${SelfModeCorridorFixtures.ny9aDestination.name}")
        if (!RadarAppState.carSessionActive.value) {
            ClusterPacketMirrorBus.resetToIdle(nowMs)
        }

        val routeSnapshot = synchronized(SelfModeDriveReplayEngine.loopTrailPoints) {
            val snap = if (SelfModeDriveReplayEngine.loopTrailPoints.size >= 2) {
                SelfModeDriveReplayEngine.loopTrailPoints.toList()
            } else {
                SelfModeCorridorFixtures.corridorRoutePlan.points
            }
            SelfModeDriveReplayEngine.loopTrailPoints.clear()
            snap
        }
        RadarAppState.updateBreadcrumbs7Day(emptyList(), 0)
        TelemetryRenderDataHub.clearLiveGForceMotion()
        val prevGauge = RadarAppState.telemetryGaugeState.value
        val liveBucket = prevGauge.liveBucket
        RadarAppState.updateTelemetryGaugeState(
            prevGauge.copy(
                currentLateralG = 0.0,
                currentLongitudinalG = 0.0,
                currentCombinedG = 0.0,
                hasGForceSignal = false,
                isSessionIdle = true
            )
        )
        val ephemeralSummary = SelfModeCorridorFixtures.buildArrivalTripSummary(
            cycleStartedAtMs = cycleStartedAtMs,
            nowMs = nowMs,
            routeSnapshot = routeSnapshot,
            liveBucket = liveBucket
        )
        // Publish strictly to in-memory completedTripSummary flow (never TripSummaryStore!)
        RadarAppState.publishCompletedTripSummary(ephemeralSummary)

        val completedSnapshot = synchronized(beatStateLock) { completedBeatIdsInCycle.toSet() }
        SelfModeDriveReplayEngine.updateReplayState(
            SelfModeDriveReplayEngine._state.value.copy(
                isSimulationLoopActive = true,
                loopPhaseLabel = "ARRIVED (waiting for dismiss)",
                isFreeDrive = false,
                activeFault = ReplayFaultMode.NONE,
                faultRemainingSec = 0,
                bogeyPreset = ReplayBogeyPreset.CLEAR_0,
                corridorSegmentLabel = "Arrived • ${SelfModeCorridorFixtures.ny9aDestination.name}",
                simulatedSpeedMph = 0.0,
                simulatedAltitudeFeet = 165,
                stepDistanceLabel = "0 ft",
                activeBeatId = arrivalAction.id,
                activeBeatLabel = arrivalAction.label,
                completedBeatIds = completedSnapshot,
                tickCount = SelfModeDriveReplayEngine._state.value.tickCount + 1L
            )
        )
    }

    /**
     * Segment 3 — Moving Free-Drive (default `45s`):
     * Resumes moving along the road-snapped Manhattan street polyline with no active route,
     * displaying the Free-Drive Location Card and cycling through Waze + raw detector frames.
     */
    private fun emitLoopFreeDriveSecond(
        sec: Int,
        freeDriveDurationSec: Int,
        freeDriveAction: LoopBeatAction,
        cycleStartedAtMs: Long,
        nowMs: Long
    ) {
        val clampedSec = sec.coerceIn(0, (freeDriveDurationSec - 1).coerceAtLeast(0))
        val baseSpeed = freeDriveAction.speedMph ?: 24.0
        val speedMph = baseSpeed + 4.0 * sin(clampedSec * 0.22)
        val speedMps = (speedMph * SelfModeDriveReplayEngine.MPH_TO_MPS).coerceAtLeast(1.0)
        if (clampedSec == 0) {
            SelfModeDriveReplayEngine.freeDriveDistanceAlongPathMeters = 0.0
            synchronized(SelfModeDriveReplayEngine.loopTrailPoints) {
                SelfModeDriveReplayEngine.loopTrailPoints.clear()
            }
            RadarAppState.updateBreadcrumbs7Day(emptyList(), 0)
            RadarAppState.updateRoutePoints(emptyList())
            RadarAppState.updateRouteAlternatives(emptyList(), 0)
            RadarAppState.updateActiveRouteStepState(null, 0)
        } else {
            val remainingTicks = (freeDriveDurationSec - clampedSec).coerceAtLeast(1)
            val neededPerTick = ((SelfModeCorridorFixtures.totalFreeDriveDistanceMeters - SelfModeDriveReplayEngine.freeDriveDistanceAlongPathMeters) / remainingTicks.toDouble())
                .coerceAtLeast(speedMps * 0.5)
            val advanceMeters = 0.4 * (speedMps * 1.0) + 0.6 * neededPerTick
            SelfModeDriveReplayEngine.freeDriveDistanceAlongPathMeters =
                (SelfModeDriveReplayEngine.freeDriveDistanceAlongPathMeters + advanceMeters)
                    .coerceIn(0.0, SelfModeCorridorFixtures.totalFreeDriveDistanceMeters)
        }

        val sample = SelfModeCorridorFixtures.samplePolylineAtDistance(
            points = SelfModeCorridorFixtures.freeDrivePolylinePoints,
            distanceAlongMeters = SelfModeDriveReplayEngine.freeDriveDistanceAlongPathMeters,
            lookaheadMeters = 12.0
        )
        val lat = sample.point.lat
        val lng = sample.point.lng
        val bearingDeg = sample.bearingDeg
        val currentRoad = SelfModeCorridorFixtures.freeDriveStreetWaypoints[
            sample.segmentIndex.coerceIn(0, SelfModeCorridorFixtures.freeDriveStreetWaypoints.lastIndex)
        ].roadName
        val altitudeFeet = (165 + 24 * sin(clampedSec * 0.14)).roundToInt()

        val location = Location(SelfModeDriveReplayEngine.PROVIDER_SIMULATION_REPLAY).apply {
            latitude = lat
            longitude = lng
            bearing = bearingDeg
            speed = (speedMph * SelfModeDriveReplayEngine.MPH_TO_MPS).toFloat()
            altitude = altitudeFeet * SelfModeDriveReplayEngine.FEET_TO_METERS
            accuracy = 6.0f
            time = nowMs
        }
        SelfModeDriveReplayEngine.lastValidReplayLocation = location
        val carPoint = LatLngPoint(lat, lng)

        // Ensure no active route is present so Top-Left displays Free-Drive Location Card
        if (RadarAppState.activeDestination.value != null) {
            RadarAppState.updateActiveDestination(null)
        }
        if (RadarAppState.navStepPreview.value != null) {
            RadarAppState.updateNavStepPreview(null)
        }
        if (RadarAppState.routePoints.value.isNotEmpty()) {
            RadarAppState.updateRoutePoints(emptyList())
            RadarAppState.updateRouteAlternatives(emptyList(), 0)
            RadarAppState.updateActiveRouteStepState(null, 0)
        }
        if (RadarAppState.activeNavigationState.value.isActive) {
            RadarAppState.clearActiveNavigationState()
        }
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Open Headunit Loop • Free-Drive")

        RadarAppState.updateLocation(location)
        RadarAppState.updateCurrentRoadName(currentRoad)
        RadarAppState.updateSpeedLimitMph(25)
        RadarAppState.updateFreeDriveLocationInfo(
            FreeDriveLocationInfo(
                streetName = currentRoad,
                city = "New York",
                state = "NY",
                altitudeFeet = altitudeFeet,
                updatedAtMs = nowMs
            )
        )

        if (clampedSec == 24) {
            RadarAppState.cancelInstantMute()
            simulatedUserMutedOverride = null
            RadarAppState.setR8Muted(false, dispatchHardwareCommand = false)
        }
        val effectiveMuted = resolveEffectiveMuted(nowMs)
        val selectedProfile = SelfModeDriveReplayEngine._state.value.detectorProfile
        applyDetectorProfileNow(selectedProfile)

        val threatWindow = SelfModeCorridorFixtures.applyLoopFreeDriveThreatWindow(
            clampedSec = clampedSec,
            carPoint = carPoint,
            bearingDeg = bearingDeg,
            currentRoad = currentRoad,
            effectiveMuted = effectiveMuted,
            cycleStartedAtMs = cycleStartedAtMs,
            nowMs = nowMs,
            freeDriveDurationSec = freeDriveDurationSec,
            detectorProfile = selectedProfile
        )

        val driverReports = RadarAppState.driverReportedAlerts.value
        val combinedWaze = if (driverReports.isEmpty()) threatWindow.wazeAlerts else (threatWindow.wazeAlerts + driverReports)
        if (driverReports.isNotEmpty()) {
            RadarAppState.updateSabreAlerts(combinedWaze, combinedWaze, FilterMode.CRUISE_CONE)
        }

        SelfModeDriveReplayEngine.recomputeUnifiedThreats(
            carPoint = carPoint,
            headingDeg = bearingDeg.toDouble(),
            activeRadar = threatWindow.activeRadar,
            aheadAlerts = combinedWaze,
            upcomingHotspot = null,
            nowMs = nowMs
        )

        val freeDriveRadarHits = if (selectedProfile == LoopDetectorProfile.STANDALONE_GPS) {
            0
        } else {
            if (clampedSec >= 24) 5 else 4
        }
        SelfModeDriveReplayEngine.recordEphemeralLoopStepTelemetry(
            lat = lat,
            lng = lng,
            speedMph = speedMph,
            bearingDeg = bearingDeg,
            altitudeFeet = altitudeFeet,
            isGpsDropout = false,
            elapsedCycleSec = SelfModeDriveReplayEngine.LOOP_NAV_DURATION_SEC + clampedSec,
            activeDestinationName = null,
            radarHitsCount = freeDriveRadarHits,
            hazardHitsCount = (if (clampedSec >= 12) 4 else 3) + driverReports.size,
            nowMs = nowMs
        )

        val completedSnapshot = synchronized(beatStateLock) { completedBeatIdsInCycle.toSet() }
        val freePhaseLabel = formatSegmentPhaseLabel("FREE DRIVE", clampedSec, freeDriveDurationSec)
        SelfModeDriveReplayEngine.updateReplayState(
            SelfModeDriveReplayEngine._state.value.copy(
                isSimulationLoopActive = true,
                loopPhaseLabel = freePhaseLabel,
                isFreeDrive = true,
                activeFault = ReplayFaultMode.NONE,
                faultRemainingSec = 0,
                bogeyPreset = threatWindow.activePreset,
                corridorSegmentLabel = "Free-Drive • $currentRoad",
                simulatedSpeedMph = speedMph,
                simulatedAltitudeFeet = altitudeFeet,
                stepDistanceLabel = "--",
                activeBeatId = freeDriveAction.id,
                activeBeatLabel = freeDriveAction.label,
                completedBeatIds = completedSnapshot,
                tickCount = SelfModeDriveReplayEngine._state.value.tickCount + 1L
            )
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Beat Evaluation & Raw 11.15 Packet Executors
    // ---------------------------------------------------------------------------------------------

    private data class ActiveBeatInstance(
        val action: LoopBeatAction,
        val startSec: Int,
        val elapsedInBeatSec: Int,
        val totalWindowSec: Int
    )

    private fun evaluateActiveNavBeats(
        script: LoopScriptDefinition,
        sec: Int,
        carPoint: LatLngPoint,
        forcedBeatId: String?
    ): List<ActiveBeatInstance> {
        val active = ArrayList<ActiveBeatInstance>()
        val navActions = orderedEnabledNavActions(script)

        synchronized(beatStateLock) {
            for (action in navActions) {
                if (action.id in completedBeatIdsInCycle) continue
                val totalWindowSec = resolveBeatWindowSec(action)
                val existingStart = beatActivatedAtSec[action.id]
                if (existingStart != null) {
                    val elapsed = sec - existingStart
                    if (elapsed in 0 until totalWindowSec) {
                        active += ActiveBeatInstance(action, existingStart, elapsed, totalWindowSec)
                    } else if (elapsed >= totalWindowSec) {
                        beatActivatedAtSec.remove(action.id)
                        completedBeatIdsInCycle.add(action.id)
                    }
                    continue
                }

                val trigger = action.trigger
                val timeTargetSec = resolveBeatStartSec(action)
                val timeMatched = trigger.isTimeTriggered && (
                    (sec in timeTargetSec until (timeTargetSec + totalWindowSec)) ||
                        (action.actionType == LoopActionType.LASER_JAMMER_HARDWARE_REARM_RX &&
                            sec in timeTargetSec until (timeTargetSec + max(totalWindowSec, 3)))
                    )
                val locationMatched = trigger.isLocationTriggered && run {
                    val dist = AheadFilter.haversineMeters(
                        carPoint,
                        LatLngPoint(trigger.lat!!, trigger.lon!!)
                    )
                    dist <= trigger.radiusMeters
                }
                val forcedMatch = forcedBeatId != null && action.id == forcedBeatId

                if (forcedMatch || timeMatched || locationMatched) {
                    beatActivatedAtSec[action.id] = sec
                    active += ActiveBeatInstance(action, sec, 0, totalWindowSec)
                }
            }
        }
        return active
    }

    private fun selectFocalActiveBeat(activeBeats: List<ActiveBeatInstance>): ActiveBeatInstance? {
        if (activeBeats.isEmpty()) return null
        val specific = activeBeats.filter { it.action.actionType != LoopActionType.NAV_CORRIDOR_START }
        if (specific.isEmpty()) return activeBeats.first()
        return specific.maxWithOrNull(
            compareBy<ActiveBeatInstance> { beatDisplayPriority(it.action.actionType) }
                .thenBy { it.startSec }
        )
    }

    private fun beatDisplayPriority(type: LoopActionType): Int = when (type) {
        LoopActionType.LASER_JAMMER_SEQUENCE -> 100
        LoopActionType.IO_KA_GHOST_TAIL -> 95
        LoopActionType.MULTI_BOGEY_STACK -> 90
        LoopActionType.LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE -> 85
        LoopActionType.LASER_JAMMER_HARDWARE_REARM_RX -> 80
        LoopActionType.GPS_LOSS_RECOVERY -> 75
        LoopActionType.ROUTE_OFF_COURSE_REROUTE -> 70
        LoopActionType.ROAD_CONTROL_CAMERA -> 65
        LoopActionType.OVERSPEED_RISK_SPIKE -> 60
        LoopActionType.WAZE_HAZARD -> 55
        LoopActionType.NAV_CORRIDOR_START -> 10
        LoopActionType.GATED_ARRIVAL_DEBRIEF -> 50
        LoopActionType.MOVING_FREE_DRIVE -> 40
    }

    private fun applyLaserJammerBeat(
        beat: ActiveBeatInstance,
        profile: LoopDetectorProfile,
        effectiveMuted: Boolean,
        nowMs: Long
    ): UnidenAlert? {
        val action = beat.action
        currentActiveLaserAction = action
        val dir = SelfModeCorridorFixtures.parseScriptDirection(action.direction, RadarDirection.FRONT)
        val requestedState = SelfModeCorridorFixtures.parseScriptLaserJammerState(
            action.laserJammerState,
            LaserJammerState.JAMMING
        )

        val effectiveJammerState = when {
            simulatedJammerReceiveOnlyLatched -> LaserJammerState.RECEIVE_ONLY
            requestedState == LaserJammerState.DISARMED || requestedState == LaserJammerState.RECEIVE_ONLY -> {
                simulatedJammerReceiveOnlyLatched = true
                LaserJammerState.RECEIVE_ONLY
            }
            requestedState == LaserJammerState.JAMMING &&
                beat.totalWindowSec >= 4 &&
                beat.elapsedInBeatSec >= beat.totalWindowSec - 2 -> {
                // Unattended bench demonstration: transition JAMMING (02) -> DISARMED/RX-ONLY (01)
                // via simulated inbound BTdnGDEND:4=1 in the final 2 seconds of the beat.
                val shouldEmitAutoDisarm = synchronized(beatStateLock) { autoDisarmFiredIds.add(action.id) }
                if (shouldEmitAutoDisarm && profile.isUnidenProfile) {
                    feedEphemeralUnidenCommandResponseRx(profile, "BTdnGDEND:4=1")
                }
                simulatedJammerReceiveOnlyLatched = true
                LaserJammerState.RECEIVE_ONLY
            }
            else -> requestedState
        }

        if (profile == LoopDetectorProfile.V1_GEN2) {
            val payload = SelfModeCorridorFixtures.buildV1SingleAlertEspPayload(
                band = RadarBand.LASER,
                frequencyMhz = 0,
                signalBars = 8,
                direction = dir,
                isMuted = effectiveMuted
            )
            val bogeys = feedEphemeralV1EspPayload(payload)
            return SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
                bogeys = bogeys,
                nowMs = nowMs,
                isCorrelatedThreat = true
            )
        }

        // Uniden R4W (omni + jammer connected), R8W, R9W (8-slot + arrows + jammer connected)
        val rawLaserPacket = SelfModeCorridorFixtures.buildUnidenLaserJammerNineFieldPacket(
            profile = profile,
            jammerState = effectiveJammerState,
            gunIdToken = action.laserGunId,
            direction = dir,
            isMuted = effectiveMuted
        )
        val bogeys = feedEphemeralUnidenRawPacket(profile, rawLaserPacket)
        RadarAppState.updateLaserJammerState(effectiveJammerState)
        return SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
            bogeys = bogeys,
            nowMs = nowMs,
            isCorrelatedThreat = true,
            overrideJammerState = effectiveJammerState
        )
    }

    private fun applyIoKaGhostTailBeat(
        beat: ActiveBeatInstance,
        profile: LoopDetectorProfile,
        effectiveMuted: Boolean,
        nowMs: Long
    ): UnidenAlert? {
        val action = beat.action
        val burstTicks = ceil((action.durationSec ?: 2.0).coerceIn(0.5, 2.4)).toInt().coerceIn(1, 2)
        val ghostTailSec = DriverModeSilo.effectiveIoKaGhostTailDurationSec(
            RadarAppState.driverMode.value,
            RadarAppState.settings.value
        )
        val freqMhz = action.frequencyMhz?.roundToInt() ?: 34_712
        val bars = (action.signalStrength ?: 8).coerceIn(1, 8)
        val rawDir = SelfModeCorridorFixtures.parseScriptDirection(action.direction, RadarDirection.FRONT)
        val effectiveDir = if (profile.supportsDirectionalArrows) rawDir else RadarDirection.UNKNOWN

        if (beat.elapsedInBeatSec < burstTicks) {
            // Active < 2.5s Instant-On Ka burst
            val bogeys = if (profile == LoopDetectorProfile.V1_GEN2) {
                val payload = SelfModeCorridorFixtures.buildV1SingleAlertEspPayload(
                    band = RadarBand.KA,
                    frequencyMhz = freqMhz,
                    signalBars = bars,
                    direction = rawDir,
                    isMuted = effectiveMuted
                )
                feedEphemeralV1EspPayload(payload)
            } else {
                val packet = SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
                    profile = profile,
                    band = RadarBand.KA,
                    frequencyMhz = freqMhz,
                    signalBars = bars,
                    direction = rawDir,
                    field7MuteCode = if (effectiveMuted) 2 else 1,
                    includeR9wRearDuplicate = profile == LoopDetectorProfile.R9W
                )
                feedEphemeralUnidenRawPacket(profile, packet)
            }
            return SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
                bogeys = bogeys,
                nowMs = nowMs,
                isCorrelatedThreat = true,
                isInstantOnHit = true
            )
        }

        // RF dropped after < 2.5s burst: feed authentic Alert Clear into ephemeral adapter
        if (beat.elapsedInBeatSec == burstTicks) {
            clearEphemeralUnidenAlerts(profile)
            clearEphemeralV1LoopTableIfActive()
            RadarAppState.updateActiveNormalizedBogeys(emptyList())
        }

        if (ghostTailSec <= 0) {
            clearRadarOnly(profile, nowMs)
            return null
        }

        val postDropElapsed = beat.elapsedInBeatSec - burstTicks
        val remainingGhostSec = (ghostTailSec - postDropElapsed).coerceIn(1, ghostTailSec)
        val ghostAlert = UnidenAlert(
            id = "sim_io_ghost_${action.id}",
            band = RadarBand.KA,
            frequencyGhz = freqMhz / 1_000.0,
            signalBars = 1,
            maxBars = 8,
            direction = effectiveDir,
            isMuted = effectiveMuted,
            timestampMs = nowMs,
            isInstantOnHit = true,
            isGhostTail = true,
            ghostTailRemainingSec = remainingGhostSec,
            frequencyMhz = freqMhz
        )
        RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
        RadarAppState.upsertTrackedBogey(
            TrackedBogey(
                key = "KA_${freqMhz}_${effectiveDir.name}",
                alertId = ghostAlert.id,
                band = RadarBand.KA,
                frequencyGhz = ghostAlert.frequencyGhz,
                direction = effectiveDir,
                signalBars = 1,
                maxBars = 8,
                status = BogeyTelemetryStatus.LIVE_THREAT,
                detailLabel = "IO HIT • ${remainingGhostSec}s",
                isInstantOn = true,
                isPriority = true,
                lastSeenMs = nowMs
            ),
            nowMs = nowMs,
            ttlMs = 30_000L
        )
        RadarAppState.updateActiveRadarAlert(ghostAlert)
        RadarAppState.updateDetectorHardwareMuteReason(null)
        RadarAppState.updateRfIntelligence(
            bogeys = 1,
            instantOn = true,
            suppressionReason = "IO HIT • ${remainingGhostSec}s"
        )
        return ghostAlert
    }

    private fun applyMultiBogeyStackBeat(
        beat: ActiveBeatInstance,
        profile: LoopDetectorProfile,
        effectiveMuted: Boolean,
        nowMs: Long
    ): UnidenAlert? {
        val action = beat.action
        val primaryFreqMhz = action.frequencyMhz?.roundToInt() ?: 34_712
        val primaryBars = (action.signalStrength ?: 7).coerceIn(1, 8)
        val isSingleRampPhase = beat.elapsedInBeatSec < 3

        val bogeys = if (profile == LoopDetectorProfile.V1_GEN2) {
            val payload = if (isSingleRampPhase) {
                SelfModeCorridorFixtures.buildV1SingleAlertEspPayload(
                    band = RadarBand.KA,
                    frequencyMhz = primaryFreqMhz,
                    signalBars = (primaryBars - 1).coerceAtLeast(4),
                    direction = RadarDirection.FRONT,
                    isMuted = effectiveMuted
                )
            } else {
                SelfModeCorridorFixtures.buildV1MultiBogeyEspPayload(
                    primaryFreqMhz = primaryFreqMhz,
                    primaryBars = primaryBars,
                    isMuted = effectiveMuted,
                    includeJunkK = beat.elapsedInBeatSec >= 7
                )
            }
            feedEphemeralV1EspPayload(payload)
        } else {
            val packet = if (isSingleRampPhase) {
                SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
                    profile = profile,
                    band = RadarBand.KA,
                    frequencyMhz = primaryFreqMhz,
                    signalBars = (primaryBars - 1).coerceAtLeast(4),
                    direction = RadarDirection.FRONT,
                    field7MuteCode = if (effectiveMuted) 2 else 1,
                    includeR9wRearDuplicate = profile == LoopDetectorProfile.R9W
                )
            } else {
                SelfModeCorridorFixtures.buildUnidenMultiBogeyPacket(
                    profile = profile,
                    primaryFreqMhz = primaryFreqMhz,
                    primaryBars = primaryBars,
                    isMuted = effectiveMuted
                )
            }
            feedEphemeralUnidenRawPacket(profile, packet)
        }

        return SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
            bogeys = bogeys,
            nowMs = nowMs,
            isCorrelatedThreat = true
        )
    }

    private fun applyLockoutOrQuietRideBeat(
        beat: ActiveBeatInstance,
        profile: LoopDetectorProfile,
        effectiveMuted: Boolean,
        nowMs: Long
    ): UnidenAlert? {
        val action = beat.action
        val requestedBand = SelfModeCorridorFixtures.parseScriptBand(action.band, RadarBand.K)
        val requestedMuteCode = action.hardwareMuteCode ?: 3
        // Guardrail: Ka, Laser, and POP are permanently protected from lockouts
        val safeBand = if (requestedMuteCode == 3 && requestedBand in LOCKOUT_PROTECTED_BANDS) {
            RadarBand.K
        } else {
            requestedBand
        }
        val freqMhz = action.frequencyMhz?.roundToInt() ?: if (safeBand == RadarBand.K) 24_150 else 10_525
        val bars = (action.signalStrength ?: 3).coerceIn(1, 8)
        val dir = SelfModeCorridorFixtures.parseScriptDirection(action.direction, RadarDirection.SIDE)

        if (profile == LoopDetectorProfile.V1_GEN2) {
            // Exercise V1 Gen2 aux0 bit 6 K-verifier junk retraction (`isJunked = true` after initial tick)
            val isJunkedNow = beat.elapsedInBeatSec >= 1
            val payload = SelfModeCorridorFixtures.buildV1SingleAlertEspPayload(
                band = RadarBand.K,
                frequencyMhz = freqMhz,
                signalBars = bars,
                direction = dir,
                isMuted = effectiveMuted || isJunkedNow,
                isJunked = isJunkedNow
            )
            val bogeys = feedEphemeralV1EspPayload(payload)
            return SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
                bogeys = bogeys,
                nowMs = nowMs,
                suppressionReason = if (isJunkedNow) "V1 K-Verifier Junk Retracted" else null
            )
        }

        if (requestedMuteCode == 6) {
            // Quiet-Ride (`field[7] == 6`) hardware mute guard
            isQuietRideGuardCurrentlyActive = true
            val packet = SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
                profile = profile,
                band = safeBand,
                frequencyMhz = freqMhz,
                signalBars = bars,
                direction = dir,
                field7MuteCode = 6
            )
            val bogeys = feedEphemeralUnidenRawPacket(profile, packet)
            return SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
                bogeys = bogeys,
                nowMs = nowMs,
                suppressionReason = "Quiet-Ride Mute Guard (field[7]==6)"
            )
        }

        // Returning-Lockout `1 -> 3` anti-flash within `1,250 ms` (`850 ms` sub-second transition)
        val shouldScheduleSubSecondTransition = beat.elapsedInBeatSec == 0 && synchronized(beatStateLock) {
            lockoutTransitionFiredIds.add(action.id)
        }
        if (shouldScheduleSubSecondTransition) {
            val initialLivePacket = SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
                profile = profile,
                band = safeBand,
                frequencyMhz = freqMhz,
                signalBars = bars,
                direction = dir,
                field7MuteCode = 1
            )
            val initialBogeys = feedEphemeralUnidenRawPacket(profile, initialLivePacket)
            val initialAlert = SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
                bogeys = initialBogeys,
                nowMs = nowMs,
                suppressionReason = "Returning Lockout Window (1 -> 3)"
            )
            lockoutTransitionJob?.cancel()
            lockoutTransitionJob = SelfModeDriveReplayEngine.scope.launch {
                delay(RETURNING_LOCKOUT_TRANSITION_MS)
                if (!SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) return@launch
                val currentProfile = SelfModeDriveReplayEngine._state.value.detectorProfile
                if (!currentProfile.isUnidenProfile) return@launch
                val lockedPacket = SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
                    profile = currentProfile,
                    band = safeBand,
                    frequencyMhz = freqMhz,
                    signalBars = bars,
                    direction = dir,
                    field7MuteCode = 3
                )
                val lockedBogeys = feedEphemeralUnidenRawPacket(currentProfile, lockedPacket)
                SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
                    bogeys = lockedBogeys,
                    nowMs = System.currentTimeMillis(),
                    suppressionReason = "Returning Lockout Anti-Flash (1 -> 3)"
                )
            }
            return initialAlert
        }

        val lockedPacket = SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
            profile = profile,
            band = safeBand,
            frequencyMhz = freqMhz,
            signalBars = bars,
            direction = dir,
            field7MuteCode = 3
        )
        val lockedBogeys = feedEphemeralUnidenRawPacket(profile, lockedPacket)
        return SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
            bogeys = lockedBogeys,
            nowMs = nowMs,
            suppressionReason = "Returning Lockout Anti-Flash (1 -> 3)"
        )
    }

    private fun applyRoadControlMrcdCorroboration(
        beat: ActiveBeatInstance,
        profile: LoopDetectorProfile,
        effectiveMuted: Boolean,
        nowMs: Long
    ): UnidenAlert? {
        val action = beat.action
        val band = SelfModeCorridorFixtures.parseScriptBand(action.band, RadarBand.MRCD)
        val freqMhz = action.frequencyMhz?.roundToInt() ?: 24_100
        val bars = (action.signalStrength ?: 5).coerceIn(1, 8)
        val dir = SelfModeCorridorFixtures.parseScriptDirection(action.direction, RadarDirection.FRONT)

        val bogeys = if (profile == LoopDetectorProfile.V1_GEN2) {
            val payload = SelfModeCorridorFixtures.buildV1SingleAlertEspPayload(
                band = band,
                frequencyMhz = freqMhz,
                signalBars = bars,
                direction = dir,
                isMuted = effectiveMuted
            )
            feedEphemeralV1EspPayload(payload)
        } else {
            val packet = SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
                profile = profile,
                band = band,
                frequencyMhz = freqMhz,
                signalBars = bars,
                direction = dir,
                field7MuteCode = if (effectiveMuted) 2 else 1
            )
            feedEphemeralUnidenRawPacket(profile, packet)
        }
        return SelfModeCorridorFixtures.publishNormalizedBogeysToHud(
            bogeys = bogeys,
            nowMs = nowMs,
            isCorrelatedThreat = true
        )
    }

    private fun buildNavEnforcementRisk(
        overspeedBeat: ActiveBeatInstance?,
        wazeBeat: ActiveBeatInstance?,
        roadControlBeat: ActiveBeatInstance?,
        activeRadar: UnidenAlert?,
        effectiveSpeedMph: Double,
        effectiveSpeedLimitMph: Int,
        profile: LoopDetectorProfile,
        nowMs: Long
    ): EnforcementRiskState {
        val factors = mutableListOf<String>()
        var score = 18
        var radarPts = 0
        var heatmapPts = 0
        var sabrePts = 0

        if (overspeedBeat != null) {
            score = max(score, 78)
            heatmapPts = 28
            factors += "Overspeed ${effectiveSpeedMph.roundToInt()}/${effectiveSpeedLimitMph} mph"
        }
        if (activeRadar != null && !activeRadar.isMuted) {
            val pts = when (activeRadar.band) {
                RadarBand.LASER -> 70
                RadarBand.KA -> 58
                RadarBand.MRCD -> 48
                else -> 32
            }
            radarPts = pts
            score = max(score, if (overspeedBeat != null) 88 else pts + 20)
            factors += "${activeRadar.band.displayName} Active"
        }
        if (wazeBeat != null) {
            sabrePts = 28
            heatmapPts = max(heatmapPts, 28)
            score = max(score, 58)
            factors += "Waze Police + Heatmap"
        }
        if (roadControlBeat != null) {
            score = max(score, if (profile == LoopDetectorProfile.STANDALONE_GPS) 56 else 72)
            factors += "Road Control + RLC/MRCD"
        }
        if (factors.isEmpty()) {
            factors += "Nominal NY-9A Corridor"
        }
        val clampedScore = score.coerceIn(0, 100)
        val tier = when {
            clampedScore >= 70 -> RiskTier.CRITICAL
            clampedScore >= 40 -> RiskTier.MODERATE
            else -> RiskTier.LOW
        }
        return EnforcementRiskState(
            score = clampedScore,
            tier = tier,
            factors = factors,
            radarPoints = radarPts,
            heatmapPoints = heatmapPts,
            sabrePoints = sabrePts,
            updatedAtMs = nowMs
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Helper Utilities (Triggers, Jump Sync, Cleanup)
    // ---------------------------------------------------------------------------------------------

    private fun orderedEnabledNavActions(script: LoopScriptDefinition): List<LoopBeatAction> =
        script.enabledActions
            .filter {
                it.actionType != LoopActionType.GATED_ARRIVAL_DEBRIEF &&
                    it.actionType != LoopActionType.MOVING_FREE_DRIVE
            }
            .sortedBy { resolveBeatStartSec(it) }

    private fun resolveBeatStartSec(action: LoopBeatAction): Int =
        (action.trigger.segmentSec ?: action.trigger.elapsedSec ?: 0.0).toInt().coerceAtLeast(0)

    private fun resolveBeatWindowSec(action: LoopBeatAction): Int {
        if (action.actionType == LoopActionType.IO_KA_GHOST_TAIL) {
            val burstTicks = ceil((action.durationSec ?: 2.0).coerceIn(0.5, 2.4)).toInt().coerceIn(1, 2)
            val ghostTailSec = DriverModeSilo.effectiveIoKaGhostTailDurationSec(
                RadarAppState.driverMode.value,
                RadarAppState.settings.value
            )
            return burstTicks + ghostTailSec
        }
        val rawDuration = action.durationSec ?: when (action.actionType) {
            LoopActionType.NAV_CORRIDOR_START -> SelfModeDriveReplayEngine.LOOP_NAV_DURATION_SEC.toDouble()
            LoopActionType.LASER_JAMMER_HARDWARE_REARM_RX -> 2.0
            LoopActionType.GATED_ARRIVAL_DEBRIEF -> LoopScriptSchema.DEFAULT_ARRIVAL_MAX_HOLD_SEC.toDouble()
            LoopActionType.MOVING_FREE_DRIVE -> LoopScriptSchema.DEFAULT_FREE_DRIVE_DURATION_SEC.toDouble()
            else -> 10.0
        }
        return ceil(rawDuration).toInt().coerceAtLeast(1)
    }

    private fun resolveFreeDriveDurationSec(freeDriveAction: LoopBeatAction?): Int =
        freeDriveAction?.durationSec?.roundToInt()?.coerceIn(5, 300)
            ?: SelfModeDriveReplayEngine.LOOP_FREE_DRIVE_DURATION_SEC

    private fun resolveNavDurationSec(script: LoopScriptDefinition, freeDriveAction: LoopBeatAction?): Int {
        val freeSec = if (freeDriveAction != null) resolveFreeDriveDurationSec(freeDriveAction) else 0
        return (script.loopDurationSec - freeSec).coerceIn(30, 600)
    }

    private fun resolveArrivalMaxWaitMs(arrivalAction: LoopBeatAction?): Long {
        val sec = arrivalAction?.durationSec ?: LoopScriptSchema.DEFAULT_ARRIVAL_MAX_HOLD_SEC.toDouble()
        return ((sec * 1000.0).toLong() + 500L).coerceIn(2_000L, 60_500L)
    }

    private fun resolveEffectiveMuted(nowMs: Long): Boolean {
        val override = simulatedUserMutedOverride
        if (override != null) return override
        return RadarAppState.isInstantMuteActive(nowMs) ||
            RadarAppState.isManualMuteActive(nowMs) ||
            RadarAppState.r8Muted.value
    }

    private fun syncCorridorPositionForJump(
        targetBeat: LoopBeatAction,
        targetSec: Int,
        navDurationSec: Int
    ) {
        // Clear breadcrumb trail so jumping between beats never draws a diagonal artifact line
        synchronized(SelfModeDriveReplayEngine.loopTrailPoints) {
            SelfModeDriveReplayEngine.loopTrailPoints.clear()
        }
        RadarAppState.updateBreadcrumbs7Day(emptyList(), 0)

        val totalRouteMeters = SelfModeCorridorFixtures.totalCorridorDistanceMeters.toDouble().coerceAtLeast(100.0)
        val fraction = (targetSec.toDouble() / max(navDurationSec - 1, 1).toDouble()).coerceIn(0.0, 1.0)
        var targetDistance = totalRouteMeters * fraction

        // If beat has a waypoint trigger on the corridor, snap directly near that waypoint
        val wpLat = targetBeat.trigger.lat ?: targetBeat.lat
        val wpLon = targetBeat.trigger.lon ?: targetBeat.lon
        if (wpLat != null && wpLon != null) {
            val projected = projectPointOntoCorridorDistanceMeters(LatLngPoint(wpLat, wpLon))
            if (projected != null) {
                targetDistance = projected
            }
        }

        SelfModeDriveReplayEngine.loopDistanceAlongRouteMeters = targetDistance.coerceIn(0.0, totalRouteMeters)
        val steps = SelfModeCorridorFixtures.corridorRoutePlan.steps
        val resolvedStepIdx = steps.indexOfFirst { targetDistance < it.routeOffsetMeters.toDouble() - 25.0 }
            .takeIf { it >= 0 }
            ?: (steps.lastIndex.coerceAtLeast(0))
        SelfModeDriveReplayEngine.loopActiveStepIndex = resolvedStepIdx
        SelfModeDriveReplayEngine.loopWatchdog.reset()
    }

    private fun projectPointOntoCorridorDistanceMeters(target: LatLngPoint): Double? {
        val points = SelfModeCorridorFixtures.corridorRoutePlan.points
        if (points.size < 2) return null
        var bestDistMeters = Double.MAX_VALUE
        var bestAlongMeters = 0.0
        var accMeters = 0.0
        for (i in points.indices) {
            if (i > 0) {
                accMeters += AheadFilter.haversineMeters(points[i - 1], points[i])
            }
            val d = AheadFilter.haversineMeters(points[i], target)
            if (d < bestDistMeters) {
                bestDistMeters = d
                bestAlongMeters = accMeters
            }
        }
        return if (bestDistMeters <= 250.0) bestAlongMeters else null
    }

    private fun clearRadarOnly(profile: LoopDetectorProfile, nowMs: Long) {
        lockoutTransitionJob?.cancel()
        lockoutTransitionJob = null
        currentActiveLaserAction = null
        isQuietRideGuardCurrentlyActive = false
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
        RadarAppState.updateActiveNormalizedBogeys(emptyList())
        RadarAppState.updateRfIntelligence(bogeys = 0, instantOn = false, suppressionReason = null)
        RadarAppState.updateDetectorHardwareMuteReason(null)
        clearEphemeralUnidenAlerts(profile)
        clearEphemeralV1LoopTableIfActive()
    }

    private fun clearTransientBeatOverlays(profile: LoopDetectorProfile) {
        val nowMs = System.currentTimeMillis()
        clearRadarOnly(profile, nowMs)
        RadarAppState.updateUpcomingRoadControls(emptyList())
        RadarAppState.updateActiveCameraAlert(null)
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.ROUTE_CORRIDOR)
        RadarAppState.updateActiveHotspotAlert(null)
        RadarAppState.updateDeadReckoningState(DeadReckoningState())
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
    }

    private fun clearTransientStateForDisabledAction(
        action: LoopBeatAction,
        profile: LoopDetectorProfile
    ) {
        val nowMs = System.currentTimeMillis()
        when (action.actionType) {
            LoopActionType.LASER_JAMMER_SEQUENCE -> {
                clearRadarOnly(profile, nowMs)
                RadarAppState.updateLaserJammerState(LaserJammerState.NONE)
            }
            LoopActionType.IO_KA_GHOST_TAIL,
            LoopActionType.MULTI_BOGEY_STACK,
            LoopActionType.LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE -> {
                clearRadarOnly(profile, nowMs)
                if (action.actionType == LoopActionType.MULTI_BOGEY_STACK) {
                    RadarAppState.updateActiveHotspotAlert(null)
                    RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.ROUTE_CORRIDOR)
                }
            }
            LoopActionType.ROAD_CONTROL_CAMERA -> {
                RadarAppState.updateUpcomingRoadControls(emptyList())
                RadarAppState.updateActiveCameraAlert(null)
                clearRadarOnly(profile, nowMs)
            }
            LoopActionType.WAZE_HAZARD -> {
                RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.ROUTE_CORRIDOR)
            }
            LoopActionType.GPS_LOSS_RECOVERY -> {
                RadarAppState.updateDeadReckoningState(DeadReckoningState())
                RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
            }
            LoopActionType.GATED_ARRIVAL_DEBRIEF -> {
                RadarAppState.dismissCompletedTripSummary()
            }
            LoopActionType.OVERSPEED_RISK_SPIKE -> {
                RadarAppState.updateEnforcementRisk(EnforcementRiskState(updatedAtMs = nowMs))
            }
            else -> Unit
        }
    }

    private fun drainJumpChannel() {
        while (jumpChannel.tryReceive().isSuccess) {
            // discard stale jump signals
        }
    }

    private fun formatSegmentPhaseLabel(prefix: String, elapsedSec: Int, totalSec: Int): String =
        String.format(
            Locale.US,
            "%s %02d:%02d / %02d:%02d",
            prefix,
            elapsedSec / 60,
            elapsedSec % 60,
            totalSec / 60,
            totalSec % 60
        )
}
