package com.example.service

import android.content.Context
import android.location.Location
import com.example.audio.AlertAudioManager
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AlertEncounterTracker
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.lockout.LockoutEngine
import com.example.state.AlertEncounter
import com.example.state.GeoLockoutRule
import com.example.state.LowLevelAlertPolicy
import com.example.state.RadarAppState
import com.example.state.RadarAppState.R8CommandFeedback
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.ThreatBanner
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
    private val encounterTracker = AlertEncounterTracker()
    private val recentBogeyWindow = ArrayDeque<UnidenAlert>()
    private var lastAutoLockoutMuteAtMs: Long = 0L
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

        // 1. Geofenced Auto-Mute Zone suppression for K, X, and geofenced MRCD (Ka/Laser/POP always protected)
        if (alert != null && settings.autoLockoutsEnabled) {
            val matchedZone = AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
                alert = alert,
                location = loc,
                zones = cachedAutoMuteZones
            )
            if (matchedZone != null) {
                if (!alert.isMuted && (nowMs - lastAutoLockoutMuteAtMs) > 15_000L) {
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
                        "Ignored ${alert.band.displayName} in geofenced mute zone (${matchedZone.roadName.ifBlank { "Saved Zone" }}$dirNote)"
                    )
                }
                if (RadarAppState.activeRadarAlert.value != null) {
                    RadarAppState.updateActiveRadarAlert(null)
                }
                return
            }
        }

        // 2. K-Band Moving Blind Spot Monitor (BSM) Classifier (never suppresses Ka/Laser/MRCD/POP)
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
        if (bsmEval?.isLikelyBsm == true) {
            encounterTracker.markActiveSessionAsBsm(RadarBand.K)
            publishAutomationState()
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

        // Record non-BSM packets into AlertEncounterTracker
        val weakThreshold = settings.heatmapWeakSignalThresholdTen
        encounterTracker.onAlertPacket(
            alert = alert,
            location = loc,
            speedMph = speedMph,
            speedLimitMph = speedLimit,
            roadName = roadName,
            sabreAlerts = RadarAppState.rawSabreAlerts.value,
            nowMs = nowMs,
            weakSignalThresholdTen = weakThreshold
        )?.let(onCompletedEncounter)

        if (alert == null) {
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
        val tapMuted = RadarAppState.isAlertMuted(alert.id, nowMs)
        val isProtectedBand = AutoMuteIntelligenceEngine.isRadarBandProtected(alert.band)
        if ((alert.isMuted || manualMuted || instantMuteActive || tapMuted) && !isProtectedBand) {
            RadarAppState.updateActiveRadarAlert(null)
            return
        }

        RadarAppState.updateActiveRadarAlert(alert)

        val prevAlert = recentBogeyWindow.lastOrNull()
        val isIoJump = prevAlert != null &&
            prevAlert.band == alert.band &&
            RadarSignalIntelligence.isInstantOnJump(prevAlert.signalBars, alert.signalBars, nowMs - prevAlert.timestampMs)
        recentBogeyWindow.addLast(alert)
        while (recentBogeyWindow.size > 24 || (recentBogeyWindow.isNotEmpty() && nowMs - recentBogeyWindow.first().timestampMs > 8_000L)) {
            recentBogeyWindow.removeFirst()
        }
        val bogeyCount = RadarSignalIntelligence.countActiveBogeys(recentBogeyWindow.toList(), nowMs)

        val suppression = LockoutEngine.evaluateSuppression(
            alert = alert,
            location = loc,
            speedMph = speedMph,
            speedLimitMph = speedLimit,
            settings = settings,
            lockouts = cachedLockoutRules
        )
        val isInstantOn = isIoJump || alert.band == RadarBand.POP
        val lowLevelSilentReason = LowLevelAlertPolicy.silentReasonForRadar(
            alert = alert,
            settings = settings,
            isInstantOn = isInstantOn
        )
        // Keep Rear Ka/Laser/MRCD/POP voice active; suppress Rear K/X voice chatter
        val rearChatterMuted = VoiceAlertPolicy.shouldSuppressRearRadarVoice(alert)
        val speedThresholdMuted = VoiceAlertPolicy.shouldSuppressVoiceForSpeed(
            currentSpeedMph = speedMph,
            speedLimitMph = speedLimit,
            settings = settings
        )
        val effectiveSuppressionReason = when {
            tapMuted -> "Muted (${RadarAppState.remainingAlertMuteSeconds(alert.id, nowMs)}s)"
            manualMuted -> {
                val rem = RadarAppState.remainingManualMuteSeconds(nowMs)
                if (rem > 0) "Muted (${rem}s)" else "Muted"
            }
            instantMuteActive -> "Instant Mute (${RadarAppState.remainingInstantMuteSeconds(nowMs)}s)"
            suppression.reason != null -> suppression.reason
            rearChatterMuted -> "Rear ${alert.band.displayName} Filtered"
            speedThresholdMuted -> VoiceAlertPolicy.formatSpeedSuppressionReason(speedLimit, settings.speedThresholdMarginPercent)
            else -> lowLevelSilentReason
        }
        val isSilentLowLevel = lowLevelSilentReason != null &&
            !manualMuted &&
            !instantMuteActive &&
            !tapMuted &&
            !suppression.shouldMuteAudio
        val muteAudio = manualMuted ||
            instantMuteActive ||
            tapMuted ||
            suppression.shouldMuteAudio ||
            rearChatterMuted ||
            speedThresholdMuted ||
            isSilentLowLevel

        RadarAppState.updateRfIntelligence(
            bogeys = bogeyCount,
            instantOn = isInstantOn,
            suppressionReason = effectiveSuppressionReason
        )
        publishAutomationState()

        if (suppression.matchedLockout != null && !alert.isMuted && (nowMs - lastAutoLockoutMuteAtMs) > 15_000L) {
            lastAutoLockoutMuteAtMs = nowMs
            RadarAppState.startAutoMuteHold(VoiceAlertPolicy.MAX_MUTE_DURATION_MS, nowMs)
            bleManager.sendMuteCommand()
            RadarAppState.appendLog("LOCKOUT", "Auto-muted via ${suppression.reason} (max 30s)")
        }

        RadarAppState.updateActiveTrip(tripTracker.onRadarAlert(alert.id, alert.band))

        val barsText = "${alert.signalBars}/${alert.maxBars}"
        val gunHint = RadarSignalIntelligence.identifyGunFamilyHint(alert.band, alert.frequencyGhz)
        val title = "${alert.band.displayName} ${alert.formattedFrequency()} • ${alert.direction.displayName}"
        val subtitle = buildString {
            append("Signal $barsText")
            if (gunHint != null) append(" • $gunHint")
            if (effectiveSuppressionReason != null) {
                append(" • $effectiveSuppressionReason")
            } else {
                append(if (alert.isMuted) " • Muted" else " • Active Threat")
            }
        }

        val threatBanner = ThreatBanner(
            id = alert.id,
            title = title,
            subtitle = subtitle,
            isRadar = true,
            isCritical = !muteAudio && (alert.signalBars >= 5 || alert.band == RadarBand.LASER || isInstantOn),
            isSilent = muteAudio,
            radarBand = alert.band,
            radarFrequencyGhz = alert.frequencyGhz,
            radarSignalBars = alert.signalBars,
            radarMaxBars = alert.maxBars,
            radarDirection = alert.direction,
            radarGunFamily = gunHint
        )

        if (!muteAudio) {
            RadarAppState.postThreatBanner(threatBanner)
            if (audioManager.shouldAnnounceRadar(alert, nowMs)) {
                audioManager.speakRadarAlert(alert, isInstantOn = isInstantOn)
                RadarAppState.appendLog("R8 HIT", "$title ($barsText)", isWarning = true)
            } else {
                audioManager.maybePlayGeigerTick(alert, nowMs)
            }
        } else if (isSilentLowLevel || isProtectedBand || speedThresholdMuted || rearChatterMuted || tapMuted) {
            RadarAppState.postThreatBanner(threatBanner)
        }

        if (!muteAudio &&
            UnidenThreatSummaryService.shouldAutoTrigger(
                alert = alert,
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
