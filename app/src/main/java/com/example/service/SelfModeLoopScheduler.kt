package com.example.service

import android.location.Location
import com.example.state.ActiveNavigationState
import com.example.state.Bogey
import com.example.state.DeadReckoningState
import com.example.state.DetectorCapabilities
import com.example.state.DetectorSessionMode
import com.example.state.EnforcementRiskState
import com.example.state.FilterMode
import com.example.state.FreeDriveLocationInfo
import com.example.state.GpsLossMuteState
import com.example.state.LatLngPoint
import com.example.state.NavSdkStatus
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.TelemetryRenderDataHub
import com.example.state.ThreatDistanceFormatter
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.uniden.UnidenAdapter
import com.example.uniden.UnidenPacketParser
import com.example.uniden.V1EspPacketCodec
import com.example.uniden.V1Gen2Adapter
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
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
 * Handles Segment 1–3 loop transition scheduling, arrival hold/timeout gating,
 * manual replay lifecycle, and fault-injection timers (rapid turns, brief reroute, GPS dropout)
 * for [SelfModeDriveReplayEngine].
 */
internal object SelfModeLoopScheduler {

    @Volatile
    private var ephemeralAdapterInitialized: Boolean = false

    @Volatile
    private var ephemeralV1AdapterInitialized: Boolean = false

    private val ephemeralLoopAdapter: UnidenAdapter by lazy {
        ephemeralAdapterInitialized = true
        UnidenAdapter(
            context = null,
            scope = null,
            initialModel = UnidenDetectorModel.R8,
            bleCommandTransport = null
        )
    }

    private val ephemeralV1LoopAdapter: V1Gen2Adapter by lazy {
        ephemeralV1AdapterInitialized = true
        V1Gen2Adapter(
            context = null,
            scope = null,
            onMuteStateUpdated = { muted ->
                RadarAppState.setR8Muted(muted)
            },
            onAnalyzerModeUpdated = { mode ->
                RadarAppState.updateV1AnalyzerMode(mode)
            }
        )
    }

    fun resetEphemeralLoopAdapter() {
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

    internal fun applyDetectorProfileNow(profile: LoopDetectorProfile) {
        val nowMs = System.currentTimeMillis()
        if (profile == LoopDetectorProfile.STANDALONE_GPS) {
            resetEphemeralLoopAdapter()
            SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = true)
            RadarAppState.updateActiveNormalizedBogeys(emptyList())
            RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.GENERIC_DETECTOR)
            return
        }
        val isMutedNow = RadarAppState.isInstantMuteActive(nowMs) ||
            RadarAppState.isManualMuteActive(nowMs) ||
            RadarAppState.r8Muted.value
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
        SelfModeDriveReplayEngine.faultExpiresAtMs = 0L
        SelfModeDriveReplayEngine.hasSyntheticThreatOverride = true

        val selectedProfile = SelfModeDriveReplayEngine._state.value.detectorProfile
        val nowMs = System.currentTimeMillis()
        RadarAppState.updateSimulationLoopActive(true)
        SelfModeDriveReplayEngine._isRunning.value = true
        resetLoopCycleEphemeralState(nowMs)

        SelfModeDriveReplayEngine.updateReplayState(
            SelfModeReplayState(
                isRunning = false,
                isSimulationLoopActive = true,
                loopPhaseLabel = "NAV 00:00 / 02:30",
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
                tickCount = SelfModeDriveReplayEngine._state.value.tickCount
            )
        )
        RadarAppState.appendLog(
            "REPLAY",
            "Started Open Headunit Continuous Scripted Loop (${selectedProfile.label} • 150s Nav -> Gated Arrival -> 45s Free-Drive)"
        )

        // Emit t=0s immediately so HUD, map, gauges, and Diagnostics reflect live state without waiting 1s
        emitLoopNavSecond(sec = 0, cycleStartedAtMs = nowMs, nowMs = nowMs)

        SelfModeDriveReplayEngine.loopJob = SelfModeDriveReplayEngine.scope.launch {
            var cycleStartedAtMs = System.currentTimeMillis()
            var isFirstCycle = true
            while (isActive && SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) {
                if (!isFirstCycle) {
                    val resetNowMs = System.currentTimeMillis()
                    cycleStartedAtMs = resetNowMs
                    // Segment 4 — Seamless Loop Reset: clear ephemeral trail, encounters, and live L bucket
                    resetLoopCycleEphemeralState(resetNowMs)
                    emitLoopNavSecond(sec = 0, cycleStartedAtMs = cycleStartedAtMs, nowMs = resetNowMs)
                }
                isFirstCycle = false

                // Segment 1 — Active Navigation (150s / 02:30)
                for (sec in 1 until SelfModeDriveReplayEngine.LOOP_NAV_DURATION_SEC) {
                    delay(SelfModeDriveReplayEngine.REPLAY_TICK_MS)
                    if (!isActive || !SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) return@launch
                    emitLoopNavSecond(
                        sec = sec,
                        cycleStartedAtMs = cycleStartedAtMs,
                        nowMs = System.currentTimeMillis()
                    )
                }

                delay(SelfModeDriveReplayEngine.REPLAY_TICK_MS)
                if (!isActive || !SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) return@launch

                // Segment 2 — Arrival Debrief Card (Gated Transition: hold until dismissed via tap or 20s timeout)
                val arrivalNowMs = System.currentTimeMillis()
                emitLoopArrivalSegment(cycleStartedAtMs = cycleStartedAtMs, nowMs = arrivalNowMs)
                val arrivalGateStartMs = System.currentTimeMillis()
                while (
                    isActive &&
                    SelfModeDriveReplayEngine._state.value.isSimulationLoopActive &&
                    RadarAppState.completedTripSummary.value != null
                ) {
                    val waitedMs = System.currentTimeMillis() - arrivalGateStartMs
                    if (waitedMs >= SelfModeDriveReplayEngine.LOOP_ARRIVAL_MAX_WAIT_MS) {
                        RadarAppState.dismissCompletedTripSummary()
                        break
                    }
                    delay(200L)
                }
                if (!isActive || !SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) return@launch

                // Segment 3 — Moving Free-Drive (45s / 00:45)
                for (freeSec in 0 until SelfModeDriveReplayEngine.LOOP_FREE_DRIVE_DURATION_SEC) {
                    if (freeSec > 0) {
                        delay(SelfModeDriveReplayEngine.REPLAY_TICK_MS)
                    }
                    if (!isActive || !SelfModeDriveReplayEngine._state.value.isSimulationLoopActive) return@launch
                    emitLoopFreeDriveSecond(
                        sec = freeSec,
                        cycleStartedAtMs = cycleStartedAtMs,
                        nowMs = System.currentTimeMillis()
                    )
                }
                delay(SelfModeDriveReplayEngine.REPLAY_TICK_MS)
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
        SelfModeDriveReplayEngine.faultExpiresAtMs = 0L
        SelfModeDriveReplayEngine.hasSyntheticThreatOverride = false

        synchronized(SelfModeDriveReplayEngine.loopTrailPoints) {
            SelfModeDriveReplayEngine.loopTrailPoints.clear()
        }
        RadarAppState.updateSimulationLoopActive(false)
        SelfModeDriveReplayEngine._isRunning.value = false
        RadarAppState.updateEphemeralSimulationEncounters(emptyList())
        RadarAppState.clearDriverReportedAlerts()
        RadarAppState.updateBreadcrumbs7Day(emptyList(), 0)
        RadarAppState.dismissCompletedTripSummary()

        // Clear all synthetic navigation, threat, GPS-loss, and radar overrides cleanly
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
        SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = false)
        RadarAppState.updateActiveNormalizedBogeys(emptyList())
        resetEphemeralLoopAdapter()
        SelfModeDriveReplayEngine.resetEphemeralLiveGaugeAndMotion()
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "TomTom Navigation Ready")
        if (!RadarAppState.carSessionActive.value) {
            ClusterPacketMirrorBus.resetToIdle()
        }

        val preservedProfile = SelfModeDriveReplayEngine._state.value.detectorProfile
        SelfModeDriveReplayEngine.updateReplayState(
            SelfModeReplayState(
                isRunning = false,
                isSimulationLoopActive = false,
                loopPhaseLabel = "Standby",
                isFreeDrive = false,
                activeFault = ReplayFaultMode.NONE,
                faultRemainingSec = 0,
                bogeyPreset = ReplayBogeyPreset.CLEAR_0,
                detectorProfile = preservedProfile,
                corridorSegmentLabel = "Standby",
                simulatedSpeedMph = 0.0,
                simulatedAltitudeFeet = 120,
                stepDistanceLabel = "--",
                killSwitchNotice = killSwitchReason,
                tickCount = SelfModeDriveReplayEngine._state.value.tickCount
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

        // Seed active route polyline immediately so step 0 interpolates directly along RadarAppState.routePoints
        if (!SelfModeDriveReplayEngine._state.value.isFreeDrive) {
            RadarAppState.updateActiveDestination(SelfModeCorridorFixtures.ny9aDestination)
            RadarAppState.updateRoutePoints(SelfModeCorridorFixtures.corridorRoutePlan.points)
            RadarAppState.updateRouteAlternatives(listOf(SelfModeCorridorFixtures.corridorRoutePlan), 0)
            RadarAppState.updateActiveRouteStepState(SelfModeCorridorFixtures.corridorRoutePlan, 0)
        }

        // Emit first frame immediately so HUD and Diagnostics reflect live state without waiting 1s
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

        // Clear all synthetic navigation, threat, GPS-loss, and radar overrides cleanly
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

        SelfModeDriveReplayEngine.updateReplayState(
            SelfModeReplayState(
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
                tickCount = SelfModeDriveReplayEngine._state.value.tickCount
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
                    // Explicit valid GNSS lock (< 15m) + movement recovery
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

    private fun resetLoopCycleEphemeralState(nowMs: Long) {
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
        RadarAppState.setR8Muted(false)
        SelfModeDriveReplayEngine.resetEphemeralLiveGaugeAndMotion()

        // Seed active route polyline immediately so step 0 interpolates directly along RadarAppState.routePoints
        RadarAppState.updateActiveDestination(SelfModeCorridorFixtures.ny9aDestination)
        RadarAppState.updateRoutePoints(SelfModeCorridorFixtures.corridorRoutePlan.points)
        RadarAppState.updateRouteAlternatives(listOf(SelfModeCorridorFixtures.corridorRoutePlan), 0)
        RadarAppState.updateActiveRouteStepState(SelfModeCorridorFixtures.corridorRoutePlan, 0)

        // Configure detector profile baseline (R8, R4, R9, or Standalone GPS)
        val selectedProfile = SelfModeDriveReplayEngine._state.value.detectorProfile
        applyDetectorProfileNow(selectedProfile)
        RadarAppState.updateEphemeralSimulationEncounters(
            SelfModeCorridorFixtures.buildLoopEphemeralHeatmapEncounters(nowMs)
        )
    }

    /**
     * Segment 1 — Active Navigation (`150s` / `0..149`):
     * Executes the scripted timeline windows along NY-9A North -> W 79th St Transverse -> Columbus Ave -> E 84th St.
     */
    private fun emitLoopNavSecond(sec: Int, cycleStartedAtMs: Long, nowMs: Long) {
        val pose = SelfModeDriveReplayEngine.interpolateLoopCorridorPose(sec)
        val isRapidCompoundTurns = sec in 45..69 // 0:45-1:10 (Rapid Compound Turns)
        val isBriefReroute = sec in 110..117 // 1:50-1:58 (Brief Reroute recovery)
        val isGpsDropout = sec in 125..129 // 2:05-2:10 (5s GPS SIGNAL LOST dropout)

        val accuracyMeters = if (isGpsDropout) 48.0f else 6.5f
        val location = SelfModeDriveReplayEngine.buildReplayLocation(pose, nowMs, accuracyMeters)
        if (!isGpsDropout) {
            SelfModeDriveReplayEngine.lastValidReplayLocation = location
        }
        val carPoint = LatLngPoint(pose.lat, pose.lng)
        val headingDeg = pose.bearingDeg.toDouble()

        val selectedProfile = SelfModeDriveReplayEngine._state.value.detectorProfile
        applyDetectorProfileNow(selectedProfile)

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

        // GPS Dropout window (2:05-2:10) vs recovery (2:10-2:20)
        if (isGpsDropout) {
            val elapsedLossMs = ((sec - 125) + 1) * 1000L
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
                    entryRoadName = "W 79th St Transverse",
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

        // Active Route & Step Preview strictly locked to corridorRoutePlan and pose.stepIndex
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
            instruction = pose.instruction,
            roadName = pose.maneuverRoad,
            distanceMeters = pose.stepDistanceMeters,
            remainingMeters = pose.remainingMeters,
            remainingSeconds = pose.remainingSeconds,
            maneuverDirection = pose.maneuverDirection,
            isRecalculating = false,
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
                isRerouting = false,
                activeStepPreview = preview,
                nowEpochMs = nowMs
            )
        )
        RadarAppState.updateNavSdkStatus(
            NavSdkStatus.NAVIGATING,
            "Open Headunit Loop -> ${SelfModeCorridorFixtures.ny9aDestination.name}"
        )

        // Reset Instant Mute on entry to a new scripted radar threat window so next threat is active
        if (sec == 70 || sec == 90) {
            RadarAppState.cancelInstantMute()
            RadarAppState.setR8Muted(false)
        }
        val effectiveMuted = RadarAppState.isInstantMuteActive(nowMs) ||
            RadarAppState.isManualMuteActive(nowMs) ||
            RadarAppState.r8Muted.value

        val threatWindow = SelfModeCorridorFixtures.applyLoopNavThreatWindow(
            sec = sec,
            carPoint = carPoint,
            headingDeg = headingDeg,
            effectiveMuted = effectiveMuted,
            cycleStartedAtMs = cycleStartedAtMs,
            nowMs = nowMs,
            detectorProfile = selectedProfile
        )

        // Append any ephemeral in-memory user-reported alerts created via REPORT button during the loop
        val driverReports = RadarAppState.driverReportedAlerts.value
        val combinedWaze = if (driverReports.isEmpty()) threatWindow.wazeAlerts else (threatWindow.wazeAlerts + driverReports)
        if (driverReports.isNotEmpty()) {
            RadarAppState.updateSabreAlerts(combinedWaze, combinedWaze, FilterMode.ROUTE_CORRIDOR)
        }

        SelfModeDriveReplayEngine.recomputeUnifiedThreats(
            carPoint = carPoint,
            headingDeg = headingDeg,
            activeRadar = threatWindow.activeRadar,
            aheadAlerts = combinedWaze,
            upcomingHotspot = threatWindow.hotspotAlert,
            nowMs = nowMs
        )

        val radarCountSoFar = if (selectedProfile == LoopDetectorProfile.STANDALONE_GPS) {
            0
        } else {
            when {
                sec >= 90 -> 4
                sec >= 70 -> 1
                else -> 0
            }
        }
        val hazardCountSoFar = when {
            sec >= 90 -> 3
            sec >= 45 -> 1
            else -> 0
        } + driverReports.size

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
            isRapidCompoundTurns -> ReplayFaultMode.RAPID_COMPOUND_TURNS
            isBriefReroute -> ReplayFaultMode.BRIEF_REROUTE
            isGpsDropout -> ReplayFaultMode.GPS_DROPOUT
            else -> ReplayFaultMode.NONE
        }
        val faultRemSec = when {
            isRapidCompoundTurns -> (70 - sec).coerceAtLeast(1)
            isBriefReroute -> (118 - sec).coerceAtLeast(1)
            isGpsDropout -> (130 - sec).coerceAtLeast(1)
            else -> 0
        }
        val navPhaseLabel = String.format(Locale.US, "NAV %02d:%02d / 02:30", sec / 60, sec % 60)
        val stepDistLabel = ThreatDistanceFormatter.formatDistanceMeters(preview.distanceMeters.toDouble())

        SelfModeDriveReplayEngine.updateReplayState(
            SelfModeDriveReplayEngine._state.value.copy(
                isSimulationLoopActive = true,
                loopPhaseLabel = navPhaseLabel,
                isFreeDrive = false,
                activeFault = activeFault,
                faultRemainingSec = faultRemSec,
                bogeyPreset = threatWindow.activePreset,
                corridorSegmentLabel = when {
                    isGpsDropout -> "W 79th Transverse • GPS LOST"
                    isBriefReroute -> "${pose.segmentLabel} • Rerouting"
                    isRapidCompoundTurns -> "W 79th -> Columbus • Compound Turns"
                    else -> pose.segmentLabel
                },
                simulatedSpeedMph = pose.speedMph,
                simulatedAltitudeFeet = pose.altitudeFeet,
                stepDistanceLabel = stepDistLabel,
                tickCount = SelfModeDriveReplayEngine._state.value.tickCount + 1L
            )
        )
    }

    /**
     * Segment 2 — Arrival Debrief Card (Gated Transition):
     * Triggers normal `ARRIVED` state cleanly, sends `navigationEnded()` to cluster, animates North-up
     * full-route overview camera with encounter-only pins, and displays the 20s Trip Summary debrief card.
     */
    private fun emitLoopArrivalSegment(cycleStartedAtMs: Long, nowMs: Long) {
        SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = false)
        RadarAppState.updateDeadReckoningState(DeadReckoningState())
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())

        val arrivalLoc = Location(SelfModeDriveReplayEngine.PROVIDER_SIMULATION_REPLAY).apply {
            latitude = SelfModeCorridorFixtures.ny9aDestination.lat
            longitude = SelfModeCorridorFixtures.ny9aDestination.lng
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
        // Clear ephemeral breadcrumb trail and live G-force motion right as Segment 1 ends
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
                tickCount = SelfModeDriveReplayEngine._state.value.tickCount + 1L
            )
        )
    }

    /**
     * Segment 3 — Moving Free-Drive (`45s` / `0..44`):
     * Resumes moving along a road-snapped Manhattan street polyline (`E 84th St -> Madison Ave -> E 86th St -> Park Ave`)
     * with no active route, showing the Free-Drive Location Card in top-left and cycling through
     * Clear (0:00-0:12), Waze Hazard/Police pass (0:12-0:24), Uniden R8 Directional Ka Alert (0:24-0:36),
     * and Clear wind-down (0:36-0:45).
     */
    private fun emitLoopFreeDriveSecond(sec: Int, cycleStartedAtMs: Long, nowMs: Long) {
        val clampedSec = sec.coerceIn(0, SelfModeDriveReplayEngine.LOOP_FREE_DRIVE_DURATION_SEC - 1)
        val speedMph = 24.0 + 4.0 * sin(clampedSec * 0.22)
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
            val remainingTicks = (SelfModeDriveReplayEngine.LOOP_FREE_DRIVE_DURATION_SEC - clampedSec).coerceAtLeast(1)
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
            RadarAppState.setR8Muted(false)
        }
        val effectiveMuted = RadarAppState.isInstantMuteActive(nowMs) ||
            RadarAppState.isManualMuteActive(nowMs) ||
            RadarAppState.r8Muted.value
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
            freeDriveDurationSec = SelfModeDriveReplayEngine.LOOP_FREE_DRIVE_DURATION_SEC,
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

        val freePhaseLabel = String.format(Locale.US, "FREE DRIVE %02d:%02d / 00:45", clampedSec / 60, clampedSec % 60)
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
                tickCount = SelfModeDriveReplayEngine._state.value.tickCount + 1L
            )
        )
    }
}
