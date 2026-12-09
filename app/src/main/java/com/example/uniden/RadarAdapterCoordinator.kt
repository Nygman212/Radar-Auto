package com.example.uniden

import android.bluetooth.BluetoothDevice
import android.content.Context
import com.example.audio.AlertAudioManager
import com.example.db.AutoMuteZoneEntity
import com.example.service.DrivingEnvironmentMode
import com.example.service.SpeedSourceArbitrator
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.AdapterType
import com.example.state.AlertEncounter
import com.example.state.DetectorAdapterState
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.GeoLockoutRule
import com.example.state.RadarAppState
import com.example.state.RadarAppState.R8CommandFeedback
import com.example.state.RadarCommand
import com.example.state.SettingsStore
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UnidenSensitivityMode
import com.example.trip.TripSessionTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Boundary D coordinator owning radar detector adapter selection/factory ([AdapterType]:
 * `AUTO`, `UNIDEN`, `V1_GEN2` with safe fallback handling until Phase 10 registers `V1Gen2Adapter`),
 * [UnidenR8BleManager] lifecycle wiring, adapter state/capability collection, detector command
 * dispatch, and hardware mute latch orchestration.
 */
class RadarAdapterCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settingsStore: SettingsStore,
    private val audioManager: AlertAudioManager,
    private val tripTracker: TripSessionTracker,
    private val speedSourceArbitrator: SpeedSourceArbitrator,
    private val isSimulationIsolationActive: () -> Boolean,
    private val cachedAutoMuteZonesProvider: () -> List<AutoMuteZoneEntity>,
    private val cachedLockoutRulesProvider: () -> List<GeoLockoutRule>,
    private val onCompletedEncounter: (AlertEncounter) -> Unit,
    private val onActiveRadarVisualChanged: () -> Unit,
    private val onEvaluateStandaloneLockoutCue: () -> Unit,
    private val onR8SpeedTelemetry: (Double?, Int?) -> Unit,
    private val onR8AltitudeTelemetry: (Double) -> Unit
) {
    companion object {
        private const val UNMUTE_HARDWARE_GRACE_MS = 3_000L

        @Volatile
        private var manualMuteLatched: Boolean = false

        @Volatile
        private var lastHardwareMuteFlag: Boolean = false

        @Volatile
        private var manualMuteTimestampMs: Long = 0L

        @Volatile
        private var unmuteGraceUntilMs: Long = 0L

        fun isManualMuteLatched(): Boolean = manualMuteLatched

        fun resetMuteLatchForTest() {
            manualMuteLatched = false
            lastHardwareMuteFlag = false
            manualMuteTimestampMs = 0L
            unmuteGraceUntilMs = 0L
        }

        fun clearManualMuteLatch() {
            manualMuteLatched = false
        }

        /**
         * Reconciles incoming hardware mute bit from detector telemetry frames with the user's
         * manual mute latch and recent explicit unmute grace window so stale in-flight R8w
         * telemetry (`isMuted=true` right after user tapped Unmute, or `isMuted=false` right
         * after user tapped Mute) cannot fight the driver's explicit mute toggle.
         */
        fun syncHardwareMuteState(hardwareMuted: Boolean, nowMs: Long = System.currentTimeMillis()) {
            val prevHw = lastHardwareMuteFlag
            lastHardwareMuteFlag = hardwareMuted

            if (hardwareMuted) {
                if (nowMs < unmuteGraceUntilMs) {
                    return
                }
                if (!RadarAppState.r8Muted.value) {
                    RadarAppState.updateR8MutedValue(true)
                    RadarAppState.dispatch(RadarCommand.SilenceAudio)
                }
                RadarAppState.syncConnectedMuteFlag(true)
                return
            }

            // Hardware reports unmuted: only clear r8Muted if hardware actually transitioned true -> false
            // after our manual mute settled (>3s), OR if the user has not manually latched mute.
            val hardwareExplicitlyUnmuted = prevHw && (nowMs - manualMuteTimestampMs) > 3_000L
            if (!manualMuteLatched || hardwareExplicitlyUnmuted) {
                manualMuteLatched = false
                RadarAppState.updateR8MutedValue(false)
                RadarAppState.syncConnectedMuteFlag(false)
            }
        }

        fun sendR8Mute(nowMs: Long = System.currentTimeMillis()): R8CommandFeedback {
            val nextMuted = !RadarAppState.r8Muted.value
            if (!nextMuted) {
                return unmuteAllAndSyncHardware(nowMs)
            }
            unmuteGraceUntilMs = 0L
            RadarAppState.updateR8MutedValue(true)
            manualMuteLatched = true
            manualMuteTimestampMs = nowMs
            RadarAppState.setManualMuteDeadline(nowMs + RadarAppState.MAX_MUTE_DURATION_MS)
            RadarAppState.dispatch(RadarCommand.SilenceAudio)
            RadarAppState.syncConnectedMuteFlag(true)

            RadarAppState.dispatch(RadarCommand.MuteR8(targetMuted = true))
            val conn = RadarAppState.unidenConnectionState.value
            val isConnected = conn is UnidenConnectionState.Connected
            val shortLabel = if (isConnected) {
                RadarAppState.activeDetectorCapabilities.value.shortName.ifBlank { "Radar" }
            } else {
                "Radar"
            }
            val deliveredOptimistic = RadarAppState.serviceRunning.value && isConnected
            val feedback = if (deliveredOptimistic) {
                R8CommandFeedback(
                    command = "MUTE",
                    deliveredToHardware = true,
                    message = "$shortLabel & App Audio Muted"
                )
            } else {
                if (!isConnected) {
                    RadarAppState.dispatch(RadarCommand.AutoConnectR8)
                }
                val msg = if (isConnected) {
                    "App muted • $shortLabel BLE write failed (check Devices)"
                } else {
                    "Audio muted locally • Linking Radar BLE..."
                }
                RadarAppState.appendLog("R8 CMD", msg, isWarning = true)
                R8CommandFeedback(
                    command = "MUTE",
                    deliveredToHardware = false,
                    message = msg
                )
            }
            RadarAppState.publishR8CommandFeedback(feedback)
            return feedback
        }

        /**
         * Atomically clears ALL internal mute flags (`isInstantMuteActive`, `manualMute`,
         * `autoMuteHold`, per-alert tap mutes, manual suppression reason, `r8Muted`,
         * `unifiedHudMuted`), opens a short hardware telemetry unmute grace window so stale
         * in-flight R8w telemetry cannot re-lock mute, and dispatches BLE [DetectorCommand.Unmute].
         */
        fun unmuteAllAndSyncHardware(nowMs: Long = System.currentTimeMillis()): R8CommandFeedback {
            manualMuteLatched = false
            lastHardwareMuteFlag = false
            manualMuteTimestampMs = nowMs
            unmuteGraceUntilMs = nowMs + UNMUTE_HARDWARE_GRACE_MS
            RadarAppState.setManualMuteDeadline(null)
            RadarAppState.cancelInstantMute()
            RadarAppState.clearAutoMuteHold()
            RadarAppState.clearMutedAlertDeadlines()
            RadarAppState.clearManualAlertSuppressionReason()
            RadarAppState.setR8Muted(muted = false, dispatchHardwareCommand = false)

            val conn = RadarAppState.unidenConnectionState.value
            val isConnected = conn is UnidenConnectionState.Connected
            val caps = RadarAppState.activeDetectorCapabilities.value
            val shortLabel = if (isConnected) caps.shortName.ifBlank { "Radar" } else "Radar"
            if (isConnected && caps.supportsRemoteMute) {
                RadarAppState.dispatch(RadarCommand.SendDetectorCommand(DetectorCommand.Unmute))
            }

            val deliveredOptimistic = RadarAppState.serviceRunning.value && isConnected
            val feedback = if (deliveredOptimistic) {
                R8CommandFeedback(
                    command = "UNMUTE",
                    deliveredToHardware = true,
                    message = "$shortLabel & App Audio Unmuted"
                )
            } else {
                val msg = if (isConnected) {
                    "App unmuted • $shortLabel BLE service inactive"
                } else {
                    "Audio unmuted locally"
                }
                RadarAppState.appendLog("R8 CMD", msg)
                R8CommandFeedback(
                    command = "UNMUTE",
                    deliveredToHardware = false,
                    message = msg
                )
            }
            RadarAppState.publishR8CommandFeedback(feedback)
            return feedback
        }

        fun toggleUnifiedHudMute(nowMs: Long = System.currentTimeMillis()): R8CommandFeedback {
            val anyMuteActive = manualMuteLatched || RadarAppState.isUnifiedHudMuted(nowMs)
            if (anyMuteActive) {
                return unmuteAllAndSyncHardware(nowMs)
            }

            val feedback = sendR8Mute(nowMs = nowMs)
            if (RadarAppState.r8Muted.value) {
                // Keep unified HUD mute latched until user taps MUTE again (no 30s auto-expiry).
                RadarAppState.setManualMuteDeadline(null)
                manualMuteLatched = true
            }
            return feedback
        }

        fun sendR8UserMark(): R8CommandFeedback {
            val caps = RadarAppState.activeDetectorCapabilities.value
            val conn = RadarAppState.unidenConnectionState.value
            val isConnected = conn is UnidenConnectionState.Connected
            if (!caps.supportsUserMark) {
                val modelLabel = if (isConnected) caps.modelName.ifBlank { "active detector" } else "active detector"
                val unsupportedFeedback = R8CommandFeedback(
                    command = "MARK",
                    deliveredToHardware = false,
                    message = "User Mark not supported by $modelLabel"
                )
                RadarAppState.publishR8CommandFeedback(unsupportedFeedback)
                return unsupportedFeedback
            }
            val modelLabel = if (isConnected) caps.modelName.ifBlank { "radar detector" } else "radar detector"
            val shortLabel = if (isConnected) caps.shortName.ifBlank { "Radar" } else "Radar"
            RadarAppState.dispatch(RadarCommand.UserMarkR8)
            val deliveredOptimistic = RadarAppState.serviceRunning.value && isConnected
            val feedback = if (deliveredOptimistic) {
                R8CommandFeedback(
                    command = "MARK",
                    deliveredToHardware = true,
                    message = "User Mark dropped on $modelLabel"
                )
            } else {
                if (!isConnected) {
                    RadarAppState.dispatch(RadarCommand.AutoConnectR8)
                }
                val msg = if (isConnected) {
                    "$shortLabel User Mark GATT write rejected"
                } else {
                    "Radar BLE not linked — open Devices to pair/connect"
                }
                RadarAppState.appendLog("R8 CMD", msg, isWarning = true)
                R8CommandFeedback(
                    command = "MARK",
                    deliveredToHardware = false,
                    message = msg
                )
            }
            RadarAppState.publishR8CommandFeedback(feedback)
            return feedback
        }

        fun requestSetR8SensitivityMode(mode: UnidenSensitivityMode): Boolean {
            val serviceActive = RadarAppState.serviceRunning.value
            val conn = RadarAppState.unidenConnectionState.value
            val isConnected = conn is UnidenConnectionState.Connected
            val shortLabel = if (isConnected) {
                RadarAppState.activeDetectorCapabilities.value.shortName.ifBlank { "Radar" }
            } else {
                "Radar"
            }
            val settings = RadarAppState.settings.value
            RadarAppState.updateUnidenAutomation(
                RadarAppState.unidenAutomation.value.copy(
                    activeMode = mode,
                    autoModeEnabled = settings.autoR8ModeEnabled,
                    lastModeSwitchMs = System.currentTimeMillis()
                )
            )
            RadarAppState.dispatch(RadarCommand.SetR8SensitivityMode(mode))
            if (!serviceActive) {
                val msg = "$shortLabel mode set to ${mode.displayName} locally (link Radar in Devices)"
                RadarAppState.publishR8CommandFeedback(
                    R8CommandFeedback(
                        command = "MODE",
                        deliveredToHardware = false,
                        message = msg
                    )
                )
                RadarAppState.appendLog("R8 MODE", msg, isWarning = true)
                return false
            }
            return isConnected
        }
    }

    val bleManager: UnidenR8BleManager = UnidenR8BleManager(
        context = context,
        scope = scope,
        onAlertReceived = { alert ->
            handleRawUnidenAlert(alert)
        },
        onMuteStateUpdated = { muted ->
            syncHardwareMuteState(muted)
        },
        onR8SpeedTelemetry = { r8Speed, r8Limit ->
            onR8SpeedTelemetry(r8Speed, r8Limit)
        },
        onR8AltitudeTelemetry = { r8AltitudeMeters ->
            onR8AltitudeTelemetry(r8AltitudeMeters)
        }
    )

    val telemetryCoordinator: UnidenTelemetryCoordinator = UnidenTelemetryCoordinator(
        context = context,
        scope = scope,
        bleManager = bleManager,
        audioManager = audioManager,
        tripTracker = tripTracker,
        onActiveRadarVisualChanged = onActiveRadarVisualChanged
    )

    @Volatile
    private var selectedAdapterType: AdapterType = DetectorAdapterPrefs.getAdapterType(context)

    @Volatile
    private var activeAdapter: RadarDetectorAdapter = bleManager.unidenAdapter

    private var connectionStateJob: Job? = null
    private var capabilityCollectorJob: Job? = null

    private val bogeyFrameCallback: (List<Bogey>) -> Unit = { bogeys ->
        RadarAppState.updateActiveNormalizedBogeys(bogeys)
    }

    private val adapterStateCallback: (DetectorAdapterState) -> Unit = { adapterState ->
        RadarAppState.updateDetectorAdapterState(adapterState)
        if (adapterState == DetectorAdapterState.DISCONNECTED ||
            adapterState == DetectorAdapterState.STALE
        ) {
            handleRawUnidenAlert(null)
            onEvaluateStandaloneLockoutCue()
        }
    }

    init {
        bindActiveAdapter(resolveAdapterForType(selectedAdapterType), teardownPrevious = false)
    }

    fun getSelectedAdapterType(): AdapterType = selectedAdapterType

    fun getActiveAdapter(): RadarDetectorAdapter = activeAdapter

    /**
     * Resolves [AdapterType] (`AUTO`, `UNIDEN`, `V1_GEN2`) to a concrete [RadarDetectorAdapter].
     * Until Phase 10 registers `V1Gen2Adapter`, `V1_GEN2` safely falls back to [UnidenAdapter].
     */
    fun selectAdapterType(type: AdapterType): RadarDetectorAdapter {
        val previousAdapter = activeAdapter
        selectedAdapterType = type
        DetectorAdapterPrefs.setAdapterType(context, type)
        val targetAdapter = resolveAdapterForType(type)
        if (previousAdapter !== targetAdapter) {
            previousAdapter.clearListeners()
            previousAdapter.disconnect()
            bindActiveAdapter(targetAdapter, teardownPrevious = false)
        } else {
            bindActiveAdapter(targetAdapter, teardownPrevious = true)
        }
        return activeAdapter
    }

    private fun resolveAdapterForType(type: AdapterType): RadarDetectorAdapter {
        return when (type) {
            AdapterType.AUTO,
            AdapterType.UNIDEN -> bleManager.unidenAdapter
            AdapterType.V1_GEN2 -> {
                RadarAppState.appendLog(
                    "ADAPTER",
                    "V1 Gen2 adapter requested — using safe Uniden fallback until Phase 10 V1Gen2Adapter registration"
                )
                bleManager.unidenAdapter
            }
        }
    }

    private fun bindActiveAdapter(adapter: RadarDetectorAdapter, teardownPrevious: Boolean) {
        if (teardownPrevious) {
            activeAdapter.clearListeners()
        }
        activeAdapter = adapter
        if (adapter === bleManager.unidenAdapter) {
            bleManager.bindAdapterStateListener { state ->
                if (state == DetectorAdapterState.DISCONNECTED ||
                    state == DetectorAdapterState.STALE
                ) {
                    handleRawUnidenAlert(null)
                    onEvaluateStandaloneLockoutCue()
                }
            }
        } else {
            adapter.clearListeners()
            adapter.onBogeyFrame(bogeyFrameCallback)
            adapter.onStateChange(adapterStateCallback)
        }
        RadarAppState.updateActiveDetectorCapabilities(adapter.capabilities)
        RadarAppState.updateDetectorAdapterState(adapter.state)
    }

    private fun handleRawUnidenAlert(alert: UnidenAlert?) {
        telemetryCoordinator.handleAlert(
            alert = alert,
            cachedAutoMuteZones = cachedAutoMuteZonesProvider(),
            cachedLockoutRules = cachedLockoutRulesProvider(),
            onCompletedEncounter = onCompletedEncounter
        )
    }

    fun startStateCollectors() {
        connectionStateJob?.cancel()
        connectionStateJob = scope.launch {
            RadarAppState.unidenConnectionState.collect { state ->
                if (isSimulationIsolationActive()) return@collect
                if (state is UnidenConnectionState.Disconnected) {
                    speedSourceArbitrator.clearR8Telemetry()
                    val resolved = speedSourceArbitrator.resolve(
                        r8Connected = false,
                        supportsDetectorGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps
                    )
                    RadarAppState.updateResolvedSpeedAndLimit(
                        speedMph = resolved.speedMph,
                        speedLimitMph = resolved.speedLimitMph,
                        snapshot = resolved.snapshot
                    )
                }
                onEvaluateStandaloneLockoutCue()
            }
        }
        capabilityCollectorJob?.cancel()
        capabilityCollectorJob = scope.launch {
            RadarAppState.activeDetectorCapabilities.collect { capabilities ->
                if (isSimulationIsolationActive()) return@collect
                if (!capabilities.supportsDetectorGps) {
                    speedSourceArbitrator.clearR8Telemetry()
                }
                val r8Connected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
                val resolved = speedSourceArbitrator.resolve(
                    r8Connected = r8Connected,
                    supportsDetectorGps = capabilities.supportsDetectorGps
                )
                RadarAppState.updateResolvedSpeedAndLimit(
                    speedMph = resolved.speedMph,
                    speedLimitMph = resolved.speedLimitMph,
                    snapshot = resolved.snapshot
                )
            }
        }
    }

    fun hasBluetoothPermissions(): Boolean = bleManager.hasBluetoothPermissions()

    fun refreshPairedDevices() = bleManager.refreshPairedDevices()

    fun startSessionDiscoveryScan(
        preferredAddress: String = RadarAppState.settings.value.preferredR8Address,
        resetSessionConnectedFlag: Boolean = false
    ) {
        bleManager.startSessionDiscoveryScan(
            preferredAddress = preferredAddress,
            resetSessionConnectedFlag = resetSessionConnectedFlag
        )
    }

    fun sendMuteCommand(): Boolean = bleManager.sendMuteCommand()

    /**
     * Handles all detector-specific [RadarCommand]s (`MuteR8`, `UserMarkR8`, `AutoConnectR8`,
     * `StartSessionDetectorScan`, `StartBleScan`, `StopBleScan`, `ConnectR8Device`,
     * `ConnectR8Address`, `DisconnectR8`, `SetR8SensitivityMode`, `SetUnidenDetectorModel`,
     * `SendDetectorCommand`).
     *
     * Returns `true` if [command] was a detector command handled here, or `false` otherwise.
     */
    fun handleDetectorCommand(command: RadarCommand): Boolean {
        return when (command) {
            is RadarCommand.MuteR8 -> {
                val connected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
                val modelName = RadarAppState.activeDetectorCapabilities.value.modelName
                val targetMuted = command.targetMuted ?: RadarAppState.r8Muted.value
                val sent = if (targetMuted) {
                    bleManager.sendMuteCommand()
                } else {
                    bleManager.sendUnmuteCommand()
                }
                if (connected) {
                    val verb = if (targetMuted) "MUTE" else "UNMUTE"
                    RadarAppState.publishR8CommandFeedback(
                        R8CommandFeedback(
                            command = verb,
                            deliveredToHardware = sent,
                            message = if (sent) {
                                "$verb sent to $modelName"
                            } else {
                                "$modelName BLE write busy — try again"
                            }
                        )
                    )
                }
                true
            }
            RadarCommand.UserMarkR8 -> {
                val connected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
                val modelName = RadarAppState.activeDetectorCapabilities.value.modelName
                val sent = bleManager.sendUserMarkCommand()
                if (connected) {
                    RadarAppState.publishR8CommandFeedback(
                        R8CommandFeedback(
                            command = "USER MARK",
                            deliveredToHardware = sent,
                            message = if (sent) {
                                "USER MARK sent to $modelName"
                            } else {
                                "$modelName BLE write busy — try again"
                            }
                        )
                    )
                }
                true
            }
            RadarCommand.AutoConnectR8 -> {
                bleManager.autoConnectPreferredOrR8(
                    RadarAppState.settings.value.preferredR8Address,
                    scanIfUnpaired = true
                )
                true
            }
            RadarCommand.StartSessionDetectorScan -> {
                bleManager.startSessionDiscoveryScan(
                    preferredAddress = RadarAppState.settings.value.preferredR8Address,
                    resetSessionConnectedFlag = false
                )
                true
            }
            RadarCommand.StartBleScan -> {
                bleManager.startBleScan()
                true
            }
            RadarCommand.StopBleScan -> {
                bleManager.stopBleScan()
                true
            }
            is RadarCommand.ConnectR8Device -> {
                scope.launch { settingsStore.savePreferredR8Address(command.device.address) }
                bleManager.connectPairedR8(command.device)
                true
            }
            is RadarCommand.ConnectR8Address -> {
                scope.launch { settingsStore.savePreferredR8Address(command.address) }
                bleManager.connectByAddress(command.address)
                true
            }
            RadarCommand.DisconnectR8 -> {
                disconnectDetector(teardownListeners = false)
                true
            }
            is RadarCommand.SetR8SensitivityMode -> {
                telemetryCoordinator.setManualSensitivityMode(command.mode)
                true
            }
            is RadarCommand.SetUnidenDetectorModel -> {
                if (command.autoDetect) {
                    val connected = RadarAppState.unidenConnectionState.value as? UnidenConnectionState.Connected
                    bleManager.unidenAdapter.onAdvertisedDeviceName(
                        advertisedName = connected?.deviceName,
                        macAddress = connected?.deviceAddress
                    )
                } else {
                    bleManager.unidenAdapter.setUserSelectedModel(command.model)
                }
                true
            }
            is RadarCommand.SendDetectorCommand -> {
                telemetryCoordinator.sendDetectorCommand(command.command)
                true
            }
            else -> false
        }
    }

    /**
     * Cleanly disconnects the active BLE detector and resets adapter listeners & heartbeat watchdogs.
     */
    fun disconnectDetector(teardownListeners: Boolean = false) {
        activeAdapter.clearListeners()
        bleManager.disconnect(clearAdapterListenersOnTeardown = teardownListeners)
        if (!teardownListeners) {
            bindActiveAdapter(activeAdapter, teardownPrevious = false)
        }
    }

    fun teardown() {
        connectionStateJob?.cancel()
        connectionStateJob = null
        capabilityCollectorJob?.cancel()
        capabilityCollectorJob = null
        telemetryCoordinator.cancelJobs()
        bleManager.stopBleScan()
        disconnectDetector(teardownListeners = true)
    }
}
