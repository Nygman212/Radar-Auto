package com.example.uniden

import android.content.Context
import com.example.state.AdapterType
import com.example.state.Bogey
import com.example.state.DetectorAdapterState
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.LaserJammerState
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarMuteReason
import com.example.state.UnidenAlert
import com.example.state.UnidenDetectorModel
import com.example.state.UnidenSensitivityMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Hardware adapter for the Uniden BLE radar detector lineup (`R4/R4w`, `R8/R8w`, `R9/R9w`).
 *
 * Responsibilities:
 * 1. Auto-detects the connected Uniden model from the BLE advertised peripheral name (`R4@*`,
 *    `R8@*`, `R9@*`, `R4w`, `R8w`, `R9w`) or persisted user model selection, configuring
 *    [DetectorCapabilities] automatically:
 *    - `R4 / R4w`: `modelName = "Uniden R4"`, `shortName = "R4"`, `supportsArrows = false`
 *      (forces `direction = RadarDirection.UNKNOWN` on all normalized bogeys).
 *    - `R8 / R8w`: `modelName = "Uniden R8"`, `shortName = "R8"`, `supportsArrows = true`.
 *    - `R9 / R9w`: `modelName = "Uniden R9"`, `shortName = "R9"`, `supportsArrows = true`
 *      (front/side/rear arrows + native radar/laser band telemetry).
 * 2. Normalizes incoming BLE packets into hardware-agnostic [Bogey] frames with integer
 *    [Bogey.frequencyMhz] (e.g. `34712` for `34.712 GHz`) and `1..8` signal strength.
 * 3. Preserves all Uniden R8 hooks: User Mark, Sensitivity Mode switching (Highway / Auto /
 *    City / Advanced), detector internal GPS speed/altitude for `SpeedSourceArbitrator`, and
 *    raw hex capture via [BlePacketLogger].
 */
class UnidenAdapter(
    private val context: Context? = null,
    scope: CoroutineScope? = null,
    initialModel: UnidenDetectorModel? = null,
    initialAdvertisedName: String? = null,
    private var activeProfileLabel: String = "Uniden B6xx",
    private val bleCommandTransport: ((frames: List<ByteArray>, label: String) -> Boolean)? = null,
    private val onConnectRequested: (() -> Unit)? = null,
    private val onDisconnectRequested: (() -> Unit)? = null,
    private val onLegacyAlertReceived: (UnidenAlert?) -> Unit = {},
    private val onMuteStateUpdated: (Boolean) -> Unit = {},
    private val onR8SpeedTelemetry: (Double?, Int?) -> Unit = { _, _ -> },
    private val onR8AltitudeTelemetry: (Double) -> Unit = {},
    private val onWatchdogStale: ((msSinceLastRawNotify: Long, msSinceLastParsedFrame: Long) -> Unit)? = null,
    watchdogTimeoutMs: Long = HEARTBEAT_WATCHDOG_TIMEOUT_MS,
    reconnectBackoffMs: Long = RECONNECT_BACKOFF_DELAY_MS,
    onPairedEndpointDiscovered: ((mac: String, uuid: String?) -> Unit)? = null
) : RadarDetectorAdapter(
    scope = scope,
    watchdogTimeoutMs = watchdogTimeoutMs,
    reconnectBackoffMs = reconnectBackoffMs
) {
    override val adapterType: AdapterType = AdapterType.UNIDEN

    @Volatile
    private var persistedModel: UnidenDetectorModel = initialModel
        ?: context?.let { DetectorAdapterPrefs.getPersistedUnidenModel(it) }
        ?: RadarAppState.settings.value.unidenDetectorModel

    @Volatile
    private var activeModel: UnidenDetectorModel = UnidenDetectorModel.detectFromAdvertisedName(
        advertisedName = initialAdvertisedName,
        persistedModel = persistedModel
    )

    @Volatile
    private var customCapabilitiesOverride: DetectorCapabilities? = null

    override val capabilities: DetectorCapabilities
        get() = customCapabilitiesOverride ?: activeModel.capabilities

    val detectedModel: UnidenDetectorModel
        get() = activeModel

    @Volatile
    var lastDetectorGpsSpeedMph: Double? = null
        private set

    @Volatile
    var lastDetectorSpeedLimitMph: Int? = null
        private set

    @Volatile
    var lastDetectorAltitudeMeters: Double? = null
        private set

    @Volatile
    var lastSensitivityMode: UnidenSensitivityMode = UnidenSensitivityMode.AUTO
        private set

    @Volatile
    var isMuted: Boolean = false
        private set

    @Volatile
    var lastHardwareMuteReason: RadarMuteReason? = null
        private set

    @Volatile
    var isDetectorGpsLocked: Boolean? = null
        private set

    private val _hardwareJammerMode = MutableStateFlow(LaserJammerState.NONE)
    val hardwareJammerMode: StateFlow<LaserJammerState> = _hardwareJammerMode.asStateFlow()

    /**
     * Callback invoked whenever `5987B4EF` (`RDrptMUTE` or `BTdnGDEND`) reports a laser jammer
     * mode change (`4=1` -> `RECEIVE_ONLY`) or RX-only physical button re-arm (`3=1`).
     */
    @Volatile
    var onLaserJammerModeReport: ((jammerMode: LaserJammerState?, isHardwareRearmed: Boolean) -> Unit)? = null

    /**
     * Optional callback invoked when [onAdvertisedDeviceName] observes a non-blank Uniden MAC so
     * [RadarAdapterCoordinator] can persist the Uniden service/characteristic UUID without
     * overwriting [AdapterType.AUTO].
     */
    @Volatile
    var onPairedEndpointDiscovered: ((mac: String, uuid: String?) -> Unit)? = onPairedEndpointDiscovered

    private val gpsColdLockFilter = UnidenPacketParser.R8wGpsColdLockFilter()

    private val _commandHistory = CopyOnWriteArrayList<DetectorCommand>()
    val commandHistory: List<DetectorCommand> get() = _commandHistory

    private val _transmittedFramesHistory = CopyOnWriteArrayList<ByteArray>()
    val transmittedFramesHistory: List<ByteArray> get() = _transmittedFramesHistory

    init {
        RadarAppState.updateActiveDetectorCapabilities(capabilities)
    }

    /**
     * Auto-detects the connected Uniden model (`R4/R4w`, `R8/R8w`, `R9/R9w`) from the BLE
     * advertised name (`R4@*`, `R8@*`, `R9@*`) or falls back to the persisted model selection.
     */
    fun onAdvertisedDeviceName(
        advertisedName: String?,
        macAddress: String? = null,
        serviceOrCharUuid: String? = null
    ): DetectorCapabilities {
        val detected = UnidenDetectorModel.detectFromAdvertisedName(
            advertisedName = advertisedName,
            persistedModel = persistedModel
        )
        activeModel = detected
        customCapabilitiesOverride = null
        val cleanMac = macAddress?.trim().orEmpty()
        val resolvedUnidenUuid = serviceOrCharUuid?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals(V1Gen2Adapter.ESP_SERVICE_UUID.toString(), ignoreCase = true) }
            ?: UnidenPacketParser.R8W_SERVICE_UUID.toString()
        context?.let { ctx ->
            DetectorAdapterPrefs.setPersistedUnidenModel(ctx, detected)
            if (cleanMac.isNotEmpty()) {
                DetectorAdapterPrefs.saveLastPairedBleEndpoint(
                    context = ctx,
                    macAddress = cleanMac,
                    serviceOrCharUuid = resolvedUnidenUuid,
                    adapterType = null
                )
            }
        }
        if (cleanMac.isNotEmpty()) {
            onPairedEndpointDiscovered?.invoke(cleanMac, resolvedUnidenUuid)
        }
        val caps = capabilities
        RadarAppState.updateActiveDetectorCapabilities(caps)
        return caps
    }

    /**
     * Updates the persisted user model selection (`R4`, `R8`, `R9`) and re-normalizes any active
     * bogeys against the updated [DetectorCapabilities].
     */
    fun setUserSelectedModel(model: UnidenDetectorModel): DetectorCapabilities {
        persistedModel = model
        activeModel = model
        customCapabilitiesOverride = null
        context?.let { DetectorAdapterPrefs.setPersistedUnidenModel(it, model) }
        val caps = capabilities
        RadarAppState.updateActiveDetectorCapabilities(caps)
        if (activeBogeys.isNotEmpty()) {
            publishBogeyFrame(normalizeBogeysForCapabilities(activeBogeys))
        }
        return caps
    }

    /**
     * Allows unit tests to verify arbitrary capability combinations (e.g. `supportsRemoteMute = false`
     * or `supportsUserMark = false`) on command dispatch and bogey normalization.
     */
    fun overrideCapabilitiesForTest(override: DetectorCapabilities?) {
        customCapabilitiesOverride = override
        RadarAppState.updateActiveDetectorCapabilities(capabilities)
        if (activeBogeys.isNotEmpty()) {
            publishBogeyFrame(normalizeBogeysForCapabilities(activeBogeys))
        }
    }

    fun setGattProfileLabel(profileLabel: String) {
        activeProfileLabel = profileLabel
    }

    override fun connect() {
        transitionToState(DetectorAdapterState.RECONNECTING)
        onConnectRequested?.invoke()
    }

    override fun disconnect() {
        clearDetectorSessionStates()
        transitionToState(DetectorAdapterState.DISCONNECTED)
        onLegacyAlertReceived(null)
        onDisconnectRequested?.invoke()
    }

    fun onGattConnected(
        deviceName: String?,
        deviceAddress: String? = null,
        characteristicUuid: String? = null
    ) {
        onAdvertisedDeviceName(
            advertisedName = deviceName,
            macAddress = deviceAddress,
            serviceOrCharUuid = characteristicUuid
        )
        recordValidHeartbeat(currentClockMs())
    }

    fun onGattDisconnected(unexpected: Boolean = false) {
        clearDetectorSessionStates()
        if (unexpected && state == DetectorAdapterState.CONNECTED) {
            publishBogeyFrame(emptyList())
            onLegacyAlertReceived(null)
            transitionToState(DetectorAdapterState.RECONNECTING)
        } else {
            transitionToState(DetectorAdapterState.DISCONNECTED)
            onLegacyAlertReceived(null)
        }
    }

    private fun clearDetectorSessionStates() {
        gpsColdLockFilter.reset()
        lastHardwareMuteReason = null
        isDetectorGpsLocked = null
        _hardwareJammerMode.value = LaserJammerState.NONE
        RadarAppState.updateDetectorHardwareMuteReason(null)
        RadarAppState.updateDetectorGpsPois(emptyList())
        RadarAppState.updateDetectorGpsLocked(null)
    }

    fun onRawGattNotificationReceived(nowMs: Long = currentClockMs()) {
        recordRawGattActivity(nowMs)
    }

    fun onExternalValidHeartbeat(nowMs: Long = currentClockMs()) {
        recordValidHeartbeat(nowMs)
    }

    /**
     * Synchronizes live hardware mute state from structured `5987B4EF` `RDrptMUTE:*` / `BTdnGDEND:*`
     * confirmations.
     */
    fun onHardwareMuteReport(muted: Boolean) {
        isMuted = muted
        if (!muted) {
            lastHardwareMuteReason = null
            RadarAppState.updateDetectorHardwareMuteReason(null)
        } else if (lastHardwareMuteReason == null) {
            lastHardwareMuteReason = RadarMuteReason.DETECTOR_MUTED
            RadarAppState.updateDetectorHardwareMuteReason(RadarMuteReason.DETECTOR_MUTED)
        }
        onMuteStateUpdated(muted)
    }

    /**
     * Synchronizes tracked laser jammer mode from `5987B4EF` reports (`4=1` -> `RECEIVE_ONLY`,
     * or RX-only physical button `3=1` re-arm -> clears back to `NONE`) and notifies
     * [onLaserJammerModeReport].
     */
    fun onHardwareLaserJammerModeReport(
        jammerMode: LaserJammerState?,
        isHardwareRearmed: Boolean
    ) {
        if (jammerMode != null) {
            _hardwareJammerMode.value = jammerMode
        } else if (isHardwareRearmed) {
            _hardwareJammerMode.value = LaserJammerState.NONE
        }
        onLaserJammerModeReport?.invoke(jammerMode, isHardwareRearmed)
    }

    override fun onWatchdogStaleTriggered(
        msSinceLastRawNotify: Long,
        msSinceLastParsedFrame: Long
    ) {
        if (onWatchdogStale != null) {
            onWatchdogStale.invoke(msSinceLastRawNotify, msSinceLastParsedFrame)
        } else {
            val parsedLabel = if (msSinceLastParsedFrame >= 0L) "${msSinceLastParsedFrame}ms" else "never"
            BlePacketLogger.logDiagnosticEvent(
                eventType = "WATCHDOG_STALE_TRIGGERED",
                detail = "sinceLastRawNotify=${msSinceLastRawNotify}ms, sinceLastParsedFrame=$parsedLabel, timeout=${watchdogTimeoutMs}ms",
                characteristicLabel = "WDOG",
                flushImmediately = true
            )
        }
    }

    override fun onWatchdogReconnectTriggered() {
        BlePacketLogger.logDiagnosticEvent(
            eventType = "WATCHDOG_RECONNECT_TRIGGERED",
            detail = "Stale watchdog backoff (${reconnectBackoffMs}ms) elapsed — triggering reconnect",
            characteristicLabel = "WDOG",
            flushImmediately = true
        )
        onLegacyAlertReceived(null)
        onConnectRequested?.invoke()
    }

    /**
     * Executes supported [DetectorCommand]s (`Mute`, `Unmute`, `AddMuteMemory`, `RemoveMuteMemory`,
     * one-way `DisarmLaserJammer`, `UserMark`, `SetSensitivityMode(Highway / Auto / City / Advanced)`)
     * and cleanly no-ops commands not supported by the active [DetectorCapabilities], permanently
     * protected bands (`Ka`/`Laser`/`POP`), Quiet-Ride-muted alerts, or deferred R8w writes.
     */
    override fun sendCommand(cmd: DetectorCommand): Boolean {
        val caps = capabilities
        return when (cmd) {
            DetectorCommand.Mute -> {
                if (!caps.supportsRemoteMute) return false
                if (isActivePriorityQuietRideMuted()) {
                    RadarAppState.appendLog(
                        "R8 CMD",
                        "MUTE TX suppressed (priority alert already Quiet-Ride muted; avoiding BTdnGDEND:1=0)"
                    )
                    return false
                }
                _commandHistory.add(cmd)
                isMuted = true
                onMuteStateUpdated(true)
                val frames = UnidenPacketParser.buildMuteCommandsForProfile(activeProfileLabel)
                dispatchCommandFrames(frames, "MUTE")
            }
            DetectorCommand.Unmute -> {
                if (!caps.supportsRemoteMute) return false
                _commandHistory.add(cmd)
                isMuted = false
                onMuteStateUpdated(false)
                val frames = UnidenPacketParser.buildUnmuteCommandsForProfile(activeProfileLabel)
                dispatchCommandFrames(frames, "UNMUTE")
            }
            is DetectorCommand.AddMuteMemory -> {
                if (!caps.supportsRemoteMute) return false
                if (isBandProtectedFromMuteMemory(cmd.band)) return false
                val frames = UnidenPacketParser.buildAddMuteMemoryCommandsForProfile(
                    activeProfileLabel,
                    cmd.frequencyGhz,
                    cmd.band
                )
                if (frames.isEmpty()) return false
                _commandHistory.add(cmd)
                val freqLabel = formatMmemFrequencyLabel(cmd.frequencyGhz, cmd.band)
                dispatchCommandFrames(frames, "MMEM_$freqLabel")
            }
            is DetectorCommand.RemoveMuteMemory -> {
                if (!caps.supportsRemoteMute) return false
                if (isBandProtectedFromMuteMemory(cmd.band)) return false
                val frames = UnidenPacketParser.buildRemoveMuteMemoryCommandsForProfile(
                    activeProfileLabel,
                    cmd.frequencyGhz,
                    cmd.band
                )
                if (frames.isEmpty()) return false
                _commandHistory.add(cmd)
                val freqLabel = formatMmemFrequencyLabel(cmd.frequencyGhz, cmd.band)
                dispatchCommandFrames(frames, "MMEM_UNLOCK_$freqLabel")
            }
            DetectorCommand.DisarmLaserJammer -> {
                if (!caps.supportsRemoteMute) return false
                _commandHistory.add(cmd)
                val frames = UnidenPacketParser.buildJammerDisarmCommandsForProfile(activeProfileLabel)
                dispatchCommandFrames(frames, "JAMMER_DISARM")
            }
            DetectorCommand.UserMark -> {
                if (!caps.supportsUserMark) return false
                _commandHistory.add(cmd)
                val frames = UnidenPacketParser.buildUserMarkCommandsForProfile(activeProfileLabel)
                dispatchCommandFrames(frames, "USER_MARK")
            }
            is DetectorCommand.SetSensitivityMode -> {
                _commandHistory.add(cmd)
                lastSensitivityMode = cmd.mode
                val frames = UnidenPacketParser.buildModeCommandsForProfile(activeProfileLabel, cmd.mode)
                dispatchCommandFrames(frames, "MODE_${cmd.mode.shortCode}")
            }
            is DetectorCommand.V1AnalyzerMode -> false
        }
    }

    private fun isBandProtectedFromMuteMemory(band: RadarBand): Boolean =
        band == RadarBand.KA || band == RadarBand.LASER || band == RadarBand.POP

    private fun formatMmemFrequencyLabel(frequencyGhz: Double, band: RadarBand): String {
        val encodedMhz = UnidenPacketParser.encodeMmemFrequencyMhz(frequencyGhz, band) ?: return "INVALID"
        return encodedMhz.toString()
    }

    private fun isQuietRideMutedBogey(bogey: Bogey): Boolean =
        bogey.band != RadarBand.LASER && bogey.hardwareMuteCode == 6

    private fun isActivePriorityQuietRideMuted(bogeys: List<Bogey> = activeBogeys): Boolean {
        val valid = bogeys.filterNot { it.isJunked }
        if (valid.isEmpty()) return false
        if (valid.all { isQuietRideMutedBogey(it) }) return true
        val priorityIndex = selectPriorityBogeyIndex(valid)
        val priorityBogey = valid.getOrNull(priorityIndex) ?: return false
        if (!isQuietRideMutedBogey(priorityBogey)) return false
        val priorityRank = bandMutePriorityRank(priorityBogey.band)
        val hasConflictingUnmutedThreat = valid.any { bogey ->
            !bogey.isMuted &&
                !isQuietRideMutedBogey(bogey) &&
                bandMutePriorityRank(bogey.band) >= priorityRank
        }
        return !hasConflictingUnmutedThreat
    }

    private fun dispatchCommandFrames(frames: List<ByteArray>, label: String): Boolean {
        if (frames.isEmpty()) {
            if (UnidenPacketParser.isR8wNativeProfile(activeProfileLabel)) {
                if (label == "USER_MARK") {
                    RadarAppState.appendLog(
                        "R8 CMD",
                        "$label TX suppressed on R8w 2C86686A (deferred pending HCI snoop; avoiding RDrespNAK)"
                    )
                    return false
                }
                if (!UnidenPacketParser.UNIDEN_R8W_EXPERIMENTAL_TX_ENABLED) {
                    RadarAppState.appendLog(
                        "R8 CMD",
                        "$label TX skipped on 2C86686A (UNIDEN_R8W_EXPERIMENTAL_TX_ENABLED=false; local state updated)"
                    )
                    return true
                }
            }
            return false
        }
        _transmittedFramesHistory.addAll(frames)
        val transport = bleCommandTransport
        if (transport != null) {
            return transport(frames, label)
        }
        // Headless mode: log TX frames to BlePacketLogger for inspection
        frames.forEach { frame ->
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.TX_WRITE,
                characteristicUuid = UnidenPacketParser.COMMAND_CHAR_UUID,
                bytes = frame,
                parseSummary = "CMD $label (${capabilities.shortName} headless)",
                isParserMatch = true
            )
        }
        return true
    }

    override fun validateFrameChecksum(bytes: ByteArray): Boolean {
        return UnidenPacketParser.validateUnidenFrame(bytes)
    }

    /**
     * Processes a BLE notification frame from a live GATT characteristic or test replay.
     */
    fun onBleNotification(
        characteristicUuid: UUID?,
        bytes: ByteArray,
        nowMs: Long = currentClockMs()
    ): Boolean {
        if (bytes.isNotEmpty()) {
            recordRawGattActivity(nowMs)
        }
        if (UnidenPacketParser.isKnownR8wSecondaryNonAlertFrame(characteristicUuid, bytes.size)) {
            if (BlePacketLogger.isVerboseRawBleDebugEnabled()) {
                val summary = if (UnidenPacketParser.isR8wRawStatusDumpCharacteristic(characteristicUuid)) {
                    "${capabilities.shortName} Raw Status Dump (${bytes.size}B)"
                } else {
                    "${capabilities.shortName} Secondary Frame (${bytes.size}B — non-alert)"
                }
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_NOTIFY,
                    characteristicUuid = characteristicUuid,
                    bytes = bytes,
                    parseSummary = summary,
                    isParserMatch = true
                )
            }
            return true
        }
        if (UnidenPacketParser.isR8wPoiStatusCharacteristic(characteristicUuid)) {
            recordValidHeartbeat(nowMs)
            handlePoiStatusNotification(characteristicUuid, bytes)
            return true
        }
        if (UnidenPacketParser.isR8wTelemetryCharacteristic(characteristicUuid)) {
            recordValidHeartbeat(nowMs)
            handleTelemetryHeartbeatNotification(characteristicUuid, bytes, nowMs)
            return true
        }
        return ingestRawPacket(
            bytes = bytes,
            characteristicUuid = characteristicUuid,
            nowMs = nowMs
        )
    }

    private fun handlePoiStatusNotification(characteristicUuid: UUID?, bytes: ByteArray) {
        val caps = capabilities
        val pois = UnidenPacketParser.parseDetectorGpsPois(bytes)
        RadarAppState.updateDetectorGpsPois(pois)
        val speedTelemetry = if (pois.isEmpty() && caps.supportsDetectorGps) {
            UnidenPacketParser.parseSpeedAndLimitTelemetry(bytes)
        } else {
            null
        }
        if (speedTelemetry != null) {
            recordDetectorGpsTelemetry(speedTelemetry)
        }
        val poiNote = if (pois.isNotEmpty()) {
            " • ${pois.size} POI(${pois.joinToString(",") { it.type.name }})"
        } else if (bytes.size <= 2 || (bytes.size >= 2 && bytes[0] == 0x00.toByte() && bytes[1] == 0x00.toByte())) {
            " • POI Clear"
        } else {
            ""
        }
        val telemNote = speedTelemetry?.let {
            val sp = it.speedMph?.let { s -> "${s.toInt()}mph" } ?: "--"
            val lim = it.speedLimitMph?.let { l -> "lim $l" } ?: "lim --"
            " • $sp / $lim"
        }.orEmpty()
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = characteristicUuid,
            bytes = bytes,
            parseSummary = "${caps.shortName} POI/Status (${bytes.size}B$poiNote$telemNote): ${BlePacketLogger.formatHex(bytes)}",
            isParserMatch = true
        )
        RadarAppState.recordTelemetryPacket(isAlert = false)
    }

    private fun handleTelemetryHeartbeatNotification(
        characteristicUuid: UUID?,
        bytes: ByteArray,
        nowMs: Long
    ) {
        val rawTelem = UnidenPacketParser.parseR8wTelemetryHeartbeat(bytes)
        if (rawTelem != null) {
            val filtered = gpsColdLockFilter.filter(rawTelem, nowMs)
            val telem = filtered.heartbeat
            isDetectorGpsLocked = telem.isGpsLocked
            RadarAppState.updateDetectorGpsLocked(telem.isGpsLocked)
            if (capabilities.supportsDetectorGps) {
                if (telem.speedMph != null) {
                    lastDetectorGpsSpeedMph = telem.speedMph
                    onR8SpeedTelemetry(telem.speedMph, null)
                }
                if (telem.altitudeMeters != null) {
                    lastDetectorAltitudeMeters = telem.altitudeMeters
                    onR8AltitudeTelemetry(telem.altitudeMeters)
                }
            }
            val clampNote = buildList {
                if (filtered.speedClamped) add("spd-clamped")
                if (filtered.altitudeClamped) add("alt-clamped")
            }.joinToString(",").takeIf { it.isNotEmpty() }?.let { " [$it]" }.orEmpty()
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = characteristicUuid,
                bytes = bytes,
                parseSummary = "${capabilities.shortName} Telemetry: ${telem.summary}$clampNote",
                isParserMatch = true
            )
        } else {
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = characteristicUuid,
                bytes = bytes,
                parseSummary = "${capabilities.shortName} Telemetry (${bytes.size}B)",
                isParserMatch = true
            )
        }
        RadarAppState.recordTelemetryPacket(isAlert = false)
    }

    override fun onMalformedPacketDropped(
        bytes: ByteArray,
        characteristicUuid: UUID?
    ) {
        if (UnidenPacketParser.isKnownR8wSecondaryNonAlertFrame(characteristicUuid, bytes.size) &&
            !BlePacketLogger.isVerboseRawBleDebugEnabled()
        ) {
            return
        }
        super.onMalformedPacketDropped(bytes, characteristicUuid)
    }

    override fun parseValidatedPacket(
        bytes: ByteArray,
        characteristicUuid: UUID?
    ): List<Bogey>? {
        val caps = capabilities

        // 0. Uniden command acknowledgments / reports (5987B4EF: RDrespACK, RDrespNAK,
        //    RDrptMUTE / BTdnGDEND, RDrptMMEM / BTdnSDEND, RDrptSETC)
        if (UnidenPacketParser.isR8wCommandRespCharacteristic(characteristicUuid) ||
            UnidenPacketParser.isR8wCommandResponseFrame(bytes)
        ) {
            val resp = UnidenPacketParser.parseCommandResponse(bytes)
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = characteristicUuid,
                bytes = bytes,
                parseSummary = "CMD_RESP [${resp.statusLabel}]: ${resp.rawText}",
                isParserMatch = resp.isRecognized
            )
            if (resp.isMuteRefused) {
                RadarAppState.appendLog(
                    "R8 CMD_RESP",
                    "${resp.rawText} (${resp.statusLabel} — Quiet-Ride mute refusal ignored)"
                )
            } else if (!resp.isSettingsReport &&
                resp.isMuteReport &&
                resp.jammerModeReport == null &&
                !resp.isHardwareJammerRearmed &&
                resp.reportedMuted != null
            ) {
                onHardwareMuteReport(resp.reportedMuted)
            }
            if (!resp.isSettingsReport && (resp.jammerModeReport != null || resp.isHardwareJammerRearmed)) {
                onHardwareLaserJammerModeReport(resp.jammerModeReport, resp.isHardwareJammerRearmed)
            }
            RadarAppState.recordTelemetryPacket(isAlert = false)
            return null
        }

        // 1. Companion R8w/R4w/R9w GPS & POI status characteristic (15005991)
        if (UnidenPacketParser.isR8wPoiStatusCharacteristic(characteristicUuid)) {
            handlePoiStatusNotification(characteristicUuid, bytes)
            return null
        }

        // 2. Inline GPS speed / limit / altitude telemetry (e.g. `SPD=62,LIM=55` or `GPS,62,55`)
        if (caps.supportsDetectorGps) {
            UnidenPacketParser.parseSpeedAndLimitTelemetry(bytes)?.let { speedTelemetry ->
                recordDetectorGpsTelemetry(speedTelemetry)
                val isAlertCsv = UnidenPacketParser.looksLikeAsciiCsvFrame(bytes) &&
                    String(bytes, Charsets.US_ASCII).trim().let { txt ->
                        txt.contains('&') ||
                            txt.startsWith("0,") ||
                            txt.startsWith("1,") ||
                            txt.startsWith("2,") ||
                            txt.startsWith("3,") ||
                            txt.startsWith("4,")
                    }
                val hasBinaryHeader = bytes.size >= 2 &&
                    bytes[0] == 0xAA.toByte() &&
                    bytes[1] == 0x55.toByte()
                if (!isAlertCsv && !hasBinaryHeader) {
                    BlePacketLogger.logPacket(
                        direction = BlePacketDirection.RX_NOTIFY,
                        characteristicUuid = characteristicUuid,
                        bytes = bytes,
                        parseSummary = "${caps.shortName} GPS Telemetry (${bytes.size}B)",
                        isParserMatch = true
                    )
                    RadarAppState.recordTelemetryPacket(isAlert = false)
                    return null
                }
            }
        }

        // 3. Parse alert or heartbeat packet and normalize bogey frame
        val isAsciiCsv = UnidenPacketParser.looksLikeAsciiCsvFrame(bytes)
        return when (val parsed = UnidenPacketParser.parseAlertPacket(bytes)) {
            is UnidenPacketParser.ParsedR8Packet.Alert -> {
                val rawAlerts = parsed.allAlerts.ifEmpty { listOf(parsed.alert) }
                val rawAlert = rawAlerts.first()
                val protoTag = if (isAsciiCsv) "${caps.shortName} CSV" else "${caps.shortName} Bin"
                val seenIds = HashSet<String>(rawAlerts.size)
                val normalizedBogeys = ArrayList<Bogey>(rawAlerts.size)
                val adjustedAlerts = ArrayList<UnidenAlert>(rawAlerts.size)
                val normalizedRawStrengths = ArrayList<Int?>(rawAlerts.size)

                rawAlerts.forEachIndexed { idx, slotAlert ->
                    if (slotAlert.band == RadarBand.UNKNOWN) return@forEachIndexed
                    val slotMeta = parsed.allSlotMetadata.getOrNull(idx)
                        ?: if (idx == 0) {
                            UnidenPacketParser.ParsedSlotMetadata(
                                hardwareMuteCode = parsed.hardwareMuteCode,
                                laserJammerConnected = parsed.laserJammerConnected,
                                laserJammerState = parsed.laserJammerState,
                                laserGunIdCode = parsed.laserGunIdCode,
                                laserGunName = parsed.laserGunName
                            )
                        } else {
                            UnidenPacketParser.ParsedSlotMetadata()
                        }
                    // Preserve R9W LASER directional arrows (`F`/`R`) when `caps.supportsArrows` is
                    // true, while R4/R8/R8W LASER slots (`field[6] == "0"`) naturally parse as
                    // `RadarDirection.UNKNOWN`, and never suppress `laserJammerConnected`,
                    // `laserJammerState`, `laserGunIdCode`, or `laserGunName`.
                    val normalizedDirection = if (caps.supportsArrows) {
                        slotAlert.direction
                    } else {
                        RadarDirection.UNKNOWN
                    }
                    val normalizedFreqMhz = if (caps.supportsFrequency && slotAlert.band != RadarBand.LASER) {
                        slotAlert.frequencyMhz
                            ?: (if (idx == 0) parsed.frequencyMhz else null)
                            ?: Bogey.normalizeGhzToMhz(slotAlert.frequencyGhz)
                    } else {
                        null
                    }
                    val normalizedStrength = if (slotAlert.band == RadarBand.LASER) {
                        8
                    } else {
                        slotAlert.signalBars.coerceIn(1, 8)
                    }
                    val idQualifier = normalizedFreqMhz?.toString()
                        ?: slotMeta.laserGunIdCode?.let { "g$it" }
                        ?: "any"
                    val baseId = "${caps.shortName.lowercase(Locale.US)}_${slotAlert.band.name}_${idQualifier}_${normalizedDirection.name}"
                    val bogeyId = if (seenIds.add(baseId)) baseId else "${baseId}_s${idx + 1}".also { seenIds.add(it) }
                    val isLaserQuietRide = slotAlert.band == RadarBand.LASER && slotMeta.hardwareMuteCode == 6
                    val normalizedMuted = if (isLaserQuietRide) false else slotAlert.isMuted
                    val normalizedHardwareMuteCode = if (isLaserQuietRide) null else slotMeta.hardwareMuteCode
                    val normalizedHardwareMuteReason = if (isLaserQuietRide) null else slotAlert.hardwareMuteReason
                    val normalizedBogey = Bogey(
                        id = bogeyId,
                        band = slotAlert.band,
                        frequencyMhz = normalizedFreqMhz,
                        signalStrength = normalizedStrength,
                        direction = normalizedDirection,
                        isPriority = false,
                        isMuted = normalizedMuted,
                        isJunked = false,
                        hardwareMuteCode = normalizedHardwareMuteCode,
                        laserJammerConnected = slotMeta.laserJammerConnected,
                        laserJammerState = slotMeta.laserJammerState,
                        laserGunIdCode = slotMeta.laserGunIdCode,
                        laserGunName = slotMeta.laserGunName
                    )
                    normalizedBogeys.add(normalizedBogey)
                    normalizedRawStrengths.add(parsed.allRawStrengths.getOrNull(idx))
                    adjustedAlerts.add(
                        slotAlert.copy(
                            frequencyGhz = normalizedBogey.frequencyGhz,
                            signalBars = normalizedStrength,
                            maxBars = 8,
                            direction = normalizedDirection,
                            isMuted = normalizedMuted,
                            frequencyMhz = normalizedFreqMhz,
                            hardwareMuteReason = normalizedHardwareMuteReason
                        )
                    )
                }

                val priorityIndex = selectPriorityBogeyIndex(normalizedBogeys)
                if (priorityIndex in normalizedBogeys.indices) {
                    normalizedBogeys[priorityIndex] = normalizedBogeys[priorityIndex].copy(isPriority = true)
                }
                val primaryAdjustedAlert: UnidenAlert? = adjustedAlerts.getOrNull(priorityIndex)

                val unknownBand = normalizedBogeys.isEmpty()
                val summary = if (unknownBand) {
                    "Unknown band byte | S${rawAlert.signalBars} (${bytes.size}B)"
                } else {
                    BlePacketLogger.formatMultiBogeySummary(
                        protoTag = protoTag,
                        bogeys = normalizedBogeys,
                        rawStrengths = normalizedRawStrengths
                    )
                }

                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_NOTIFY,
                    characteristicUuid = characteristicUuid,
                    bytes = bytes,
                    parseSummary = summary,
                    isParserMatch = !unknownBand
                )
                RadarAppState.recordTelemetryPacket(isAlert = !unknownBand)
                val hasMixedMuteStates = normalizedBogeys.size > 1 &&
                    normalizedBogeys.any { it.isMuted } &&
                    normalizedBogeys.any { !it.isMuted }
                if (hasMixedMuteStates) {
                    val highestPriorityBogey = normalizedBogeys.getOrNull(priorityIndex)
                    val priorityMuted = highestPriorityBogey?.isMuted ?: false
                    val resolvedMuteReason = if (priorityMuted) {
                        primaryAdjustedAlert?.hardwareMuteReason
                            ?: parsed.hardwareMuteReason
                            ?: RadarMuteReason.DETECTOR_MUTED
                    } else {
                        null
                    }
                    lastHardwareMuteReason = resolvedMuteReason
                    RadarAppState.updateDetectorHardwareMuteReason(resolvedMuteReason)
                    isMuted = priorityMuted
                    // Defer session r8Muted synchronization on mixed-mute multi-bogey frames until
                    // RadarAdapterCoordinator reconciles against the promoted priority alert.
                } else {
                    val resolvedPrimaryMuted = primaryAdjustedAlert?.isMuted ?: rawAlert.isMuted
                    val resolvedMuteReason = if (resolvedPrimaryMuted) {
                        primaryAdjustedAlert?.hardwareMuteReason
                            ?: parsed.hardwareMuteReason
                            ?: RadarMuteReason.DETECTOR_MUTED
                    } else {
                        null
                    }
                    lastHardwareMuteReason = resolvedMuteReason
                    RadarAppState.updateDetectorHardwareMuteReason(resolvedMuteReason)
                    isMuted = resolvedPrimaryMuted
                    onMuteStateUpdated(resolvedPrimaryMuted)
                }
                if (unknownBand) {
                    onLegacyAlertReceived(null)
                    emptyList()
                } else {
                    onLegacyAlertReceived(primaryAdjustedAlert)
                    normalizedBogeys
                }
            }
            is UnidenPacketParser.ParsedR8Packet.Heartbeat -> {
                if (parsed.isDecayingZeroBar) {
                    // Ignore 0-bar decaying bogey entries completely so fading slots never trigger
                    // new chimes, encounter splits, or mute resets right before Alert Clear.
                    BlePacketLogger.logPacket(
                        direction = BlePacketDirection.RX_NOTIFY,
                        characteristicUuid = characteristicUuid,
                        bytes = bytes,
                        parseSummary = parsed.rawSummary ?: "${caps.shortName} Decaying 0-bar slot ignored",
                        isParserMatch = true
                    )
                    RadarAppState.recordTelemetryPacket(isAlert = false)
                    return null
                }
                val hasAa55 = bytes.size >= 2 &&
                    bytes[0] == 0xAA.toByte() &&
                    bytes[1] == 0x55.toByte()
                val recognized = bytes.isNotEmpty() && (parsed.isAlertClear || hasAa55 || isAsciiCsv || bytes.size <= 5)
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_NOTIFY,
                    characteristicUuid = characteristicUuid,
                    bytes = bytes,
                    parseSummary = when {
                        bytes.isEmpty() -> "Empty frame (0B)"
                        parsed.isAlertClear -> "${caps.shortName} Alert Clear (0&0&0&0)"
                        isAsciiCsv -> parsed.rawSummary?.takeIf { it.startsWith("Truncated") || it.startsWith("Invalid") }
                            ?: "${caps.shortName} CSV Idle/Clear (muted=${parsed.isMuted})"
                        hasAa55 -> "Heartbeat 0xAA55 (muted=${parsed.isMuted})"
                        recognized -> "Status Heartbeat (muted=${parsed.isMuted})"
                        else -> "Unrecognized frame format (${bytes.size}B — missed by active parser)"
                    },
                    isParserMatch = recognized
                )
                RadarAppState.recordTelemetryPacket(isAlert = false)
                if (parsed.isAlertClear) {
                    lastHardwareMuteReason = null
                    RadarAppState.updateDetectorHardwareMuteReason(null)
                } else {
                    if (!parsed.isMuted) {
                        lastHardwareMuteReason = null
                        RadarAppState.updateDetectorHardwareMuteReason(null)
                    }
                    isMuted = parsed.isMuted
                    onMuteStateUpdated(parsed.isMuted)
                }
                onLegacyAlertReceived(null)
                emptyList()
            }
        }
    }

    private fun recordDetectorGpsTelemetry(telemetry: UnidenPacketParser.R8SpeedLimitTelemetry) {
        if (telemetry.speedMph != null) {
            lastDetectorGpsSpeedMph = telemetry.speedMph
        }
        if (telemetry.speedLimitMph != null) {
            lastDetectorSpeedLimitMph = telemetry.speedLimitMph
        }
        if (telemetry.speedMph != null || telemetry.speedLimitMph != null) {
            onR8SpeedTelemetry(telemetry.speedMph, telemetry.speedLimitMph)
        }
        if (telemetry.altitudeMeters != null) {
            lastDetectorAltitudeMeters = telemetry.altitudeMeters
            onR8AltitudeTelemetry(telemetry.altitudeMeters)
        }
    }

    private fun selectPriorityBogeyIndex(bogeys: List<Bogey>): Int {
        if (bogeys.size <= 1) return bogeys.indices.firstOrNull() ?: -1
        return bogeys.withIndex().maxWithOrNull(
            compareBy<IndexedValue<Bogey>> { !it.value.isMuted }
                .thenBy { bandMutePriorityRank(it.value.band) }
                .thenBy { it.value.signalStrength }
                .thenBy { -it.index }
        )?.index ?: 0
    }

    private fun hasConflictingUnmutedPriorityThreat(bogeys: List<Bogey>): Boolean {
        val valid = bogeys.filterNot { it.isJunked }
        if (valid.size < 2) return false
        if (!valid.any { it.isMuted } || !valid.any { !it.isMuted }) return false
        val priorityIndex = selectPriorityBogeyIndex(valid)
        return valid.getOrNull(priorityIndex)?.isMuted == false
    }

    private fun bandMutePriorityRank(band: RadarBand): Int = when (band) {
        RadarBand.LASER -> 6
        RadarBand.POP -> 5
        RadarBand.KA -> 4
        RadarBand.MRCD, RadarBand.GATSO -> 3
        RadarBand.K -> 2
        RadarBand.X -> 1
        RadarBand.UNKNOWN -> 0
    }
}
