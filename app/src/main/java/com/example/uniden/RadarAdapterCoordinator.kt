package com.example.uniden

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.location.Location
import com.example.audio.AlertAudioManager
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.service.DrivingEnvironmentMode
import com.example.service.SpeedSourceArbitrator
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.AdapterType
import com.example.state.AlertEncounter
import com.example.state.DetectorAdapterState
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.DetectorSessionMode
import com.example.state.GeoLockoutRule
import com.example.state.LaserJammerState
import com.example.state.RadarAppState
import com.example.state.RadarAppState.R8CommandFeedback
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.SettingsStore
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UnidenSensitivityMode
import com.example.state.isValidFrequencyGhzForBand
import com.example.trip.TripSessionTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * Boundary D coordinator owning radar detector adapter selection/factory ([AdapterType]:
 * `AUTO`, `UNIDEN`, `V1_GEN2`), [UnidenR8BleManager] & [V1Gen2Adapter] lifecycle wiring,
 * adapter state/capability collection, detector command dispatch, and hardware mute latch
 * orchestration.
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
    private val onR8AltitudeTelemetry: (Double) -> Unit,
    private val onEvaluateLiveMrcdCameraConfirmation: ((UnidenAlert, Location, Double) -> GeoLockoutRule?)? = null
) {
    companion object {
        private const val UNMUTE_HARDWARE_GRACE_MS = 3_000L
        private const val MUTE_HARDWARE_SETTLE_MS = 1_500L
        /** Post-mute/unmute TX silence holdover window to survive R4/R8 ~2s notification gap & 0&0&0&0. */
        const val POST_MUTE_TX_SILENCE_HOLDOVER_MS = 4_000L
        /** Global automated outbound BTreqMUTE:1 / BTreqMUTE:0 cooldown across all automated callers. */
        const val AUTO_BLE_MUTE_COOLDOWN_MS = 1_500L
        /** Automated outbound BTreqMUTE TX backoff applied when R8w returns RDrespNAK on 5987B4EF. */
        const val AUTO_BLE_MUTE_NAK_BACKOFF_MS = 2_000L

        @Volatile
        private var manualMuteLatched: Boolean = false

        @Volatile
        private var lastHardwareMuteFlag: Boolean = false

        @Volatile
        private var suppressPostGraceHardwareRelatch: Boolean = false

        @Volatile
        private var manualMuteTimestampMs: Long = 0L

        @Volatile
        private var unmuteGraceUntilMs: Long = 0L

        @Volatile
        private var postMuteTxHoldoverUntilMs: Long = 0L

        @Volatile
        private var postMuteTxHoldoverExpectedMuted: Boolean? = null

        @Volatile
        private var lastAutomatedBleMuteTxAtMs: Long = 0L

        @Volatile
        private var automatedBleMuteNakBackoffUntilMs: Long = 0L

        fun isManualMuteLatched(): Boolean = manualMuteLatched

        /**
         * Returns true when `field[7]` hardware mute code indicates the detector already reports
         * muted (`2..6`: manual/detector mute, saved lockout, learned auto-mute, blocked, Quiet-Ride).
         */
        fun isHardwareReportedMutedCode(code: Int?): Boolean = code != null && code in 2..6

        /**
         * Returns true when automated outbound `BTreqMUTE:1` / `BTreqMUTE:0` TX is blocked by
         * either the global 1,500 ms automated cooldown or the 2,000 ms `RDrespNAK` backoff.
         * Manual user-tap mute/unmute bypasses this gate so driver input stays immediate.
         */
        fun isAutomatedBleMuteTxBlocked(nowMs: Long = System.currentTimeMillis()): Boolean {
            if (nowMs < automatedBleMuteNakBackoffUntilMs) return true
            val lastTx = lastAutomatedBleMuteTxAtMs
            if (lastTx > 0L) {
                val elapsedMs = nowMs - lastTx
                if (elapsedMs in 0L until AUTO_BLE_MUTE_COOLDOWN_MS) return true
            }
            return false
        }

        fun recordAutomatedBleMuteTx(nowMs: Long = System.currentTimeMillis()) {
            lastAutomatedBleMuteTxAtMs = nowMs
        }

        fun recordAutomatedBleMuteNakBackoff(nowMs: Long = System.currentTimeMillis()) {
            val targetUntil = nowMs + AUTO_BLE_MUTE_NAK_BACKOFF_MS
            if (targetUntil > automatedBleMuteNakBackoffUntilMs) {
                automatedBleMuteNakBackoffUntilMs = targetUntil
            }
        }

        private fun isQuietRideMutedBogey(bogey: Bogey): Boolean =
            bogey.band != RadarBand.LASER && bogey.hardwareMuteCode == 6

        /**
         * Returns true when active bogeys exist and either all active bogeys are Quiet-Ride muted
         * (`hardwareMuteCode == 6`, never counting `RadarBand.LASER`) or the highest-priority bogey
         * is Quiet-Ride muted without a conflicting unmuted higher/equal-priority threat (e.g.
         * unmuted `Ka`, `Laser`, or `POP`). Used to skip outbound `BTreqMUTE:1` writes that trigger
         * `BTdnGDEND:1=0`.
         */
        fun isPriorityAlertQuietRideMuted(
            bogeys: List<Bogey> = RadarAppState.activeNormalizedBogeys.value
        ): Boolean {
            val valid = bogeys.filterNot { it.isJunked }
            if (valid.isEmpty()) return false
            if (valid.all { isQuietRideMutedBogey(it) }) return true
            val highestPriority = selectHighestPriorityBogey(valid) ?: return false
            if (!isQuietRideMutedBogey(highestPriority)) return false
            val highestRank = bandMutePriorityRank(highestPriority.band)
            val hasConflictingUnmutedThreat = valid.any { bogey ->
                !bogey.isMuted &&
                    !isQuietRideMutedBogey(bogey) &&
                    bandMutePriorityRank(bogey.band) >= highestRank
            }
            return !hasConflictingUnmutedThreat
        }

        /**
         * Returns true when the connected detector is already reporting hardware-muted
         * (via `5987B4EF` `RDrptMUTE:1=...`, `6EB675AB` `field[7]` in `2..6`, or active alert `isMuted`),
         * used to prevent duplicate outbound `BTreqMUTE:1` BLE writes while never blocking mute
         * when a conflicting unmuted higher/equal-priority threat (e.g. Ka/Laser/POP) is active.
         */
        fun isHardwareDetectorMuted(): Boolean {
            val bogeys = RadarAppState.activeNormalizedBogeys.value
            if (hasConflictingUnmutedPriorityBogey(bogeys)) {
                return false
            }
            if (lastHardwareMuteFlag) return true
            val validBogeys = bogeys.filterNot { it.isJunked }
            if (validBogeys.isNotEmpty()) {
                val highestPriority = selectHighestPriorityBogey(validBogeys)
                if (highestPriority != null && isHardwareReportedMutedCode(highestPriority.hardwareMuteCode)) {
                    return true
                }
                if (validBogeys.all { isHardwareReportedMutedCode(it.hardwareMuteCode) }) {
                    return true
                }
            }
            val activeAlert = RadarAppState.activeRadarAlert.value
            if (activeAlert != null &&
                !activeAlert.isGhostTail &&
                (activeAlert.isMuted || isHardwareReportedMutedCode(activeAlert.hardwareMuteCode))
            ) {
                return true
            }
            return false
        }

        /**
         * Resets transient per-alert hardware mute state when the detector clears all bogeys
         * (`0&0&0&0`), while preserving any explicit persistent manual HUD mute latch.
         */
        fun clearTransientHardwareMuteState() {
            lastHardwareMuteFlag = false
            suppressPostGraceHardwareRelatch = false
        }

        fun resetMuteLatchForTest() {
            manualMuteLatched = false
            lastHardwareMuteFlag = false
            suppressPostGraceHardwareRelatch = false
            manualMuteTimestampMs = 0L
            unmuteGraceUntilMs = 0L
            postMuteTxHoldoverUntilMs = 0L
            postMuteTxHoldoverExpectedMuted = null
            lastAutomatedBleMuteTxAtMs = 0L
            automatedBleMuteNakBackoffUntilMs = 0L
        }

        fun clearManualMuteLatch() {
            manualMuteLatched = false
        }

        private fun hasActiveUnidenAlertForHoldover(): Boolean {
            if (RadarAppState.activeDetectorCapabilities.value.adapterType != AdapterType.UNIDEN) {
                return false
            }
            val activeAlert = RadarAppState.activeRadarAlert.value
            if (activeAlert != null && !activeAlert.isGhostTail) return true
            return RadarAppState.activeNormalizedBogeys.value.any { !it.isJunked }
        }

        /**
         * Opens the clock-injectable post-mute/unmute TX silence holdover window (`4,000 ms`)
         * whenever an outbound Uniden `BTreqMUTE:1` or `BTreqMUTE:0` write is dispatched while an
         * alert is active, keeping the active alert and mute state intact across the detector's
         * ~2s silence gap and transient `0&0&0&0` frame.
         */
        fun openPostMuteTxSilenceHoldover(
            expectedMuted: Boolean,
            nowMs: Long = System.currentTimeMillis()
        ) {
            postMuteTxHoldoverUntilMs = nowMs + POST_MUTE_TX_SILENCE_HOLDOVER_MS
            postMuteTxHoldoverExpectedMuted = expectedMuted
        }

        fun openPostMuteTxSilenceHoldoverIfAlertActive(
            expectedMuted: Boolean,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            if (!hasActiveUnidenAlertForHoldover()) return false
            openPostMuteTxSilenceHoldover(expectedMuted = expectedMuted, nowMs = nowMs)
            return true
        }

        fun isPostMuteTxSilenceHoldoverActive(nowMs: Long = System.currentTimeMillis()): Boolean {
            val until = postMuteTxHoldoverUntilMs
            return until > 0L && nowMs < until
        }

        fun getPostMuteTxHoldoverExpectedMuted(nowMs: Long = System.currentTimeMillis()): Boolean? =
            if (isPostMuteTxSilenceHoldoverActive(nowMs)) postMuteTxHoldoverExpectedMuted else null

        fun clearPostMuteTxSilenceHoldover() {
            postMuteTxHoldoverUntilMs = 0L
            postMuteTxHoldoverExpectedMuted = null
        }

        /**
         * Opens the short hardware telemetry unmute grace window and clears stale manual/hardware
         * mute latches when an automatic or timed unmute fires while an alert is still active.
         */
        fun openUnmuteHardwareGraceWindow(nowMs: Long = System.currentTimeMillis()) {
            manualMuteLatched = false
            lastHardwareMuteFlag = false
            suppressPostGraceHardwareRelatch = true
            manualMuteTimestampMs = nowMs
            unmuteGraceUntilMs = nowMs + UNMUTE_HARDWARE_GRACE_MS
        }

        /**
         * Closes an active post-unmute hardware grace window early (`F-06`) as soon as a live
         * hardware packet confirms unmuted (`field[7] == 1` or `RDrptMUTE:0=1`), so an immediate
         * subsequent physical front-panel mute (`field[7] == 2`) is honored without delay.
         */
        fun closeUnmuteHardwareGraceWindow() {
            unmuteGraceUntilMs = 0L
            suppressPostGraceHardwareRelatch = false
        }

        fun isUnmuteGraceWindowActive(nowMs: Long = System.currentTimeMillis()): Boolean =
            nowMs < unmuteGraceUntilMs

        internal fun bandMutePriorityRank(band: RadarBand): Int = when (band) {
            RadarBand.LASER -> 6
            RadarBand.POP -> 5
            RadarBand.KA -> 4
            RadarBand.MRCD, RadarBand.GATSO -> 3
            RadarBand.K -> 2
            RadarBand.X -> 1
            RadarBand.UNKNOWN -> 0
        }

        internal fun selectHighestPriorityBogey(bogeys: List<Bogey>): Bogey? {
            val valid = bogeys.filterNot { it.isJunked }
            if (valid.isEmpty()) return null
            if (valid.size == 1) return valid.first()
            return valid.withIndex().maxWithOrNull(
                compareBy<IndexedValue<Bogey>> { !it.value.isMuted }
                    .thenBy { bandMutePriorityRank(it.value.band) }
                    .thenBy { it.value.signalStrength }
                    .thenBy { -it.index }
            )?.value
        }

        internal fun resolveUnidenPairedBleUuid(
            serviceOrCharUuid: String? = null,
            discoveredUuids: List<UUID> = emptyList()
        ): String {
            val explicit = serviceOrCharUuid?.trim()
                ?.takeIf {
                    it.isNotEmpty() &&
                        !it.equals(V1Gen2Adapter.ESP_SERVICE_UUID.toString(), ignoreCase = true)
                }
            if (explicit != null) return explicit
            val discoveredUniden = discoveredUuids
                .firstOrNull { UnidenPacketParser.isKnownUnidenServiceUuid(it) }
                ?.toString()
            return discoveredUniden ?: UnidenPacketParser.R8W_SERVICE_UUID.toString()
        }

        /**
         * Normalizes any `RadarBand.LASER` bogey carrying `hardwareMuteCode == 6` (Quiet Ride) to
         * unmuted before ranking, and promotes the highest-priority unmuted threat (e.g. unmuted
         * 8-bar `K`, `Ka`, `Laser`, or `POP`) over any muted priority bogey BEFORE alert promotion
         * or hardware mute synchronization runs.
         */
        internal fun reconcileMixedMutePriorityOrder(bogeys: List<Bogey>): List<Bogey> {
            var normalizedLaserQuietRide = false
            val normalized = bogeys.map { bogey ->
                if (bogey.band == RadarBand.LASER && bogey.hardwareMuteCode == 6) {
                    normalizedLaserQuietRide = true
                    bogey.copy(isMuted = false, hardwareMuteCode = null)
                } else {
                    bogey
                }
            }
            val valid = normalized.filterNot { it.isJunked }
            if (valid.size < 2) return normalized
            val flagged = valid.firstOrNull { it.isPriority } ?: valid.first()
            if (!flagged.isMuted && !normalizedLaserQuietRide) return normalized
            val bestUnmuted = selectHighestPriorityBogey(valid)
                ?.takeIf { !it.isMuted }
                ?: return normalized
            return normalized.map { bogey ->
                val shouldBePriority = bogey === bestUnmuted
                if (bogey.isPriority == shouldBePriority) bogey else bogey.copy(isPriority = shouldBePriority)
            }
        }

        internal fun hasConflictingUnmutedPriorityBogey(bogeys: List<Bogey>): Boolean {
            val valid = bogeys.filterNot { it.isJunked }
            if (valid.size < 2) return false
            val hasMuted = valid.any { it.isMuted }
            val hasUnmuted = valid.any { !it.isMuted }
            if (!hasMuted || !hasUnmuted) return false
            val highestPriority = selectHighestPriorityBogey(valid) ?: return false
            if (!highestPriority.isMuted) return true
            val livePriorityAlert = RadarAppState.activeRadarAlert.value?.takeIf { !it.isGhostTail }
            return livePriorityAlert != null &&
                !livePriorityAlert.isMuted &&
                bandMutePriorityRank(livePriorityAlert.band) > bandMutePriorityRank(highestPriority.band)
        }

        internal fun isExplicitUserMuteActive(nowMs: Long = System.currentTimeMillis()): Boolean {
            if (manualMuteLatched) return true
            if (RadarAppState.isInstantMuteActive(nowMs)) return true
            val deadline = RadarAppState.manualMuteUntilMs.value
            if (deadline != null && RadarAppState.r8Muted.value && nowMs < deadline) return true
            return false
        }

        /**
         * Reconciles incoming hardware mute bit from detector telemetry frames (`6EB675AB` `field[7]`
         * and `5987B4EF` `RDrptMUTE`) with the user's manual mute latch and recent explicit unmute
         * grace window without ever echoing an outbound `BTreqMUTE` command back to the detector.
         */
        fun syncHardwareMuteState(hardwareMuted: Boolean, nowMs: Long = System.currentTimeMillis()) {
            val prevHw = lastHardwareMuteFlag
            lastHardwareMuteFlag = hardwareMuted

            if (hardwareMuted) {
                if (nowMs < unmuteGraceUntilMs || suppressPostGraceHardwareRelatch) {
                    lastHardwareMuteFlag = false
                    return
                }
                if (!isExplicitUserMuteActive(nowMs) &&
                    hasConflictingUnmutedPriorityBogey(RadarAppState.activeNormalizedBogeys.value)
                ) {
                    lastHardwareMuteFlag = false
                    return
                }
                if (!RadarAppState.r8Muted.value) {
                    RadarAppState.updateR8MutedValue(true)
                    RadarAppState.dispatch(RadarCommand.SilenceAudio)
                }
                RadarAppState.syncConnectedMuteFlag(true)
                RadarAppState.syncActiveAlertMuteFlag(true)
                return
            }

            // Hardware reports unmuted (`field[7] == 1` or `RDrptMUTE:0=...`):
            // F-06 early grace-window exit: close any active post-unmute grace window immediately
            // once hardware confirms unmuted so a subsequent physical front-panel mute (`field[7]==2`)
            // is honored without delay, while preserving MUTE_HARDWARE_SETTLE_MS after app mute.
            val pastSettleWindow = (nowMs - manualMuteTimestampMs) > MUTE_HARDWARE_SETTLE_MS
            if (!manualMuteLatched || pastSettleWindow) {
                closeUnmuteHardwareGraceWindow()
            } else {
                suppressPostGraceHardwareRelatch = false
            }
            val hardwareExplicitlyUnmuted = (manualMuteLatched || prevHw) && pastSettleWindow
            if (!manualMuteLatched || hardwareExplicitlyUnmuted) {
                manualMuteLatched = false
                if (hardwareExplicitlyUnmuted) {
                    RadarAppState.setManualMuteDeadline(null)
                    RadarAppState.cancelInstantMute()
                    RadarAppState.clearAutoMuteHold()
                    RadarAppState.clearMutedAlertDeadlines()
                    RadarAppState.clearManualAlertSuppressionReason()
                }
                RadarAppState.updateDetectorHardwareMuteReason(null)
                RadarAppState.updateR8MutedValue(false)
                RadarAppState.syncConnectedMuteFlag(false)
                RadarAppState.syncActiveAlertMuteFlag(false)
            }
        }

        fun sendR8Mute(nowMs: Long = System.currentTimeMillis()): R8CommandFeedback {
            val nextMuted = !RadarAppState.r8Muted.value
            if (!nextMuted) {
                return unmuteAllAndSyncHardware(nowMs)
            }
            val caps = RadarAppState.activeDetectorCapabilities.value
            val isV1Gen2 = caps.adapterType == AdapterType.V1_GEN2
            val quietRideMuted = !isV1Gen2 && isPriorityAlertQuietRideMuted()
            val alreadyHwMuted = !isV1Gen2 && isHardwareDetectorMuted()
            unmuteGraceUntilMs = 0L
            suppressPostGraceHardwareRelatch = false
            RadarAppState.updateR8MutedValue(true)
            manualMuteLatched = true
            manualMuteTimestampMs = nowMs
            RadarAppState.setManualMuteDeadline(nowMs + RadarAppState.MAX_MUTE_DURATION_MS)
            RadarAppState.dispatch(RadarCommand.SilenceAudio)
            RadarAppState.syncConnectedMuteFlag(true)
            RadarAppState.syncActiveAlertMuteFlag(true)

            val simulationActive = RadarAppState.isSimulationLoopActive.value
            val conn = RadarAppState.unidenConnectionState.value
            val isConnected = conn is UnidenConnectionState.Connected
            val canDispatchHardwareMute = !simulationActive &&
                isConnected &&
                caps.supportsRemoteMute &&
                (isV1Gen2 || (!alreadyHwMuted && !quietRideMuted))
            val dispatchedToHardware = if (canDispatchHardwareMute) {
                openPostMuteTxSilenceHoldoverIfAlertActive(expectedMuted = true, nowMs = nowMs)
                RadarAppState.dispatch(RadarCommand.MuteR8(targetMuted = true))
                RadarAppState.serviceRunning.value
            } else {
                if (quietRideMuted && !simulationActive) {
                    RadarAppState.appendLog(
                        "R8 CMD",
                        "App audio silenced • skipped BTreqMUTE:1 (Quiet-Ride field[7]==6 active)"
                    )
                }
                false
            }
            val shortLabel = if (isConnected) {
                caps.shortName.ifBlank { "Radar" }
            } else {
                "Radar"
            }
            val feedback = if (dispatchedToHardware) {
                R8CommandFeedback(
                    command = "MUTE",
                    deliveredToHardware = true,
                    message = "$shortLabel & App Audio Muted"
                )
            } else {
                if (!isConnected && !simulationActive) {
                    RadarAppState.dispatch(RadarCommand.AutoConnectR8)
                }
                val msg = when {
                    simulationActive -> "Audio muted locally (simulation active)"
                    !isConnected -> "Audio muted locally • Linking Radar BLE..."
                    !caps.supportsRemoteMute -> "App audio muted • $shortLabel remote mute unsupported"
                    quietRideMuted -> "App audio muted • $shortLabel already Quiet-Ride muted"
                    alreadyHwMuted -> "App audio muted • $shortLabel already hardware muted"
                    else -> "App muted • $shortLabel BLE service inactive"
                }
                RadarAppState.appendLog(
                    "R8 CMD",
                    msg,
                    isWarning = !simulationActive && !quietRideMuted && !alreadyHwMuted
                )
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
            suppressPostGraceHardwareRelatch = true
            manualMuteTimestampMs = nowMs
            unmuteGraceUntilMs = nowMs + UNMUTE_HARDWARE_GRACE_MS
            RadarAppState.setManualMuteDeadline(null)
            RadarAppState.cancelInstantMute()
            RadarAppState.clearAutoMuteHold()
            RadarAppState.clearMutedAlertDeadlines()
            RadarAppState.clearManualAlertSuppressionReason()
            RadarAppState.syncActiveAlertMuteFlag(false)
            RadarAppState.setR8Muted(muted = false, dispatchHardwareCommand = false)

            val simulationActive = RadarAppState.isSimulationLoopActive.value
            val conn = RadarAppState.unidenConnectionState.value
            val isConnected = conn is UnidenConnectionState.Connected
            val caps = RadarAppState.activeDetectorCapabilities.value
            val shortLabel = if (isConnected) caps.shortName.ifBlank { "Radar" } else "Radar"
            val canDispatchHardwareUnmute = !simulationActive && isConnected && caps.supportsRemoteMute
            val dispatchedToHardware = if (canDispatchHardwareUnmute) {
                openPostMuteTxSilenceHoldoverIfAlertActive(expectedMuted = false, nowMs = nowMs)
                RadarAppState.dispatch(RadarCommand.SendDetectorCommand(DetectorCommand.Unmute))
                RadarAppState.serviceRunning.value
            } else {
                false
            }

            val feedback = if (dispatchedToHardware) {
                R8CommandFeedback(
                    command = "UNMUTE",
                    deliveredToHardware = true,
                    message = "$shortLabel & App Audio Unmuted"
                )
            } else {
                val msg = when {
                    simulationActive -> "Audio unmuted locally (simulation active)"
                    !isConnected -> "Audio unmuted locally"
                    !caps.supportsRemoteMute -> "App audio unmuted • $shortLabel remote mute unsupported"
                    else -> "App unmuted • $shortLabel BLE service inactive"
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

        /**
         * One-way Laser Jammer Disarm (`BTreqMUTE:4`, Receive-Only).
         * Safety invariant: strictly one-way disarm only — re-arming stays physical-detector-only.
         */
        fun sendLaserJammerDisarm(): R8CommandFeedback {
            val conn = RadarAppState.unidenConnectionState.value
            val isConnected = conn is UnidenConnectionState.Connected
            val caps = RadarAppState.activeDetectorCapabilities.value
            val shortLabel = if (isConnected) caps.shortName.ifBlank { "Radar" } else "Radar"
            if (isConnected && !caps.supportsRemoteMute) {
                val unsupported = R8CommandFeedback(
                    command = "JAMMER DISARM",
                    deliveredToHardware = false,
                    message = "Laser jammer disarm not supported by ${caps.modelName.ifBlank { shortLabel }}"
                )
                RadarAppState.publishR8CommandFeedback(unsupported)
                return unsupported
            }
            RadarAppState.dispatch(RadarCommand.SendDetectorCommand(DetectorCommand.DisarmLaserJammer))
            val deliveredOptimistic = RadarAppState.serviceRunning.value && isConnected
            val feedback = if (deliveredOptimistic) {
                R8CommandFeedback(
                    command = "JAMMER DISARM",
                    deliveredToHardware = true,
                    message = "$shortLabel laser jammer set to Receive-Only"
                )
            } else {
                val msg = if (isConnected) {
                    "$shortLabel jammer disarm queued (BLE service inactive)"
                } else {
                    "Radar BLE not linked — jammer disarm unavailable"
                }
                RadarAppState.appendLog("R8 CMD", msg, isWarning = true)
                R8CommandFeedback(
                    command = "JAMMER DISARM",
                    deliveredToHardware = false,
                    message = msg
                )
            }
            RadarAppState.publishR8CommandFeedback(feedback)
            return feedback
        }
    }

    val bleManager: UnidenR8BleManager = UnidenR8BleManager(
        context = context,
        scope = scope,
        onAlertReceived = { alert ->
            handleRawUnidenAlert(alert)
        },
        onBogeyFrameReceived = { bogeys ->
            if (activeAdapter === bleManager.unidenAdapter) {
                val reconciledBogeys = reconcileMixedMutePriorityOrder(bogeys)
                val holdoverAbsorbsEmpty = reconciledBogeys.isEmpty() &&
                    isPostMuteTxSilenceHoldoverActive() &&
                    RadarAppState.activeRadarAlert.value?.let { !it.isGhostTail } == true
                if (!holdoverAbsorbsEmpty) {
                    reconcileLaserJammerStateFromBogeys(reconciledBogeys)
                }
                reconcileMixedBogeyPriorityMuteState(reconciledBogeys, preHandleFrame = true)
                telemetryCoordinator.handleBogeyFrame(
                    bogeys = reconciledBogeys,
                    cachedAutoMuteZones = cachedAutoMuteZonesProvider(),
                    cachedLockoutRules = cachedLockoutRulesProvider(),
                    capabilities = bleManager.unidenAdapter.capabilities,
                    onCompletedEncounter = onCompletedEncounter
                )
                reconcileMixedBogeyPriorityMuteState(reconciledBogeys, preHandleFrame = false)
            }
        },
        onMuteStateUpdated = { muted ->
            handleIncomingHardwareMute(muted)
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
        onActiveRadarVisualChanged = onActiveRadarVisualChanged,
        sendActiveAdapterCommand = { cmd -> sendCommandToActiveAdapter(cmd) },
        onEvaluateLiveMrcdCameraConfirmation = onEvaluateLiveMrcdCameraConfirmation
    )

    val v1Gen2Adapter: V1Gen2Adapter = V1Gen2Adapter(
        context = context,
        scope = scope,
        targetDeviceAddressProvider = {
            resolveSavedV1Address()
        },
        onConnectRequested = {
            if (selectedAdapterType != AdapterType.UNIDEN &&
                activeAdapter === v1Gen2Adapter &&
                v1Gen2Adapter.getActiveDeviceAddress().isNullOrBlank() &&
                resolveSavedV1Address().isNullOrBlank()
            ) {
                bleManager.startBleScan()
            }
        },
        onMuteStateUpdated = { muted ->
            if (activeAdapter === v1Gen2Adapter) {
                handleIncomingHardwareMute(muted)
            }
        },
        onAnalyzerModeUpdated = { mode ->
            if (activeAdapter === v1Gen2Adapter) {
                RadarAppState.updateV1AnalyzerMode(mode)
            }
        },
        onVersionReceived = { version ->
            RadarAppState.appendLog("V1 BLE", "Valentine One V1 Gen2 firmware: $version")
        },
        onConnectionStateChanged = { connState ->
            if (activeAdapter === v1Gen2Adapter) {
                RadarAppState.updateUnidenConnectionState(connState)
                if (connState is UnidenConnectionState.Connected) {
                    RadarAppState.setWasDetectorConnectedThisSession(true)
                    RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
                }
                onEvaluateStandaloneLockoutCue()
            }
        },
        onPairedEndpointDiscovered = { macAddress, serviceUuid, _ ->
            if (selectedAdapterType != AdapterType.UNIDEN) {
                scope.launch {
                    // Preserve persisted AdapterType (e.g., AUTO stays AUTO during auto-discovery).
                    settingsStore.savePreferredR8Address(
                        address = macAddress,
                        serviceOrCharUuid = serviceUuid,
                        adapterType = null
                    )
                }
            }
        }
    )

    @Volatile
    private var selectedAdapterType: AdapterType = DetectorAdapterPrefs.getAdapterType(context)

    @Volatile
    private var activeAdapter: RadarDetectorAdapter = bleManager.unidenAdapter

    private var connectionStateJob: Job? = null
    private var capabilityCollectorJob: Job? = null

    private val _hardwareLaserJammerMode = MutableStateFlow(LaserJammerState.NONE)
    val hardwareLaserJammerMode: StateFlow<LaserJammerState> = _hardwareLaserJammerMode.asStateFlow()

    @Volatile
    private var latchedReceiveOnlyMode: Boolean = false

    @Volatile
    private var liveLaserBogeyJammerState: LaserJammerState = LaserJammerState.NONE

    /**
     * Optional hook notified whenever the reconciled laser jammer state changes across live
     * `LASER` bogey slots (`JAMMING` / `DISARMED`), `5987B4EF` `4=1` (`RECEIVE_ONLY`), and
     * RX-only physical button `3=1` re-arm (`NONE`).
     */
    @Volatile
    var onLaserJammerStateChanged: ((LaserJammerState) -> Unit)? = null

    private val v1BogeyFrameCallback: (List<Bogey>) -> Unit = { bogeys ->
        if (activeAdapter === v1Gen2Adapter) {
            telemetryCoordinator.handleBogeyFrame(
                bogeys = bogeys,
                cachedAutoMuteZones = cachedAutoMuteZonesProvider(),
                cachedLockoutRules = cachedLockoutRulesProvider(),
                capabilities = v1Gen2Adapter.capabilities,
                onCompletedEncounter = onCompletedEncounter
            )
        }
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
        bleManager.selectedAdapterTypeProvider = { selectedAdapterType }
        bleManager.isExternalAdapterConnected = {
            selectedAdapterType != AdapterType.UNIDEN &&
                activeAdapter === v1Gen2Adapter &&
                (v1Gen2Adapter.isGattConnected() ||
                    RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected)
        }
        bleManager.isExternalAdapterConnecting = {
            selectedAdapterType != AdapterType.UNIDEN &&
                activeAdapter === v1Gen2Adapter &&
                v1Gen2Adapter.state == DetectorAdapterState.RECONNECTING &&
                RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connecting
        }
        bleManager.onExternalAdapterDeviceSelected = { device, deviceName, serviceUuids, _ ->
            routeDiscoveredDeviceToActiveAdapter(device, deviceName, serviceUuids)
        }
        bleManager.unidenAdapter.onPairedEndpointDiscovered = { macAddress, serviceOrCharUuid ->
            if (selectedAdapterType != AdapterType.V1_GEN2) {
                persistUnidenPairedEndpoint(
                    macAddress = macAddress,
                    serviceOrCharUuid = serviceOrCharUuid
                )
            }
        }
        bindActiveAdapter(resolveAdapterForType(selectedAdapterType), teardownPrevious = false)
    }

    fun getSelectedAdapterType(): AdapterType = selectedAdapterType

    fun getActiveAdapter(): RadarDetectorAdapter = activeAdapter

    /**
     * Persists and selects the user's [AdapterType] (`AUTO`, `UNIDEN`, `V1_GEN2`), cleanly tearing
     * down the prior adapter's GATT client, coroutines, TX queues, and watchdogs on switch.
     */
    fun selectAdapterType(type: AdapterType): RadarDetectorAdapter {
        selectedAdapterType = type
        DetectorAdapterPrefs.setAdapterType(context, type)
        when (type) {
            AdapterType.UNIDEN -> {
                v1Gen2Adapter.clearListeners()
                v1Gen2Adapter.disconnect()
            }
            AdapterType.V1_GEN2 -> {
                bleManager.cancelDiscoveryAndCloseUnidenGatt()
                bleManager.unidenAdapter.onGattDisconnected(unexpected = false)
            }
            AdapterType.AUTO -> Unit
        }
        val targetAdapter = resolveAdapterForType(type)
        if (activeAdapter !== targetAdapter) {
            switchSessionAdapter(targetAdapter)
        } else {
            RadarAppState.updateActiveDetectorCapabilities(activeAdapter.capabilities)
            RadarAppState.updateDetectorAdapterState(activeAdapter.state)
        }
        return activeAdapter
    }

    private fun resolveAdapterForType(type: AdapterType): RadarDetectorAdapter {
        return when (type) {
            AdapterType.UNIDEN -> bleManager.unidenAdapter
            AdapterType.V1_GEN2 -> v1Gen2Adapter
            AdapterType.AUTO -> {
                if (activeAdapter === v1Gen2Adapter && v1Gen2Adapter.isGattConnected()) {
                    v1Gen2Adapter
                } else {
                    val lastUuid = RadarAppState.settings.value.lastPairedBleUuid
                        .ifBlank { DetectorAdapterPrefs.getLastPairedBleUuid(context) }
                    if (lastUuid.equals(V1Gen2Adapter.ESP_SERVICE_UUID.toString(), ignoreCase = true)) {
                        v1Gen2Adapter
                    } else {
                        bleManager.unidenAdapter
                    }
                }
            }
        }
    }

    private fun shouldRouteToV1Adapter(
        device: BluetoothDevice,
        deviceName: String,
        serviceUuids: List<UUID>
    ): Boolean {
        if (selectedAdapterType == AdapterType.UNIDEN) {
            return false
        }

        val matchesV1 = DetectorBleUuidRegistry.matchesAdapterType(
            adapterType = AdapterType.V1_GEN2,
            deviceName = deviceName,
            serviceUuids = serviceUuids
        )
        if (matchesV1) return true

        val matchesUniden = DetectorBleUuidRegistry.matchesAdapterType(
            adapterType = AdapterType.UNIDEN,
            deviceName = deviceName,
            serviceUuids = serviceUuids
        )
        if (matchesUniden) return false

        if (selectedAdapterType == AdapterType.V1_GEN2) {
            return true
        }

        if (selectedAdapterType == AdapterType.AUTO) {
            val savedMac = RadarAppState.settings.value.preferredR8Address
                .ifBlank { DetectorAdapterPrefs.getLastPairedBleMac(context) }
            val savedUuid = RadarAppState.settings.value.lastPairedBleUuid
                .ifBlank { DetectorAdapterPrefs.getLastPairedBleUuid(context) }
            if (savedMac.isNotBlank() &&
                device.address.equals(savedMac, ignoreCase = true) &&
                savedUuid.equals(V1Gen2Adapter.ESP_SERVICE_UUID.toString(), ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Pre-GATT device router invoked by [UnidenR8BleManager] before opening Uniden GATT.
     *
     * - When [selectedAdapterType] is [AdapterType.UNIDEN], strictly blocks ANY V1 / ESP-UUID
     *   peripheral (including V1 Gen2 and V1 Gen1 + V1C LE) from attaching to [v1Gen2Adapter] or
     *   opening Uniden GATT.
     * - When [selectedAdapterType] is [AdapterType.V1_GEN2], strictly blocks Uniden-only
     *   peripherals while preserving full V1 Gen2 / V1C LE ESP connectivity.
     * - When [selectedAdapterType] is [AdapterType.AUTO], dynamically routes V1 / ESP peripherals
     *   to [v1Gen2Adapter] and Uniden peripherals to [UnidenAdapter] while preserving `AUTO`.
     */
    private fun routeDiscoveredDeviceToActiveAdapter(
        device: BluetoothDevice,
        deviceName: String,
        serviceUuids: List<UUID>
    ): Boolean {
        val matchesV1 = DetectorBleUuidRegistry.matchesAdapterType(
            adapterType = AdapterType.V1_GEN2,
            deviceName = deviceName,
            serviceUuids = serviceUuids
        )
        val matchesUniden = DetectorBleUuidRegistry.matchesAdapterType(
            adapterType = AdapterType.UNIDEN,
            deviceName = deviceName,
            serviceUuids = serviceUuids
        )

        if (selectedAdapterType == AdapterType.UNIDEN) {
            v1Gen2Adapter.clearListeners()
            v1Gen2Adapter.disconnect()
            if (matchesV1) {
                RadarAppState.appendLog(
                    "ADAPTER",
                    "Blocked V1/ESP peripheral $deviceName (${device.address}) — AdapterType.UNIDEN active"
                )
                return true
            }
            if (activeAdapter === v1Gen2Adapter) {
                switchSessionAdapter(bleManager.unidenAdapter)
            }
            return false
        }

        if (selectedAdapterType == AdapterType.V1_GEN2 && matchesUniden && !matchesV1) {
            RadarAppState.appendLog(
                "ADAPTER",
                "Blocked Uniden peripheral $deviceName (${device.address}) — AdapterType.V1_GEN2 active"
            )
            return true
        }

        if (shouldRouteToV1Adapter(device, deviceName, serviceUuids)) {
            bleManager.cancelDiscoveryAndCloseUnidenGatt()
            bleManager.unidenAdapter.onGattDisconnected(unexpected = false)
            if (activeAdapter !== v1Gen2Adapter) {
                switchSessionAdapter(v1Gen2Adapter)
            }
            RadarAppState.appendLog(
                "V1 BLE",
                "Routing $deviceName (${device.address}) to Valentine One V1 Gen2 adapter (pref=${selectedAdapterType.storageKey})"
            )
            v1Gen2Adapter.connectDevice(device)
            return true
        }

        if (activeAdapter === v1Gen2Adapter) {
            switchSessionAdapter(bleManager.unidenAdapter)
        }
        return false
    }

    /**
     * Switches the active session adapter without overwriting persisted [selectedAdapterType],
     * cleanly tearing down the prior adapter's GATT callbacks, coroutines, TX queues, and watchdogs.
     */
    private fun switchSessionAdapter(targetAdapter: RadarDetectorAdapter) {
        val previousAdapter = activeAdapter
        if (previousAdapter === targetAdapter) return

        previousAdapter.clearListeners()
        if (previousAdapter === bleManager.unidenAdapter) {
            bleManager.cancelDiscoveryAndCloseUnidenGatt()
            bleManager.unidenAdapter.onGattDisconnected(unexpected = false)
        } else {
            previousAdapter.disconnect()
        }
        clearPostMuteTxSilenceHoldover()
        handleRawUnidenAlert(null)
        RadarAppState.updateActiveNormalizedBogeys(emptyList())
        bindActiveAdapter(targetAdapter, teardownPrevious = false)
    }

    private fun bindActiveAdapter(adapter: RadarDetectorAdapter, teardownPrevious: Boolean) {
        if (teardownPrevious) {
            activeAdapter.clearListeners()
        }
        activeAdapter = adapter
        if (adapter === bleManager.unidenAdapter) {
            if (selectedAdapterType == AdapterType.UNIDEN) {
                v1Gen2Adapter.clearListeners()
                v1Gen2Adapter.disconnect()
            }
            bindUnidenLaserJammerCallbacks()
            bleManager.bindAdapterStateListener { state ->
                if (state == DetectorAdapterState.DISCONNECTED ||
                    state == DetectorAdapterState.STALE
                ) {
                    clearPostMuteTxSilenceHoldover()
                    resetLaserJammerSessionState()
                    handleRawUnidenAlert(null)
                    onEvaluateStandaloneLockoutCue()
                }
            }
        } else {
            if (selectedAdapterType == AdapterType.V1_GEN2) {
                bleManager.cancelDiscoveryAndCloseUnidenGatt()
                bleManager.unidenAdapter.onGattDisconnected(unexpected = false)
            }
            clearUnidenLaserJammerCallbacks()
            resetLaserJammerSessionState()
            adapter.clearListeners()
            adapter.onBogeyFrame(v1BogeyFrameCallback)
            adapter.onStateChange(adapterStateCallback)
            if (adapter === v1Gen2Adapter) {
                RadarAppState.updateV1AnalyzerMode(v1Gen2Adapter.activeAnalyzerMode)
            }
        }
        RadarAppState.updateActiveDetectorCapabilities(adapter.capabilities)
        RadarAppState.updateDetectorAdapterState(adapter.state)
    }

    private fun bindUnidenLaserJammerCallbacks() {
        bleManager.unidenAdapter.onLaserJammerModeReport = { jammerMode, isHardwareRearmed ->
            if (activeAdapter === bleManager.unidenAdapter) {
                handleLaserJammerModeReport(jammerMode, isHardwareRearmed)
            }
        }
        bleManager.onLaserJammerModeReport = { jammerMode, isHardwareRearmed ->
            if (activeAdapter === bleManager.unidenAdapter) {
                bleManager.unidenAdapter.onHardwareLaserJammerModeReport(
                    jammerMode = jammerMode,
                    isHardwareRearmed = isHardwareRearmed
                )
            }
        }
    }

    private fun clearUnidenLaserJammerCallbacks() {
        bleManager.onLaserJammerModeReport = null
        bleManager.unidenAdapter.onLaserJammerModeReport = null
    }

    private fun jammerSeverityRank(state: LaserJammerState): Int = when (state) {
        LaserJammerState.JAMMING -> 3
        LaserJammerState.RECEIVE_ONLY -> 2
        LaserJammerState.DISARMED -> 1
        LaserJammerState.NONE -> 0
    }

    private fun recomputeAndPublishLaserJammerState(forceClearReceiveOnly: Boolean = false) {
        val receiveOnlyActive = !forceClearReceiveOnly &&
            (latchedReceiveOnlyMode || RadarAppState.isLaserJammerReceiveOnlyLatched())
        val effective = when {
            liveLaserBogeyJammerState == LaserJammerState.JAMMING -> LaserJammerState.JAMMING
            receiveOnlyActive -> LaserJammerState.RECEIVE_ONLY
            liveLaserBogeyJammerState == LaserJammerState.RECEIVE_ONLY -> LaserJammerState.RECEIVE_ONLY
            else -> LaserJammerState.NONE
        }
        if (_hardwareLaserJammerMode.value != effective || forceClearReceiveOnly) {
            _hardwareLaserJammerMode.value = effective
            onLaserJammerStateChanged?.invoke(effective)
        }
    }

    internal fun handleLaserJammerModeReport(
        jammerMode: LaserJammerState?,
        isHardwareRearmed: Boolean
    ) {
        val clearedByRearm = isHardwareRearmed || jammerMode == LaserJammerState.NONE
        when {
            jammerMode == LaserJammerState.RECEIVE_ONLY -> {
                latchedReceiveOnlyMode = true
                if (liveLaserBogeyJammerState == LaserJammerState.JAMMING) {
                    liveLaserBogeyJammerState = LaserJammerState.RECEIVE_ONLY
                }
            }
            clearedByRearm -> {
                latchedReceiveOnlyMode = false
                if (liveLaserBogeyJammerState == LaserJammerState.RECEIVE_ONLY) {
                    liveLaserBogeyJammerState = LaserJammerState.NONE
                }
            }
        }
        recomputeAndPublishLaserJammerState(forceClearReceiveOnly = clearedByRearm)
    }

    internal fun reconcileLaserJammerStateFromBogeys(bogeys: List<Bogey>) {
        val bestLiveState = bogeys
            .asSequence()
            .filter { !it.isJunked && it.band == RadarBand.LASER }
            .map { bogey ->
                if (bogey.laserJammerState == LaserJammerState.DISARMED) {
                    LaserJammerState.NONE
                } else {
                    bogey.laserJammerState
                }
            }
            .maxByOrNull { jammerSeverityRank(it) }
            ?: LaserJammerState.NONE
        val receiveOnlyLatched = latchedReceiveOnlyMode || RadarAppState.isLaserJammerReceiveOnlyLatched()
        val effectiveLiveState = when (bestLiveState) {
            LaserJammerState.RECEIVE_ONLY -> {
                latchedReceiveOnlyMode = true
                LaserJammerState.RECEIVE_ONLY
            }
            LaserJammerState.JAMMING -> {
                // Preserve RECEIVE_ONLY latch against lingering 7/8-field JAMMING frames that lack
                // a 9th field until Laser clears or hardware 3=1 re-arm arrives.
                if (receiveOnlyLatched) LaserJammerState.RECEIVE_ONLY else LaserJammerState.JAMMING
            }
            LaserJammerState.DISARMED, LaserJammerState.NONE -> LaserJammerState.NONE
        }
        liveLaserBogeyJammerState = effectiveLiveState
        recomputeAndPublishLaserJammerState()
    }

    private fun resetLaserJammerSessionState() {
        latchedReceiveOnlyMode = false
        liveLaserBogeyJammerState = LaserJammerState.NONE
        if (_hardwareLaserJammerMode.value != LaserJammerState.NONE) {
            _hardwareLaserJammerMode.value = LaserJammerState.NONE
            onLaserJammerStateChanged?.invoke(LaserJammerState.NONE)
        }
    }

    private fun handleRawUnidenAlert(alert: UnidenAlert?) {
        telemetryCoordinator.handleAlert(
            alert = alert,
            cachedAutoMuteZones = cachedAutoMuteZonesProvider(),
            cachedLockoutRules = cachedLockoutRulesProvider(),
            onCompletedEncounter = onCompletedEncounter
        )
    }

    fun sendCommandToActiveAdapter(command: DetectorCommand): Boolean {
        if (RadarAppState.isSimulationLoopActive.value) return true
        val current = activeAdapter
        return if (current === bleManager.unidenAdapter) {
            val sent = bleManager.sendDetectorCommand(command)
            if (sent && (command == DetectorCommand.Mute || command == DetectorCommand.Unmute)) {
                openPostMuteTxSilenceHoldoverIfAlertActive(
                    expectedMuted = command == DetectorCommand.Mute
                )
            }
            sent
        } else {
            current.sendCommand(command)
        }
    }

    fun startStateCollectors() {
        if (activeAdapter === bleManager.unidenAdapter) {
            bindUnidenLaserJammerCallbacks()
        }
        connectionStateJob?.cancel()
        connectionStateJob = scope.launch {
            RadarAppState.unidenConnectionState.collect { state ->
                if (isSimulationIsolationActive()) return@collect
                if (state is UnidenConnectionState.Disconnected) {
                    clearPostMuteTxSilenceHoldover()
                    resetLaserJammerSessionState()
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
        if (selectedAdapterType == AdapterType.UNIDEN) {
            v1Gen2Adapter.disconnect()
        }
        val effectivePreferred = resolvePreferredAddressForSelectedAdapter(preferredAddress)
        bleManager.startSessionDiscoveryScan(
            preferredAddress = effectivePreferred,
            resetSessionConnectedFlag = resetSessionConnectedFlag
        )
    }

    private fun resolvePreferredAddressForSelectedAdapter(explicitPreferred: String = ""): String {
        val settings = RadarAppState.settings.value
        val savedMac = settings.preferredR8Address.trim()
        val candidate = explicitPreferred.trim().ifBlank { savedMac }
        if (candidate.isBlank()) return ""
        val savedUuid = settings.lastPairedBleUuid
            .ifBlank { DetectorAdapterPrefs.getLastPairedBleUuid(context) }
        val savedIsV1Uuid = savedUuid.equals(V1Gen2Adapter.ESP_SERVICE_UUID.toString(), ignoreCase = true)
        val candidateIsSavedMac = savedMac.isNotBlank() && candidate.equals(savedMac, ignoreCase = true)
        return when (selectedAdapterType) {
            AdapterType.UNIDEN -> if (candidateIsSavedMac && savedIsV1Uuid) "" else candidate
            AdapterType.V1_GEN2 -> if (candidateIsSavedMac && !savedIsV1Uuid) "" else candidate
            AdapterType.AUTO -> candidate
        }
    }

    private fun resolveSavedV1Address(): String? {
        val settings = RadarAppState.settings.value
        val savedUuid = settings.lastPairedBleUuid
            .ifBlank { DetectorAdapterPrefs.getLastPairedBleUuid(context) }
        if (!savedUuid.equals(V1Gen2Adapter.ESP_SERVICE_UUID.toString(), ignoreCase = true)) {
            return null
        }
        return settings.preferredR8Address.trim()
            .ifBlank { DetectorAdapterPrefs.getLastPairedBleMac(context).trim() }
            .ifBlank { null }
    }

    @SuppressLint("MissingPermission")
    private fun safeBluetoothDeviceName(device: BluetoothDevice): String? =
        runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun isExplicitTargetV1Peripheral(
        targetAddr: String,
        deviceName: String?,
        discoveredUuids: List<UUID>
    ): Boolean {
        if (selectedAdapterType == AdapterType.UNIDEN) return false
        val matchesV1 = DetectorBleUuidRegistry.matchesAdapterType(
            adapterType = AdapterType.V1_GEN2,
            deviceName = deviceName,
            serviceUuids = discoveredUuids
        )
        if (matchesV1) return true
        val matchesUniden = DetectorBleUuidRegistry.matchesAdapterType(
            adapterType = AdapterType.UNIDEN,
            deviceName = deviceName,
            serviceUuids = discoveredUuids
        )
        if (matchesUniden) return false
        if (selectedAdapterType == AdapterType.V1_GEN2) return true
        val settings = RadarAppState.settings.value
        val savedMac = settings.preferredR8Address.trim()
            .ifBlank { DetectorAdapterPrefs.getLastPairedBleMac(context).trim() }
        val savedUuid = settings.lastPairedBleUuid
            .ifBlank { DetectorAdapterPrefs.getLastPairedBleUuid(context) }
        return savedMac.isNotBlank() &&
            targetAddr.equals(savedMac, ignoreCase = true) &&
            savedUuid.equals(V1Gen2Adapter.ESP_SERVICE_UUID.toString(), ignoreCase = true)
    }

    /**
     * Explicitly overwrites `KEY_LAST_PAIRED_BLE_UUID` (in both [DetectorAdapterPrefs] and
     * [SettingsStore]) with a non-blank Uniden service/characteristic UUID so a stale
     * `V1Gen2Adapter.ESP_SERVICE_UUID` never lingers alongside a Uniden MAC, while passing
     * `adapterType = null` so `AdapterType.AUTO` stays `AUTO` and explicit `UNIDEN` stays `UNIDEN`.
     */
    private fun persistUnidenPairedEndpoint(
        macAddress: String,
        serviceOrCharUuid: String? = null,
        discoveredUuids: List<UUID> = emptyList()
    ) {
        val cleanMac = macAddress.trim()
        if (cleanMac.isEmpty()) return
        val resolvedUuid = resolveUnidenPairedBleUuid(
            serviceOrCharUuid = serviceOrCharUuid,
            discoveredUuids = discoveredUuids
        )
        DetectorAdapterPrefs.saveLastPairedBleEndpoint(
            context = context,
            macAddress = cleanMac,
            serviceOrCharUuid = resolvedUuid,
            adapterType = null
        )
        val cur = RadarAppState.settings.value
        if (!cur.preferredR8Address.equals(cleanMac, ignoreCase = true) ||
            !cur.lastPairedBleUuid.equals(resolvedUuid, ignoreCase = true)
        ) {
            RadarAppState.updateSettings(
                cur.copy(
                    preferredR8Address = cleanMac,
                    lastPairedBleUuid = resolvedUuid
                )
            )
        }
        scope.launch {
            settingsStore.savePreferredR8Address(
                address = cleanMac,
                serviceOrCharUuid = resolvedUuid,
                adapterType = null
            )
        }
    }

    /**
     * Keeps session `r8Muted` aligned with the promoted priority alert when a multi-bogey frame
     * mixes a muted non-priority slot (e.g. rear K) with an unmuted higher-priority threat (e.g. Ka),
     * preventing mute state/button labels from flipping erratically without an explicit manual latch.
     */
    private fun reconcileMixedBogeyPriorityMuteState(
        bogeys: List<Bogey>,
        preHandleFrame: Boolean = false
    ) {
        if (bogeys.size < 2) return
        if (isExplicitUserMuteActive()) {
            return
        }
        val hasMuted = bogeys.any { it.isMuted }
        val hasUnmuted = bogeys.any { !it.isMuted }
        if (!hasMuted || !hasUnmuted) return

        val priorityAlert = RadarAppState.activeRadarAlert.value?.takeIf { !it.isGhostTail }
        val highestPriorityBogey = selectHighestPriorityBogey(bogeys)
        val unmutedPriorityThreat = hasConflictingUnmutedPriorityBogey(bogeys) ||
            (highestPriorityBogey != null && !highestPriorityBogey.isMuted) ||
            (!preHandleFrame && priorityAlert != null && !priorityAlert.isMuted)
        if (unmutedPriorityThreat) {
            val wasMuted = lastHardwareMuteFlag || RadarAppState.r8Muted.value
            lastHardwareMuteFlag = false
            RadarAppState.updateDetectorHardwareMuteReason(null)
            if (RadarAppState.r8Muted.value) {
                RadarAppState.updateR8MutedValue(false)
                RadarAppState.syncConnectedMuteFlag(false)
                RadarAppState.syncActiveAlertMuteFlag(false)
            }
            if (wasMuted || !preHandleFrame) {
                telemetryCoordinator.handleHardwareMuteTransition(false)
            }
        } else if (!preHandleFrame &&
            priorityAlert != null &&
            priorityAlert.isMuted &&
            !isUnmuteGraceWindowActive() &&
            !suppressPostGraceHardwareRelatch
        ) {
            syncHardwareMuteState(true)
            telemetryCoordinator.handleHardwareMuteTransition(true)
        }
    }

    private fun handleIncomingHardwareMute(muted: Boolean) {
        if (muted &&
            !isExplicitUserMuteActive() &&
            hasConflictingUnmutedPriorityBogey(RadarAppState.activeNormalizedBogeys.value)
        ) {
            return
        }
        syncHardwareMuteState(muted)
        telemetryCoordinator.handleHardwareMuteTransition(muted)
    }

    fun sendMuteCommand(): Boolean {
        val quietRideMuted = isPriorityAlertQuietRideMuted()
        if (isHardwareDetectorMuted() || quietRideMuted) {
            if (quietRideMuted) {
                RadarAppState.dispatch(RadarCommand.SilenceAudio)
                RadarAppState.appendLog(
                    "R8 CMD",
                    "App audio silenced • skipped BTreqMUTE:1 (Quiet-Ride field[7]==6 active)"
                )
            }
            telemetryCoordinator.sessionManager.updateActiveSessionMuteState(true)
            return true
        }
        return sendCommandToActiveAdapter(DetectorCommand.Mute)
    }

    /**
     * Dispatches hardware GPS Mute Memory (`BTreqMMEM:1,<freqMHz>`, with automatic `+5000` MHz
     * offset for `MRCD`) for a newly created manual or auto-learned lockout, strictly gated to
     * non-protected bands (`K`, `X`, `MRCD`, `GATSO`) and valid non-zero frequencies.
     * Never dispatches for `Ka`, `Laser`, or `POP`.
     */
    fun dispatchHardwareMuteMemoryIfEligible(
        band: RadarBand,
        frequencyGhz: Double?,
        sourceLabel: String
    ): Boolean {
        if (AutoMuteIntelligenceEngine.isRadarBandProtected(band)) return false
        if (!AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(band)) return false
        if (frequencyGhz == null || !isValidFrequencyGhzForBand(band, frequencyGhz)) return false
        if (!activeAdapter.capabilities.supportsRemoteMute) return false
        val sent = sendCommandToActiveAdapter(
            DetectorCommand.AddMuteMemory(frequencyGhz = frequencyGhz, band = band)
        )
        val freqText = String.format(Locale.US, "%.3f GHz", frequencyGhz)
        RadarAppState.appendLog(
            "LOCKOUT MMEM",
            "Dispatched BTreqMMEM:1 for ${band.displayName} $freqText ($sourceLabel, BLE TX=${if (sent) "OK" else "queued"})"
        )
        return sent
    }

    /**
     * Dispatches hardware GPS Mute Memory unlock (`BTreqMMEM:0,<freqMHz>`, with automatic `+5000`
     * MHz offset for `MRCD`) for a removed lockout, strictly gated to non-protected bands
     * (`K`, `X`, `MRCD`, `GATSO`) and valid non-zero frequencies. Never dispatches for `Ka`,
     * `Laser`, or `POP`.
     */
    fun dispatchHardwareRemoveMuteMemoryIfEligible(
        band: RadarBand,
        frequencyGhz: Double?,
        sourceLabel: String
    ): Boolean {
        if (AutoMuteIntelligenceEngine.isRadarBandProtected(band)) return false
        if (!AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(band)) return false
        if (frequencyGhz == null || !isValidFrequencyGhzForBand(band, frequencyGhz)) return false
        if (!activeAdapter.capabilities.supportsRemoteMute) return false
        val sent = sendCommandToActiveAdapter(
            DetectorCommand.RemoveMuteMemory(frequencyGhz = frequencyGhz, band = band)
        )
        val freqText = String.format(Locale.US, "%.3f GHz", frequencyGhz)
        RadarAppState.appendLog(
            "LOCKOUT MMEM",
            "Dispatched BTreqMMEM:0 unlock for ${band.displayName} $freqText ($sourceLabel, BLE TX=${if (sent) "OK" else "queued"})"
        )
        return sent
    }

    /**
     * One-way Laser Jammer Disarm (`BTreqMUTE:4`, Receive-Only) routed directly to the active
     * detector adapter. Safety invariant: strictly one-way disarm only (no Re-Arm dispatch).
     */
    fun dispatchLaserJammerDisarm(): Boolean {
        if (RadarAppState.isSimulationLoopActive.value) return true
        if (!activeAdapter.capabilities.supportsRemoteMute) return false
        val sent = sendCommandToActiveAdapter(DetectorCommand.DisarmLaserJammer)
        RadarAppState.appendLog(
            "R8 CMD",
            "Dispatched one-way BTreqMUTE:4 laser jammer disarm (BLE TX=${if (sent) "OK" else "failed"})",
            isWarning = !sent
        )
        return sent
    }

    /**
     * Handles all detector-specific [RadarCommand]s (`MuteR8`, `UserMarkR8`, `AutoConnectR8`,
     * `StartSessionDetectorScan`, `StartBleScan`, `StopBleScan`, `ConnectR8Device`,
     * `ConnectR8Address`, `DisconnectR8`, `SetR8SensitivityMode`, `SetAdapterType`,
     * `SetUnidenDetectorModel`, `SendDetectorCommand`).
     *
     * Returns `true` if [command] was a detector command handled here, or `false` otherwise.
     */
    fun handleDetectorCommand(command: RadarCommand): Boolean {
        return when (command) {
            is RadarCommand.MuteR8 -> {
                if (RadarAppState.isSimulationLoopActive.value) return true
                val connected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
                val caps = activeAdapter.capabilities
                val isV1Gen2 = caps.adapterType == AdapterType.V1_GEN2
                val modelName = caps.modelName
                val targetMuted = command.targetMuted ?: RadarAppState.r8Muted.value
                if (!targetMuted) {
                    openUnmuteHardwareGraceWindow()
                }
                telemetryCoordinator.sessionManager.updateActiveSessionMuteState(targetMuted)
                val quietRideMuted = targetMuted && !isV1Gen2 && isPriorityAlertQuietRideMuted()
                val alreadyHwMuted = targetMuted && !isV1Gen2 && isHardwareDetectorMuted()
                if (quietRideMuted) {
                    RadarAppState.dispatch(RadarCommand.SilenceAudio)
                }
                val skippedHardwareWrite = targetMuted && !isV1Gen2 && (alreadyHwMuted || quietRideMuted)
                val sent = if (!caps.supportsRemoteMute || !connected) {
                    false
                } else if (targetMuted) {
                    if (skippedHardwareWrite) {
                        if (quietRideMuted) {
                            RadarAppState.appendLog(
                                "R8 CMD",
                                "App audio silenced • skipped BTreqMUTE:1 (Quiet-Ride field[7]==6 active)"
                            )
                        }
                        false
                    } else {
                        sendCommandToActiveAdapter(DetectorCommand.Mute)
                    }
                } else {
                    sendCommandToActiveAdapter(DetectorCommand.Unmute)
                }
                if (connected) {
                    val verb = if (targetMuted) "MUTE" else "UNMUTE"
                    val message = when {
                        sent -> "$verb sent to $modelName"
                        !caps.supportsRemoteMute -> "App audio ${if (targetMuted) "muted" else "unmuted"} • $modelName remote mute unsupported"
                        quietRideMuted -> "App audio muted • $modelName already Quiet-Ride muted"
                        alreadyHwMuted -> "App audio muted • $modelName already hardware muted"
                        else -> "$modelName BLE write busy — try again"
                    }
                    RadarAppState.publishR8CommandFeedback(
                        R8CommandFeedback(
                            command = verb,
                            deliveredToHardware = sent,
                            message = message
                        )
                    )
                }
                true
            }
            RadarCommand.UserMarkR8 -> {
                if (RadarAppState.isSimulationLoopActive.value) return true
                val connected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
                val caps = activeAdapter.capabilities
                val modelName = caps.modelName
                if (!caps.supportsUserMark) {
                    RadarAppState.publishR8CommandFeedback(
                        R8CommandFeedback(
                            command = "USER MARK",
                            deliveredToHardware = false,
                            message = "User Mark not supported by $modelName"
                        )
                    )
                    return true
                }
                val sent = sendCommandToActiveAdapter(DetectorCommand.UserMark)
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
                if (RadarAppState.isSimulationLoopActive.value) return true
                if (selectedAdapterType == AdapterType.V1_GEN2) {
                    bleManager.cancelDiscoveryAndCloseUnidenGatt()
                    bleManager.unidenAdapter.onGattDisconnected(unexpected = false)
                    val savedV1Mac = resolveSavedV1Address()
                    if (!savedV1Mac.isNullOrBlank()) {
                        v1Gen2Adapter.connectByAddress(savedV1Mac)
                    } else {
                        bleManager.startBleScan()
                    }
                } else {
                    if (selectedAdapterType == AdapterType.UNIDEN) {
                        v1Gen2Adapter.disconnect()
                    }
                    bleManager.autoConnectPreferredOrR8(
                        resolvePreferredAddressForSelectedAdapter(),
                        scanIfUnpaired = true
                    )
                }
                true
            }
            RadarCommand.StartSessionDetectorScan -> {
                if (RadarAppState.isSimulationLoopActive.value) return true
                if (selectedAdapterType == AdapterType.UNIDEN) {
                    v1Gen2Adapter.disconnect()
                } else if (selectedAdapterType == AdapterType.V1_GEN2) {
                    bleManager.cancelDiscoveryAndCloseUnidenGatt()
                    bleManager.unidenAdapter.onGattDisconnected(unexpected = false)
                }
                val preferredForScan = resolvePreferredAddressForSelectedAdapter()
                bleManager.startSessionDiscoveryScan(
                    preferredAddress = preferredForScan,
                    resetSessionConnectedFlag = false
                )
                true
            }
            RadarCommand.StartBleScan -> {
                if (RadarAppState.isSimulationLoopActive.value) return true
                bleManager.startBleScan()
                true
            }
            RadarCommand.StopBleScan -> {
                bleManager.stopBleScan()
                true
            }
            is RadarCommand.ConnectR8Device -> {
                if (RadarAppState.isSimulationLoopActive.value) return true
                val targetAddr = command.device.address
                val targetName = safeBluetoothDeviceName(command.device)
                    ?: bleManager.getScannedDeviceName(targetAddr)
                val targetUuids = bleManager.getDiscoveredServiceUuids(targetAddr)
                if (isExplicitTargetV1Peripheral(targetAddr, targetName, targetUuids)) {
                    scope.launch {
                        settingsStore.savePreferredR8Address(
                            address = targetAddr,
                            serviceOrCharUuid = V1Gen2Adapter.ESP_SERVICE_UUID.toString(),
                            adapterType = null
                        )
                    }
                } else {
                    persistUnidenPairedEndpoint(
                        macAddress = targetAddr,
                        discoveredUuids = targetUuids
                    )
                }
                if (selectedAdapterType == AdapterType.UNIDEN ||
                    !v1Gen2Adapter.getActiveDeviceAddress().equals(targetAddr, ignoreCase = true)
                ) {
                    v1Gen2Adapter.disconnect()
                }
                bleManager.prepareForExplicitTargetConnect(targetAddr)
                bleManager.connectPairedR8(command.device)
                true
            }
            is RadarCommand.ConnectR8Address -> {
                if (RadarAppState.isSimulationLoopActive.value) return true
                val targetAddr = command.address.trim()
                val targetName = bleManager.getScannedDeviceName(targetAddr)
                    ?: RadarAppState.scannedBleDevices.value
                        .firstOrNull { it.address.equals(targetAddr, ignoreCase = true) }?.name
                    ?: RadarAppState.pairedDevices.value
                        .firstOrNull { it.address.equals(targetAddr, ignoreCase = true) }?.name
                val targetUuids = bleManager.getDiscoveredServiceUuids(targetAddr)
                if (isExplicitTargetV1Peripheral(targetAddr, targetName, targetUuids)) {
                    scope.launch {
                        settingsStore.savePreferredR8Address(
                            address = targetAddr,
                            serviceOrCharUuid = V1Gen2Adapter.ESP_SERVICE_UUID.toString(),
                            adapterType = null
                        )
                    }
                } else {
                    persistUnidenPairedEndpoint(
                        macAddress = targetAddr,
                        discoveredUuids = targetUuids
                    )
                }
                if (selectedAdapterType == AdapterType.UNIDEN ||
                    !v1Gen2Adapter.getActiveDeviceAddress().equals(targetAddr, ignoreCase = true)
                ) {
                    v1Gen2Adapter.disconnect()
                }
                bleManager.prepareForExplicitTargetConnect(targetAddr)
                bleManager.connectByAddress(targetAddr)
                true
            }
            RadarCommand.DisconnectR8 -> {
                disconnectDetector(teardownListeners = false)
                true
            }
            is RadarCommand.SetR8SensitivityMode -> {
                if (RadarAppState.isSimulationLoopActive.value) return true
                if (activeAdapter.capabilities.adapterType == AdapterType.UNIDEN) {
                    telemetryCoordinator.setManualSensitivityMode(command.mode)
                }
                true
            }
            is RadarCommand.SetAdapterType -> {
                val resolved = selectAdapterType(command.adapterType)
                RadarAppState.appendLog(
                    "ADAPTER",
                    "Hardware preference set to ${command.adapterType.displayName} (active=${resolved.capabilities.modelName})"
                )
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
                if (activeAdapter === bleManager.unidenAdapter) {
                    RadarAppState.updateActiveDetectorCapabilities(bleManager.unidenAdapter.capabilities)
                }
                true
            }
            is RadarCommand.SendDetectorCommand -> {
                if (RadarAppState.isSimulationLoopActive.value) return true
                val cmd = command.command
                if (cmd is DetectorCommand.V1AnalyzerMode) {
                    RadarAppState.updateV1AnalyzerMode(cmd.mode)
                    val sent = sendCommandToActiveAdapter(cmd)
                    val modelName = activeAdapter.capabilities.modelName
                    val modeLabel = when (cmd.mode) {
                        com.example.state.V1AnalyzerModeOption.ALL_BOGEYS -> "All Bogeys"
                        com.example.state.V1AnalyzerModeOption.LOGIC -> "Logic"
                        com.example.state.V1AnalyzerModeOption.ADVANCED_LOGIC -> "Advanced Logic"
                    }
                    RadarAppState.publishR8CommandFeedback(
                        R8CommandFeedback(
                            command = "V1 MODE",
                            deliveredToHardware = sent,
                            message = if (sent) {
                                "$modelName mode set to $modeLabel"
                            } else {
                                "$modelName mode queued ($modeLabel)"
                            }
                        )
                    )
                    RadarAppState.appendLog("V1 MODE", "$modelName analyzer mode -> $modeLabel (sent=$sent)")
                } else {
                    when (cmd) {
                        DetectorCommand.Mute -> {
                            telemetryCoordinator.sessionManager.updateActiveSessionMuteState(true)
                            val quietRideMuted = isPriorityAlertQuietRideMuted()
                            if (quietRideMuted) {
                                RadarAppState.dispatch(RadarCommand.SilenceAudio)
                                RadarAppState.appendLog(
                                    "R8 CMD",
                                    "App audio silenced • skipped BTreqMUTE:1 (Quiet-Ride field[7]==6 active)"
                                )
                                return true
                            }
                            if (isHardwareDetectorMuted()) {
                                return true
                            }
                        }
                        DetectorCommand.Unmute -> {
                            openUnmuteHardwareGraceWindow()
                            telemetryCoordinator.sessionManager.updateActiveSessionMuteState(false)
                        }
                        is DetectorCommand.AddMuteMemory -> {
                            val activeBand = RadarAppState.activeRadarAlert.value?.band
                            val isProtectedActive = activeBand != null &&
                                AutoMuteIntelligenceEngine.isRadarBandProtected(activeBand)
                            val isProtectedCmd = AutoMuteIntelligenceEngine.isRadarBandProtected(cmd.band)
                            val isEligibleCmd = AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(cmd.band)
                            val validFreq = isValidFrequencyGhzForBand(cmd.band, cmd.frequencyGhz)
                            if (isProtectedActive || isProtectedCmd || !isEligibleCmd || !validFreq) {
                                return true
                            }
                        }
                        is DetectorCommand.RemoveMuteMemory -> {
                            val isProtectedCmd = AutoMuteIntelligenceEngine.isRadarBandProtected(cmd.band)
                            val isEligibleCmd = AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(cmd.band)
                            val validFreq = isValidFrequencyGhzForBand(cmd.band, cmd.frequencyGhz)
                            if (isProtectedCmd || !isEligibleCmd || !validFreq) {
                                return true
                            }
                        }
                        DetectorCommand.DisarmLaserJammer -> {
                            val connected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
                            val modelName = activeAdapter.capabilities.modelName
                            val sent = dispatchLaserJammerDisarm()
                            if (connected) {
                                RadarAppState.publishR8CommandFeedback(
                                    R8CommandFeedback(
                                        command = "JAMMER DISARM",
                                        deliveredToHardware = sent,
                                        message = if (sent) {
                                            "Laser jammer disarmed (Receive-Only) on $modelName"
                                        } else {
                                            "$modelName jammer disarm BLE write failed"
                                        }
                                    )
                                )
                            }
                            return true
                        }
                        else -> Unit
                    }
                    telemetryCoordinator.sendDetectorCommand(cmd)
                }
                true
            }
            else -> false
        }
    }

    /**
     * Cleanly disconnects the active BLE detector and resets adapter listeners & heartbeat watchdogs.
     */
    fun disconnectDetector(teardownListeners: Boolean = false) {
        clearPostMuteTxSilenceHoldover()
        clearTransientHardwareMuteState()
        resetLaserJammerSessionState()
        clearUnidenLaserJammerCallbacks()
        bleManager.stopBleScan()
        v1Gen2Adapter.clearListeners()
        v1Gen2Adapter.disconnect()
        bleManager.unidenAdapter.clearListeners()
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
        bleManager.selectedAdapterTypeProvider = null
        bleManager.onExternalAdapterDeviceSelected = null
        bleManager.isExternalAdapterConnected = null
        bleManager.isExternalAdapterConnecting = null
        bleManager.unidenAdapter.onPairedEndpointDiscovered = null
        onLaserJammerStateChanged = null
        clearUnidenLaserJammerCallbacks()
        bleManager.stopBleScan()
        disconnectDetector(teardownListeners = true)
    }
}
