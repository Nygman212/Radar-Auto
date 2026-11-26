package com.example.service

import android.content.Context
import android.location.Location
import com.example.audio.AlertAudioManager
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AlertEncounterTracker
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.lockout.LockoutEngine
import com.example.state.AlertEncounter
import com.example.state.BogeyTelemetryStatus
import com.example.state.GeoLockoutRule
import com.example.state.LowLevelAlertPolicy
import com.example.state.RadarAppState
import com.example.state.RadarAppState.R8CommandFeedback
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.ThreatBanner
import com.example.state.TrackedBogey
import com.example.state.UnidenAlert
import com.example.state.UnidenAutomationState
import com.example.state.UnidenSensitivityMode
import com.example.trip.TripSessionTracker
import com.example.uniden.BsmFilterAndModeController
import com.example.uniden.RadarSignalIntelligence
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Coordinates live Uniden R8 BLE telemetry:
 * - Auto-mute zone & saved GPS lockout suppression (Ka/Laser/MRCD/POP protected)
 * - K-band BSM false-alert filtering (increments counter only, no popup banner, never pollutes heatmaps)
 * - Band-distinct alert tones + concise TTS + bar-scaled Geiger ramp ticks
 * - Speed-based R8 sensitivity mode automation (City / Auto / Highway)
 * - Completed encounter aggregation
 */
/**
 * Tracks continuous per-encounter radar durations to enforce independent split-band
 * auto-mute delay timers (X & K vs. Ka, MRCD & Other; 0s = Off).
 * When a timer expires, app audio/Geiger ticks mute and a single R8 BLE mute command
 * is requested while the visual HUD threat banner stays active.
 */
class SplitBandAutoMuteTracker(
    private val rearmGapMs: Long = AlertAudioManager.RADAR_CLEAR_REARM_MS
) {
    data class Decision(
        val isMutedByTimer: Boolean,
        val shouldSendBleMute: Boolean,
        val delaySec: Int
    )

    private data class ActiveTimer(
        var startedAtMs: Long,
        var lastSeenMs: Long,
        var bleMuteDispatched: Boolean = false
    )

    private val activeTimers = HashMap<String, ActiveTimer>()

    fun evaluate(
        alert: UnidenAlert,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis()
    ): Decision {
        pruneExpired(nowMs)
        val delaySec = settings.autoMuteDelaySecondsForBand(alert.band)
        if (delaySec <= 0) {
            return Decision(isMutedByTimer = false, shouldSendBleMute = false, delaySec = 0)
        }
        val key = RadarSignalIntelligence.frequencyKey(alert.band, alert.frequencyGhz)
        val existing = activeTimers[key]
        val timer = if (existing == null || (nowMs - existing.lastSeenMs) >= rearmGapMs) {
            ActiveTimer(startedAtMs = nowMs, lastSeenMs = nowMs).also { activeTimers[key] = it }
        } else {
            existing.lastSeenMs = nowMs
            existing
        }
        val elapsedMs = (nowMs - timer.startedAtMs).coerceAtLeast(0L)
        if (elapsedMs >= delaySec * 1_000L) {
            val sendBle = !timer.bleMuteDispatched
            timer.bleMuteDispatched = true
            return Decision(isMutedByTimer = true, shouldSendBleMute = sendBle, delaySec = delaySec)
        }
        return Decision(isMutedByTimer = false, shouldSendBleMute = false, delaySec = delaySec)
    }

    fun pruneExpired(nowMs: Long = System.currentTimeMillis()) {
        val it = activeTimers.entries.iterator()
        while (it.hasNext()) {
            if ((nowMs - it.next().value.lastSeenMs) >= rearmGapMs) {
                it.remove()
            }
        }
    }

    fun reset() {
        activeTimers.clear()
    }
}

class UnidenTelemetryCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val bleManager: UnidenR8BleManager,
    private val audioManager: AlertAudioManager,
    private val tripTracker: TripSessionTracker
) {
    private val controller = BsmFilterAndModeController().apply {
        val existingMode = RadarAppState.unidenAutomation.value.activeMode
        if (existingMode != UnidenSensitivityMode.AUTO) {
            forceSetMode(existingMode)
        }
    }
    private val splitAutoMuteTracker = SplitBandAutoMuteTracker()
    private val encounterTracker = AlertEncounterTracker()
    private val recentBogeyWindow = ArrayDeque<UnidenAlert>()
    private var lastAutoLockoutMuteAtMs: Long = 0L
    private var lastGpsLossMuteTxAtMs: Long = 0L
    private var lastAutoThreatSummaryMs: Long = 0L
    private var lastLoggedBsmCount: Int = 0
    private var encounterFlushJob: Job? = null

    fun handleAlert(
        alert: UnidenAlert?,
        cachedAutoMuteZones: List<AutoMuteZoneEntity>,
        cachedLockoutRules: List<GeoLockoutRule> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        onCompletedEncounter: (AlertEncounter) -> Unit
    ) {
        val loc = RadarAppState.currentLocation.value
        val speedMph = RadarAppState.currentSpeedMph.value
        val speedLimit = RadarAppState.speedLimitMph.value
        val roadName = RadarAppState.navStepPreview.value?.roadName.orEmpty()
        val settings = RadarAppState.settings.value

        RadarAppState.enforceMuteExpirations(nowMs)

        // 0. GPS-Loss Dead Zone / Parking Garage Mute (silences ALL radar bands until GPS lock recovers)
        if (alert != null && RadarAppState.isGpsLossRadarMuteActive()) {
            val zoneLabel = RadarAppState.gpsLossMuteState.value.matchedZoneLabel ?: "GPS Dead Zone"
            if (!alert.isMuted && (nowMs - lastGpsLossMuteTxAtMs) > 10_000L) {
                lastGpsLossMuteTxAtMs = nowMs
                bleManager.sendMuteCommand()
                RadarAppState.appendLog(
                    "GPS-LOSS MUTE",
                    "Muted ${alert.band.displayName} in $zoneLabel until GPS lock recovers"
                )
            }
            if (RadarAppState.activeRadarAlert.value != null) {
                RadarAppState.updateActiveRadarAlert(null)
            }
            return
        }

        // 1. K-Band Moving Blind Spot Monitor (BSM) Classifier (never suppresses Ka/Laser/MRCD/POP)
        val bsmEval = if (alert != null) {
            controller.evaluateBsm(
                alert = alert,
                location = loc,
                speedMph = speedMph,
                settings = settings,
                sabreAlerts = RadarAppState.rawSabreAlerts.value,
                nowMs = nowMs
            )
        } else {
            null
        }

        // BSM-filtered K-band hit: drop any active K-band encounter so it is NEVER logged to the heatmap
        if (bsmEval?.isLikelyBsm == true && alert != null) {
            encounterTracker.markActiveSessionAsBsm(RadarBand.K)
            publishAutomationState()
            RadarAppState.upsertTrackedBogey(
                bogey = TrackedBogey(
                    key = RadarSignalIntelligence.frequencyKey(alert.band, alert.frequencyGhz),
                    alertId = alert.id,
                    band = alert.band,
                    frequencyGhz = alert.frequencyGhz,
                    direction = alert.direction,
                    signalBars = alert.signalBars,
                    maxBars = alert.maxBars,
                    status = BogeyTelemetryStatus.BSM,
                    detailLabel = bsmEval.matchedManufacturer?.displayName?.let { "$it BSM" } ?: "K-Band BSM",
                    lastSeenMs = nowMs
                ),
                nowMs = nowMs
            )
            if (controller.totalBsmFilteredCount != lastLoggedBsmCount) {
                lastLoggedBsmCount = controller.totalBsmFilteredCount
                RadarAppState.appendLog(
                    "BSM",
                    "Filtered moving K-band BSM (${bsmEval.reason ?: "24 GHz blind-spot sensor"})"
                )
            }
            if (RadarAppState.activeRadarAlert.value?.band == RadarBand.K) {
                RadarAppState.updateActiveRadarAlert(null)
            }
            return
        }

        // 2. Live Uniden R8 + WzSabre Police/Speed-Trap Cross-Correlation (0.5 mi, ±30° heading)
        val candidateSabreAlerts = RadarAppState.filteredSabreAlerts.value.ifEmpty {
            RadarAppState.rawSabreAlerts.value
        }
        val correlation = if (alert != null) {
            RadarSignalIntelligence.correlateWithSabrePolice(
                alert = alert,
                isLikelyBsm = false,
                carLocation = loc,
                aheadSabreAlerts = candidateSabreAlerts
            )
        } else {
            RadarSignalIntelligence.SabreCorrelationResult(isCorrelated = false)
        }
        val isCorrelatedThreat = correlation.isCorrelated
        val effectiveAlert = if (alert != null && isCorrelatedThreat) {
            alert.copy(isCorrelatedThreat = true)
        } else {
            alert
        }

        // 3. Geofenced Auto-Mute Zone suppression for K, X, and geofenced MRCD
        // (Ka/Laser/POP and R8+WzSabre correlated threats bypass soft geofenced auto-mute)
        if (effectiveAlert != null && settings.autoLockoutsEnabled && !isCorrelatedThreat) {
            val matchedZone = AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
                alert = effectiveAlert,
                location = loc,
                zones = cachedAutoMuteZones
            )
            if (matchedZone != null) {
                RadarAppState.upsertTrackedBogey(
                    bogey = TrackedBogey(
                        key = RadarSignalIntelligence.frequencyKey(effectiveAlert.band, effectiveAlert.frequencyGhz),
                        alertId = effectiveAlert.id,
                        band = effectiveAlert.band,
                        frequencyGhz = effectiveAlert.frequencyGhz,
                        direction = effectiveAlert.direction,
                        signalBars = effectiveAlert.signalBars,
                        maxBars = effectiveAlert.maxBars,
                        status = BogeyTelemetryStatus.LOCKED_OUT,
                        detailLabel = matchedZone.roadName.ifBlank { "Auto-Mute Zone" },
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs
                )
                if (!effectiveAlert.isMuted && (nowMs - lastAutoLockoutMuteAtMs) > 15_000L) {
                    lastAutoLockoutMuteAtMs = nowMs
                    RadarAppState.startAutoMuteHold(VoiceAlertPolicy.MAX_MUTE_DURATION_MS, nowMs)
                    bleManager.sendMuteCommand()
                    val dirNote = if (matchedZone.matchHeading && matchedZone.bearingDeg != null) {
                        " [${AutoMuteIntelligenceEngine.formatCardinalHeading(matchedZone.bearingDeg)} ±${matchedZone.headingToleranceDeg.toInt()}°]"
                    } else {
                        ""
                    }
                    RadarAppState.appendLog(
                        "AUTO-MUTE",
                        "Ignored ${effectiveAlert.band.displayName} in geofenced mute zone (${matchedZone.roadName.ifBlank { "Saved Zone" }}$dirNote)"
                    )
                }
                if (RadarAppState.activeRadarAlert.value != null) {
                    RadarAppState.updateActiveRadarAlert(null)
                }
                return
            }
        }

        // Record non-BSM packets into AlertEncounterTracker
        val weakThreshold = settings.heatmapWeakSignalThresholdTen
        encounterTracker.onAlertPacket(
            alert = effectiveAlert,
            location = loc,
            speedMph = speedMph,
            speedLimitMph = speedLimit,
            roadName = roadName,
            sabreAlerts = RadarAppState.rawSabreAlerts.value,
            nowMs = nowMs,
            weakSignalThresholdTen = weakThreshold
        )?.let(onCompletedEncounter)

        if (effectiveAlert == null) {
            splitAutoMuteTracker.pruneExpired(nowMs)
            RadarAppState.pruneTrackedBogeys(nowMs)
            if (encounterFlushJob?.isActive != true) {
                encounterFlushJob = scope.launch {
                    delay(2_500L)
                    encounterTracker.flushIfIdle(
                        weakSignalThresholdTen = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
                    )?.let(onCompletedEncounter)
                }
            }
            RadarAppState.updateActiveRadarAlert(null)
            return
        } else {
            encounterFlushJob?.cancel()
            encounterFlushJob = null
        }

        val instantMuteActive = RadarAppState.isInstantMuteActive(nowMs)
        val manualMuted = RadarAppState.isManualMuteActive(nowMs)
        val tapMuted = RadarAppState.isAlertMuted(effectiveAlert.id, nowMs)
        val isProtectedBand = AutoMuteIntelligenceEngine.isRadarBandProtected(effectiveAlert.band) || isCorrelatedThreat
        if ((effectiveAlert.isMuted || manualMuted || instantMuteActive || tapMuted) && !isProtectedBand) {
            RadarAppState.updateActiveRadarAlert(null)
            return
        }

        RadarAppState.updateActiveRadarAlert(effectiveAlert)

        val prevAlert = recentBogeyWindow.lastOrNull()
        val isIoJump = prevAlert != null &&
            prevAlert.band == effectiveAlert.band &&
            RadarSignalIntelligence.isInstantOnJump(prevAlert.signalBars, effectiveAlert.signalBars, nowMs - prevAlert.timestampMs)
        recentBogeyWindow.addLast(effectiveAlert)
        while (recentBogeyWindow.size > 24 || (recentBogeyWindow.isNotEmpty() && nowMs - recentBogeyWindow.first().timestampMs > 8_000L)) {
            recentBogeyWindow.removeFirst()
        }
        val bogeyCount = RadarSignalIntelligence.countActiveBogeys(recentBogeyWindow.toList(), nowMs)

        val overSpeedLimitOverride = VoiceAlertPolicy.isOverSpeedLimitThreshold(
            currentSpeedMph = speedMph,
            speedLimitMph = speedLimit,
            settings = settings
        )
        val suppression = if (isCorrelatedThreat) {
            LockoutEngine.AudioSuppressionDecision(shouldMuteAudio = false, matchedLockout = null, reason = null)
        } else {
            LockoutEngine.evaluateSuppression(
                alert = effectiveAlert,
                location = loc,
                speedMph = speedMph,
                speedLimitMph = speedLimit,
                settings = settings,
                lockouts = cachedLockoutRules
            )
        }
        val isInstantOn = isIoJump || effectiveAlert.band == RadarBand.POP
        val lowLevelSilentReason = if (isCorrelatedThreat || overSpeedLimitOverride) {
            null
        } else {
            LowLevelAlertPolicy.silentReasonForRadar(
                alert = effectiveAlert,
                settings = settings,
                isInstantOn = isInstantOn
            )
        }
        // Keep Rear Ka/Laser/MRCD/POP and correlated threats active; suppress Rear K/X chatter
        val rearChatterMuted = if (isCorrelatedThreat || overSpeedLimitOverride) false else VoiceAlertPolicy.shouldSuppressRearRadarVoice(effectiveAlert)
        val speedThresholdMuted = if (isCorrelatedThreat || overSpeedLimitOverride) {
            false
        } else {
            VoiceAlertPolicy.shouldSuppressVoiceForSpeed(
                currentSpeedMph = speedMph,
                speedLimitMph = speedLimit,
                settings = settings
            )
        }
        val underSpeedLimitMuted = if (overSpeedLimitOverride) {
            false
        } else {
            AlertAudioManager.shouldMuteAllAudioForSpeedLimit(
                settings = settings,
                currentSpeedMph = speedMph,
                speedLimitMph = speedLimit
            )
        }
        val preTimerMuted = manualMuted ||
            instantMuteActive ||
            tapMuted ||
            underSpeedLimitMuted ||
            suppression.shouldMuteAudio ||
            rearChatterMuted ||
            speedThresholdMuted ||
            lowLevelSilentReason != null
        val timedAutoMute = if (!preTimerMuted) {
            splitAutoMuteTracker.evaluate(effectiveAlert, settings, nowMs)
        } else {
            SplitBandAutoMuteTracker.Decision(isMutedByTimer = false, shouldSendBleMute = false, delaySec = 0)
        }
        val effectiveSuppressionReason = when {
            tapMuted -> "Muted (${RadarAppState.remainingAlertMuteSeconds(effectiveAlert.id, nowMs)}s)"
            manualMuted -> {
                val rem = RadarAppState.remainingManualMuteSeconds(nowMs)
                if (rem > 0) "Muted (${rem}s)" else "Muted"
            }
            instantMuteActive -> "Instant Mute (${RadarAppState.remainingInstantMuteSeconds(nowMs)}s)"
            underSpeedLimitMuted -> "Muted (<= ${speedLimit ?: 0} mph)"
            suppression.reason != null -> suppression.reason
            rearChatterMuted -> "Rear ${effectiveAlert.band.displayName} Filtered"
            speedThresholdMuted -> VoiceAlertPolicy.formatSpeedSuppressionReason(speedLimit, settings.speedThresholdMarginPercent)
            lowLevelSilentReason != null -> lowLevelSilentReason
            timedAutoMute.isMutedByTimer -> "Auto-Muted (${timedAutoMute.delaySec}s)"
            else -> null
        }
        val isSilentLowLevel = lowLevelSilentReason != null &&
            !manualMuted &&
            !instantMuteActive &&
            !tapMuted &&
            !underSpeedLimitMuted &&
            !suppression.shouldMuteAudio
        val muteAudio = preTimerMuted || timedAutoMute.isMutedByTimer

        val bogeyStatus = if (suppression.matchedLockout != null) {
            BogeyTelemetryStatus.LOCKED_OUT
        } else {
            BogeyTelemetryStatus.LIVE_THREAT
        }
        val bogeyGunHint = RadarSignalIntelligence.identifyGunFamilyHint(
            effectiveAlert.band,
            effectiveAlert.frequencyGhz
        )
        RadarAppState.upsertTrackedBogey(
            bogey = TrackedBogey(
                key = RadarSignalIntelligence.frequencyKey(effectiveAlert.band, effectiveAlert.frequencyGhz),
                alertId = effectiveAlert.id,
                band = effectiveAlert.band,
                frequencyGhz = effectiveAlert.frequencyGhz,
                direction = effectiveAlert.direction,
                signalBars = effectiveAlert.signalBars,
                maxBars = effectiveAlert.maxBars,
                status = bogeyStatus,
                detailLabel = when {
                    suppression.matchedLockout != null -> suppression.reason ?: "GPS Lockout"
                    effectiveSuppressionReason != null -> listOfNotNull(bogeyGunHint, effectiveSuppressionReason).joinToString(" • ")
                    else -> bogeyGunHint
                },
                isInstantOn = isInstantOn,
                isCorrelatedThreat = effectiveAlert.isCorrelatedThreat,
                lastSeenMs = nowMs
            ),
            nowMs = nowMs
        )

        RadarAppState.updateRfIntelligence(
            bogeys = bogeyCount,
            instantOn = isInstantOn,
            suppressionReason = effectiveSuppressionReason
        )
        publishAutomationState()

        if (suppression.matchedLockout != null && !effectiveAlert.isMuted && (nowMs - lastAutoLockoutMuteAtMs) > 15_000L) {
            lastAutoLockoutMuteAtMs = nowMs
            RadarAppState.startAutoMuteHold(VoiceAlertPolicy.MAX_MUTE_DURATION_MS, nowMs)
            bleManager.sendMuteCommand()
            RadarAppState.appendLog("LOCKOUT", "Auto-muted via ${suppression.reason} (max 30s)")
        } else if (timedAutoMute.shouldSendBleMute && !effectiveAlert.isMuted) {
            bleManager.sendMuteCommand()
            RadarAppState.appendLog(
                "AUTO-MUTE",
                "${effectiveAlert.band.displayName} auto-muted after ${timedAutoMute.delaySec}s (BLE TX)"
            )
        }

        val radarLoc = RadarAppState.currentLocation.value
        val radarPinLabel = "${effectiveAlert.band.displayName} ${effectiveAlert.formattedFrequency()}".trim()
        RadarAppState.updateActiveTrip(
            tripTracker.onRadarAlert(
                alertKey = effectiveAlert.id,
                band = effectiveAlert.band,
                lat = radarLoc?.latitude,
                lng = radarLoc?.longitude,
                label = radarPinLabel
            )
        )

        val barsText = "${effectiveAlert.signalBars}/${effectiveAlert.maxBars}"
        val gunHint = RadarSignalIntelligence.identifyGunFamilyHint(effectiveAlert.band, effectiveAlert.frequencyGhz)
        val title = "${effectiveAlert.band.displayName} ${effectiveAlert.formattedFrequency()} • ${effectiveAlert.direction.displayName}"
        val subtitle = buildString {
            append("Signal $barsText")
            if (gunHint != null) append(" • $gunHint")
            if (isCorrelatedThreat) {
                val distMi = (correlation.distanceMeters ?: 0.0) / 1609.344
                append(String.format(java.util.Locale.US, " • CONFIRMED (WzSabre %.2f mi)", distMi))
            } else if (effectiveSuppressionReason != null) {
                append(" • $effectiveSuppressionReason")
            } else {
                append(if (effectiveAlert.isMuted) " • Muted" else " • Active Threat")
            }
        }

        val threatBanner = ThreatBanner(
            id = effectiveAlert.id,
            title = title,
            subtitle = subtitle,
            isRadar = true,
            isCritical = !muteAudio && (isCorrelatedThreat || effectiveAlert.signalBars >= 5 || effectiveAlert.band == RadarBand.LASER || isInstantOn),
            isSilent = muteAudio,
            radarBand = effectiveAlert.band,
            radarFrequencyGhz = effectiveAlert.frequencyGhz,
            radarSignalBars = effectiveAlert.signalBars,
            radarMaxBars = effectiveAlert.maxBars,
            radarDirection = effectiveAlert.direction,
            radarGunFamily = gunHint,
            isCorrelatedThreat = isCorrelatedThreat
        )

        if (!muteAudio) {
            RadarAppState.postThreatBanner(threatBanner)
            if (audioManager.shouldAnnounceRadar(effectiveAlert, nowMs)) {
                // Uses existing band tone (no extra TTS phrase for correlated threats)
                audioManager.speakRadarAlert(effectiveAlert, isInstantOn = isInstantOn)
                val tag = if (isCorrelatedThreat) "CORRELATED" else "R8 HIT"
                RadarAppState.appendLog(tag, "$title ($barsText)", isWarning = true)
            } else {
                audioManager.maybePlayGeigerTick(effectiveAlert, nowMs)
            }
        } else if (isSilentLowLevel || isProtectedBand || speedThresholdMuted || underSpeedLimitMuted || rearChatterMuted || tapMuted || timedAutoMute.isMutedByTimer) {
            RadarAppState.postThreatBanner(threatBanner)
        }

        if (!muteAudio &&
            UnidenThreatSummaryService.shouldAutoTrigger(
                alert = effectiveAlert,
                nowMs = nowMs,
                lastAutoTriggerMs = lastAutoThreatSummaryMs,
                settings = settings
            )
        ) {
            lastAutoThreatSummaryMs = nowMs
            UnidenThreatSummaryService.requestSummary(
                context = context,
                speakResult = true,
                autoTriggered = true
            )
        }
    }

    fun evaluateSpeedMode(
        location: Location,
        isConnected: Boolean,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis(),
        drivingMode: DrivingEnvironmentMode = RadarAppState.drivingEnvironmentMode.value
    ) {
        val speedMph = if (location.hasSpeed()) location.speed * 2.23693629 else RadarAppState.currentSpeedMph.value
        if (isConnected && settings.autoR8ModeEnabled) {
            val switched = controller.evaluateLocationAwareModeSwitch(drivingMode, settings, nowMs)
                ?: controller.evaluateAutoModeSwitch(speedMph, settings, nowMs)
            if (switched != null) {
                val sent = bleManager.sendSensitivityModeCommand(switched)
                RadarAppState.appendLog(
                    "R8 MODE",
                    "Auto-switched R8 mode to ${switched.displayName} (${drivingMode.displayName}, ${speedMph.toInt()} mph, ${if (sent) "BLE TX" else "queued"})"
                )
            }
        }
        publishAutomationState()
    }

    fun setManualSensitivityMode(mode: UnidenSensitivityMode): Boolean {
        controller.forceSetMode(mode)
        val sent = bleManager.sendSensitivityModeCommand(mode)
        publishAutomationState()
        val msg = if (sent) {
            "R8 sensitivity set to ${mode.displayName}"
        } else {
            "R8 mode set to ${mode.displayName} locally (link R8 in Devices)"
        }
        RadarAppState.publishR8CommandFeedback(
            R8CommandFeedback(
                command = "MODE",
                deliveredToHardware = sent,
                message = msg
            )
        )
        RadarAppState.appendLog(
            "R8 MODE",
            msg,
            isWarning = !sent
        )
        return sent
    }

    fun syncAutomationState() {
        publishAutomationState()
    }

    fun startNewTripSession() {
        encounterTracker.startNewTrip()
    }

    fun flushIfIdle(nowMs: Long, onCompletedEncounter: (AlertEncounter) -> Unit) {
        encounterTracker.flushIfIdle(
            nowMs = nowMs,
            weakSignalThresholdTen = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
        )?.let(onCompletedEncounter)
    }

    fun forceFlush(): AlertEncounter? = encounterTracker.forceFlush(
        weakSignalThresholdTen = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
    )

    fun cancelJobs() {
        encounterFlushJob?.cancel()
        encounterFlushJob = null
    }

    private fun publishAutomationState() {
        RadarAppState.updateUnidenAutomation(
            UnidenAutomationState(
                activeMode = controller.activeSensitivityMode,
                autoModeEnabled = RadarAppState.settings.value.autoR8ModeEnabled,
                lastModeSwitchMs = controller.lastSwitchTimestampMs,
                bsmFilteredCount = controller.totalBsmFilteredCount,
                lastBsmReason = controller.lastBsmReason
            )
        )
    }
}
