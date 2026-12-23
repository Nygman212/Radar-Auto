package com.example.service

import android.content.Context
import android.location.Location
import com.example.audio.AlertAudioManager
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AlertEncounterTracker
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.lockout.LockoutEngine
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.BogeyTelemetryStatus
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.DriverModeSilo
import com.example.state.GeoLockoutRule
import com.example.state.GpsLossMuteState
import com.example.state.LaserJammerState
import com.example.state.LowLevelAlertPolicy
import com.example.state.RadarAppState
import com.example.state.RadarAppState.R8CommandFeedback
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RadarMuteReason
import com.example.state.ThreatBanner
import com.example.state.TrackedBogey
import com.example.state.UnidenAlert
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.state.UnidenSensitivityMode
import com.example.state.resolveBandForFrequencyMhz
import com.example.trip.TripSessionTracker
import com.example.uniden.BsmFilterAndModeController
import com.example.uniden.RadarSessionState
import com.example.uniden.RadarSignalIntelligence
import com.example.uniden.SessionManager
import com.example.uniden.SessionUpdate
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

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
        if (UnidenTelemetryCoordinator.isProtectedTimedAutoMuteBand(alert.band)) {
            return Decision(isMutedByTimer = false, shouldSendBleMute = false, delaySec = 0)
        }
        val delaySec = settings.autoMuteDelaySecondsForBand(alert.band)
        if (delaySec <= 0) {
            return Decision(isMutedByTimer = false, shouldSendBleMute = false, delaySec = 0)
        }
        val freqMhz = alert.frequencyMhz ?: com.example.state.Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        val key = RadarSignalIntelligence.frequencyKeyMhz(alert.band, freqMhz)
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
    private val tripTracker: TripSessionTracker,
    val sessionManager: SessionManager = SessionManager(),
    private val onActiveRadarVisualChanged: () -> Unit = {},
    private val sendActiveAdapterCommand: (DetectorCommand) -> Boolean = { bleManager.sendDetectorCommand(it) },
    private val onEvaluateLiveMrcdCameraConfirmation: ((UnidenAlert, Location, Double) -> GeoLockoutRule?)? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val returningLockoutCacheWindowMs: Long = RETURNING_LOCKOUT_CACHE_WINDOW_MS
) {
    companion object {
        /** Independent active-bogey staleness TTL (separate from 5s BLE connection keepalive watchdog). */
        const val ACTIVE_BOGEY_STALENESS_MS: Long = 2_800L
        /** Anti-flash hold window for returning hardware-locked-out (`hardwareMuteCode == 3`) non-protected signals. */
        const val RETURNING_LOCKOUT_CACHE_WINDOW_MS: Long = 1_250L
        /** Frequency matching tolerance for returning-lockout anti-flash cache (matches R9W dedupe tolerance). */
        const val RETURNING_LOCKOUT_FREQ_TOLERANCE_MHZ: Int = 3
        /** Hysteresis margin below effective speed limit before re-muting an already-unmuted active alert. */
        const val SPEED_LIMIT_MUTE_ENTER_MARGIN_MPH: Double = 2.0
        /** Hysteresis margin above effective speed limit before unmuting a speed-limit-muted active alert. */
        const val SPEED_LIMIT_MUTE_EXIT_MARGIN_MPH: Double = 3.0
        /** Continuous dwell duration required before flipping an active alert's speed-limit mute state. */
        const val SPEED_LIMIT_MUTE_DWELL_MS: Long = 2_000L
        /** Global minimum cooldown between automatic outbound BTreqMUTE:1 / BTreqMUTE:0 writes across all automated callers. */
        const val AUTO_BLE_MUTE_COOLDOWN_MS: Long = com.example.uniden.RadarAdapterCoordinator.AUTO_BLE_MUTE_COOLDOWN_MS
        /** Post-mute/unmute TX silence holdover window to survive R4/R8 ~2s notification gap & 0&0&0&0. */
        const val POST_MUTE_TX_SILENCE_HOLDOVER_MS: Long = com.example.uniden.RadarAdapterCoordinator.POST_MUTE_TX_SILENCE_HOLDOVER_MS
        /** Continuity window while moving before a returning same-band/frequency alert counts as a new distinct encounter. */
        const val SESSION_HIT_CONTINUITY_GAP_MS: Long = AlertEncounterTracker.IN_MOTION_RELOCK_WINDOW_MS
        /** Continuity window while stationary (< 3 mph) to coalesce stopped re-locks within the same encounter. */
        const val SESSION_HIT_STATIONARY_GAP_MS: Long = 30_000L
        /** Hysteresis dwell window before downgrading from a higher-priority active mute reason to a lower-priority one. */
        const val MUTE_REASON_HYSTERESIS_MS: Long = 1_500L
        private const val SESSION_HIT_STATIONARY_SPEED_MPH: Double = 3.0
        private const val SESSION_HIT_FREQ_TOLERANCE_MHZ: Int = 15
        private const val ACTIVE_BOGEY_WATCHDOG_POLL_MS: Long = 400L

        /**
         * Pure-JVM predicate identifying protected high-priority bands (`KA`, `LASER`, `POP`)
         * that are strictly exempt from timed auto-mute countdowns and hardware auto-mute TX.
         */
        fun isProtectedTimedAutoMuteBand(band: RadarBand): Boolean =
            AutoMuteIntelligenceEngine.isRadarBandProtected(band)

        /**
         * Strict priority rank for active mute reasons:
         * `USER_TAP (MANUAL) > GARAGE/GPS_LOSS (GPS_LOSS) > LOCKOUT > <= LIMIT (UNDER_SPEED_LIMIT) > QUIET_RIDE (LOW_SPEED) > R8_MUTE (DETECTOR_MUTED)`.
         * Secondary alert-scoped reasons sit strictly below `QUIET_RIDE` and above generic `DETECTOR_MUTED`.
         */
        fun muteReasonPriority(reason: RadarMuteReason?): Int = when (reason) {
            RadarMuteReason.MANUAL -> 100
            RadarMuteReason.GPS_LOSS -> 90
            RadarMuteReason.LOCKOUT -> 80
            RadarMuteReason.UNDER_SPEED_LIMIT -> 70
            RadarMuteReason.LOW_SPEED -> 60
            RadarMuteReason.BSM -> 55
            RadarMuteReason.REAR_FILTER -> 50
            RadarMuteReason.LOW_BAR -> 45
            RadarMuteReason.BAND_SILENT -> 40
            RadarMuteReason.AUTO_MUTE -> 30
            RadarMuteReason.DETECTOR_MUTED -> 10
            null -> 0
        }

        /**
         * Pure, JVM-testable resolver returning the highest-priority [RadarMuteReason] from a collection
         * of simultaneously active mute reasons according to the strict priority ladder.
         */
        fun resolveHighestPriorityMuteReason(
            activeReasons: Collection<RadarMuteReason>
        ): RadarMuteReason? = activeReasons.maxByOrNull { muteReasonPriority(it) }

        /**
         * Pure, JVM-testable resolver selecting the highest-priority labeled mute candidate across
         * the strict ladder: `USER_TAP > GARAGE/GPS_LOSS > LOCKOUT > <= LIMIT > QUIET_RIDE > R8_MUTE`.
         */
        fun resolveHighestPriorityMuteReason(
            userTapLabel: String? = null,
            garageOrGpsLossLabel: String? = null,
            lockoutLabel: String? = null,
            underSpeedLimitLabel: String? = null,
            quietRideLabel: String? = null,
            r8HardwareMuteLabel: String? = null,
            extraCandidates: List<ActiveMuteReasonCandidate> = emptyList()
        ): ActiveMuteReasonCandidate? {
            val candidates = ArrayList<ActiveMuteReasonCandidate>(6 + extraCandidates.size)
            userTapLabel?.trim()?.takeIf { it.isNotEmpty() }?.let {
                candidates.add(ActiveMuteReasonCandidate(RadarMuteReason.MANUAL, it))
            }
            garageOrGpsLossLabel?.trim()?.takeIf { it.isNotEmpty() }?.let {
                candidates.add(ActiveMuteReasonCandidate(RadarMuteReason.GPS_LOSS, it))
            }
            lockoutLabel?.trim()?.takeIf { it.isNotEmpty() }?.let {
                candidates.add(ActiveMuteReasonCandidate(RadarMuteReason.LOCKOUT, it))
            }
            underSpeedLimitLabel?.trim()?.takeIf { it.isNotEmpty() }?.let {
                candidates.add(ActiveMuteReasonCandidate(RadarMuteReason.UNDER_SPEED_LIMIT, it))
            }
            quietRideLabel?.trim()?.takeIf { it.isNotEmpty() }?.let {
                candidates.add(ActiveMuteReasonCandidate(RadarMuteReason.LOW_SPEED, it))
            }
            for (extra in extraCandidates) {
                if (extra.label.isNotBlank()) {
                    candidates.add(extra)
                }
            }
            r8HardwareMuteLabel?.trim()?.takeIf { it.isNotEmpty() }?.let {
                candidates.add(ActiveMuteReasonCandidate(RadarMuteReason.DETECTOR_MUTED, it))
            }
            return candidates.maxByOrNull { muteReasonPriority(it.reason) }
        }

        /**
         * Returns true if [reason] is an alert-scoped suppression reason that never applies to
         * protected high-priority bands (`KA`, `LASER`, `POP`) and must never bleed onto them
         * across [MuteReasonPriorityLatch] downgrade hysteresis.
         */
        fun isBandExemptSuppressionReasonForProtectedBand(reason: RadarMuteReason?): Boolean = when (reason) {
            RadarMuteReason.LOCKOUT,
            RadarMuteReason.UNDER_SPEED_LIMIT,
            RadarMuteReason.LOW_SPEED,
            RadarMuteReason.BSM,
            RadarMuteReason.REAR_FILTER,
            RadarMuteReason.LOW_BAR,
            RadarMuteReason.BAND_SILENT,
            RadarMuteReason.AUTO_MUTE -> true
            else -> false
        }

        /**
         * Pure-JVM band-safe evaluator for [MuteReasonPriorityLatch] that keeps the 2-arg
         * [MuteReasonPriorityLatch.evaluate] signature intact while preventing K/X suppression
         * reasons (`LOCKOUT`, `UNDER_SPEED_LIMIT`, `LOW_SPEED`, `BSM`, `REAR_FILTER`, `LOW_BAR`,
         * `BAND_SILENT`, `AUTO_MUTE`) from bleeding onto newly promoted protected bands
         * (`KA`, `LASER`, `POP`).
         */
        fun evaluateBandSafeMuteReason(
            latch: MuteReasonPriorityLatch,
            band: RadarBand,
            candidate: ActiveMuteReasonCandidate?,
            nowMs: Long
        ): ResolvedMuteReason {
            if (AutoMuteIntelligenceEngine.isRadarBandProtected(band) &&
                isBandExemptSuppressionReasonForProtectedBand(latch.currentReason())
            ) {
                latch.reset()
            }
            return latch.evaluate(candidate, nowMs)
        }

        /**
         * Signature-aware overload of [evaluateBandSafeMuteReason] that also resets the latch when
         * promoting onto a higher-priority protected band (`KA`, `LASER`, `POP`) with a different
         * signal signature whose active candidate reason differs from the previously latched reason.
         */
        fun evaluateBandSafeMuteReason(
            latch: MuteReasonPriorityLatch,
            band: RadarBand,
            candidate: ActiveMuteReasonCandidate?,
            nowMs: Long,
            previousBand: RadarBand?,
            previousSignatureKey: String?,
            currentSignatureKey: String?
        ): ResolvedMuteReason {
            val currentReason = latch.currentReason()
            if (currentReason != null && AutoMuteIntelligenceEngine.isRadarBandProtected(band)) {
                val switchedSignature = (previousBand != null && previousBand != band) ||
                    (previousSignatureKey != null && currentSignatureKey != null && previousSignatureKey != currentSignatureKey)
                val reasonExemptForProtectedBand = isBandExemptSuppressionReasonForProtectedBand(currentReason)
                val staleReasonAfterProtectedPromotion = switchedSignature && currentReason != candidate?.reason
                if (reasonExemptForProtectedBand || staleReasonAfterProtectedPromotion) {
                    latch.reset()
                }
            }
            return latch.evaluate(candidate, nowMs)
        }

        /**
         * Directly reconciles a live Uniden priority bogey/alert's `6EB675AB` `field[7]` mute code
         * (`2..6` muted, `1` unmuted — preserving `LASER && hardwareMuteCode == 6` unmuted while
         * honoring `LASER && hardwareMuteCode == 2`) into app audio suppression and HUD mute state
         * even when ZERO `RDrptMUTE` packets arrive on `5987B4EF`.
         */
        internal fun reconcileField7HardwareMuteState(
            band: RadarBand,
            hardwareMuteCode: Int?,
            isMutedFlag: Boolean,
            hasConflictingUnmutedThreat: Boolean,
            nowMs: Long,
            onHardwareMuteTransition: (Boolean) -> Unit = {}
        ) {
            val effectiveCode = if (band == RadarBand.LASER && hardwareMuteCode == 6) null else hardwareMuteCode
            val (codeMuted, codeReason) = UnidenPacketParser.decodeR8wField7MuteState(effectiveCode)
            val isField7Unmuted = effectiveCode == 1 || (band == RadarBand.LASER && hardwareMuteCode == 6)
            val isField7Muted = !isField7Unmuted && (
                codeMuted ||
                    (effectiveCode != null && com.example.uniden.RadarAdapterCoordinator.isHardwareReportedMutedCode(effectiveCode)) ||
                    isMutedFlag
                )

            if (isField7Unmuted) {
                if (RadarAppState.r8Muted.value ||
                    com.example.uniden.RadarAdapterCoordinator.isHardwareDetectorMuted() ||
                    com.example.uniden.RadarAdapterCoordinator.isUnmuteGraceWindowActive(nowMs)
                ) {
                    com.example.uniden.RadarAdapterCoordinator.syncHardwareMuteState(false, nowMs = nowMs)
                    onHardwareMuteTransition(false)
                }
                return
            }

            if (isField7Muted) {
                if (!com.example.uniden.RadarAdapterCoordinator.isExplicitUserMuteActive(nowMs) &&
                    hasConflictingUnmutedThreat
                ) {
                    return
                }
                if (com.example.uniden.RadarAdapterCoordinator.isUnmuteGraceWindowActive(nowMs)) {
                    return
                }
                if (codeReason != null) {
                    RadarAppState.updateDetectorHardwareMuteReason(codeReason)
                }
                val wasMuted = RadarAppState.r8Muted.value && com.example.uniden.RadarAdapterCoordinator.isHardwareDetectorMuted()
                com.example.uniden.RadarAdapterCoordinator.syncHardwareMuteState(true, nowMs = nowMs)
                if (!wasMuted || RadarAppState.activeAlertSuppressionReason.value.isNullOrBlank()) {
                    onHardwareMuteTransition(true)
                }
            }
        }

        /**
         * Pure-JVM decision helper (`AUD-01`) returning `true` only when an expiring timed mute
         * should emit an automated BLE unmute TX: GPS-loss / Saved Garage Mute does NOT apply to
         * [band] (honoring Work Garage / Ka / Laser / POP opt-in rules in [settings]), no other
         * non-exempt mute reason remains active, and [dispatchFallbackUnmute] is `true`.
         */
        fun shouldReleaseTimedMuteToUnmute(
            band: RadarBand,
            gpsLossState: GpsLossMuteState,
            settings: RadarHudSettings,
            otherNonExemptMuteReasonActive: Boolean = false,
            dispatchFallbackUnmute: Boolean = true
        ): Boolean {
            if (!dispatchFallbackUnmute) return false
            if (otherNonExemptMuteReasonActive) return false
            return !GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                state = gpsLossState,
                band = band,
                settings = settings
            )
        }

        /**
         * Pure-JVM decision helper (`Bug A` BLE `field[7]` sync) determining whether an app-side
         * lockout or Saved Garage Mute should dispatch/retry `DetectorCommand.Mute` (`BTreqMUTE:1`)
         * while connected Uniden telemetry still reports `field[7] == 1` (audible).
         *
         * - Rejects protected bands (`KA`, `LASER`, `POP`) unless explicitly permitted by an
         *   allowed Saved Garage rule (`isAllowedByGarageRule == true`; unplanned road `GPS:LOST`
         *   and app lockouts always pass `false`).
         * - Rejects when remote mute is unsupported, hardware already reports muted
         *   (`field[7] in 2..6`), post-TX mute holdover is active, or [cooldownMs] (`1,500 ms`)
         *   has not yet elapsed.
         * - Permits retry when connected Uniden telemetry explicitly reports `field[7] == 1`
         *   (audible) and post-TX holdover is inactive, gated solely by [cooldownMs] (`1,500 ms`).
         */
        fun shouldRetryAppSuppressionBleMute(
            band: RadarBand,
            hardwareMuteCode: Int?,
            isUnidenAdapter: Boolean,
            supportsRemoteMute: Boolean,
            isPostMuteHoldoverActive: Boolean,
            nowMs: Long,
            lastAutoBleMuteTxAtMs: Long,
            isAllowedByGarageRule: Boolean = false,
            cooldownMs: Long = AUTO_BLE_MUTE_COOLDOWN_MS
        ): Boolean {
            if (!supportsRemoteMute) return false
            if (!isUnidenAdapter) return false
            if (AutoMuteIntelligenceEngine.isRadarBandProtected(band) && !isAllowedByGarageRule) {
                return false
            }
            if (hardwareMuteCode != 1) return false
            if (isPostMuteHoldoverActive) return false
            val safeCooldownMs = cooldownMs.coerceAtLeast(0L)
            if (lastAutoBleMuteTxAtMs > 0L && (nowMs - lastAutoBleMuteTxAtMs) in 0L until safeCooldownMs) {
                return false
            }
            return true
        }

        /**
         * Pure-JVM helper (`Bug A` HUD/BLE sync) gating `effectiveAlert.isMuted = true` on
         * app-side lockout matches so the HUD never falsely paints muted solely from a
         * phone-location lockout match while connected Uniden telemetry reports `field[7] == 1`
         * (audible) and post-TX mute holdover has expired.
         *
         * - Confirmed `field[7] in 2..6` (excluding `LASER` Quiet-Ride `6`) -> `true`.
         * - Connected Uniden with `field[7] == 1` -> `true` ONLY while post-TX mute holdover is
         *   active and expecting mute; `false` once holdover expires while `field[7] == 1` persists.
         * - Non-Uniden adapters or alerts without `field[7]` telemetry (`hardwareMuteCode == null`)
         *   preserve existing app-side lockout `isMuted = true`.
         */
        fun resolveEffectiveLockoutHudMuted(
            band: RadarBand,
            hardwareMuteCode: Int?,
            isAlertAlreadyMuted: Boolean,
            isUnidenAdapter: Boolean,
            isPostMuteHoldoverActive: Boolean,
            postMuteHoldoverExpectedMuted: Boolean? = if (isPostMuteHoldoverActive) true else null
        ): Boolean {
            val isLaserQuietRide = band == RadarBand.LASER && hardwareMuteCode == 6
            val confirmedField7Muted = !isLaserQuietRide &&
                com.example.uniden.RadarAdapterCoordinator.isHardwareReportedMutedCode(hardwareMuteCode)
            if (confirmedField7Muted) return true
            if (isUnidenAdapter && hardwareMuteCode == 1) {
                return isPostMuteHoldoverActive && postMuteHoldoverExpectedMuted == true
            }
            if (isPostMuteHoldoverActive && postMuteHoldoverExpectedMuted == true) return true
            if (!isUnidenAdapter || hardwareMuteCode == null) return true
            return isAlertAlreadyMuted
        }
    }

    private data class ReturningLockoutCacheEntry(
        val band: RadarBand,
        val frequencyMhz: Int,
        var recordedAtMs: Long
    )

    private data class ActiveSessionHitRecord(
        val encounterKey: String,
        val sigKey: String,
        val band: RadarBand,
        var frequencyMhz: Int?,
        val firstSeenMs: Long,
        var lastSeenMs: Long
    )

    private data class SpeedLimitHysteresisState(
        val signatureKey: String,
        var isMuted: Boolean,
        var pendingTargetMuted: Boolean? = null,
        var pendingSinceMs: Long = 0L
    )

    data class ActiveMuteReasonCandidate(
        val reason: RadarMuteReason,
        val label: String
    )

    data class ResolvedMuteReason(
        val reason: RadarMuteReason?,
        val label: String?,
        val wasHeldByHysteresis: Boolean = false
    )

    /**
     * Pure, JVM-testable hysteresis latch enforcing the strict mute-reason priority ladder:
     * - Strictly higher-priority reasons promote immediately (0 ms delay).
     * - Downgrades to a lower-priority active reason require continuous dwell for [hysteresisMs]
     *   (default `1,500 ms`) so transient detector or speed-limit fluctuations cannot flicker/override.
     * - Unmuting (`candidate == null`) or calling [reset] clears the latch cleanly and immediately.
     */
    class MuteReasonPriorityLatch(
        private val hysteresisMs: Long = MUTE_REASON_HYSTERESIS_MS
    ) {
        private var latchedReason: RadarMuteReason? = null
        private var latchedLabel: String? = null
        private var latchedAtMs: Long = 0L
        private var pendingDowngradeReason: RadarMuteReason? = null
        private var pendingDowngradeLabel: String? = null
        private var pendingDowngradeSinceMs: Long = 0L

        fun currentReason(): RadarMuteReason? = latchedReason

        fun currentLabel(): String? = latchedLabel

        fun reset() {
            latchedReason = null
            latchedLabel = null
            latchedAtMs = 0L
            clearPendingDowngrade()
        }

        private fun clearPendingDowngrade() {
            pendingDowngradeReason = null
            pendingDowngradeLabel = null
            pendingDowngradeSinceMs = 0L
        }

        fun evaluateReason(candidate: RadarMuteReason?, nowMs: Long): RadarMuteReason? =
            evaluate(candidate?.let { ActiveMuteReasonCandidate(it, it.badgeLabel) }, nowMs).reason

        fun evaluate(candidate: ActiveMuteReasonCandidate?, nowMs: Long): ResolvedMuteReason {
            if (candidate == null) {
                reset()
                return ResolvedMuteReason(reason = null, label = null, wasHeldByHysteresis = false)
            }
            val current = latchedReason
            if (current == null) {
                latchedReason = candidate.reason
                latchedLabel = candidate.label
                latchedAtMs = nowMs
                clearPendingDowngrade()
                return ResolvedMuteReason(
                    reason = candidate.reason,
                    label = candidate.label,
                    wasHeldByHysteresis = false
                )
            }
            val candidateRank = muteReasonPriority(candidate.reason)
            val currentRank = muteReasonPriority(current)
            if (candidate.reason == current) {
                latchedLabel = candidate.label
                clearPendingDowngrade()
                return ResolvedMuteReason(
                    reason = current,
                    label = candidate.label,
                    wasHeldByHysteresis = false
                )
            }
            if (candidateRank > currentRank) {
                latchedReason = candidate.reason
                latchedLabel = candidate.label
                latchedAtMs = nowMs
                clearPendingDowngrade()
                return ResolvedMuteReason(
                    reason = candidate.reason,
                    label = candidate.label,
                    wasHeldByHysteresis = false
                )
            }

            // Candidate is strictly lower priority than latched reason: require continuous dwell >= hysteresisMs
            val effectiveHysteresisMs = hysteresisMs.coerceAtLeast(0L)
            if (effectiveHysteresisMs == 0L) {
                latchedReason = candidate.reason
                latchedLabel = candidate.label
                latchedAtMs = nowMs
                clearPendingDowngrade()
                return ResolvedMuteReason(
                    reason = candidate.reason,
                    label = candidate.label,
                    wasHeldByHysteresis = false
                )
            }
            if (pendingDowngradeReason != candidate.reason) {
                pendingDowngradeReason = candidate.reason
                pendingDowngradeLabel = candidate.label
                pendingDowngradeSinceMs = nowMs
                return ResolvedMuteReason(
                    reason = current,
                    label = latchedLabel ?: current.badgeLabel,
                    wasHeldByHysteresis = true
                )
            }
            pendingDowngradeLabel = candidate.label
            val dwellMs = (nowMs - pendingDowngradeSinceMs).coerceAtLeast(0L)
            if (dwellMs >= effectiveHysteresisMs) {
                latchedReason = candidate.reason
                latchedLabel = candidate.label
                latchedAtMs = nowMs
                clearPendingDowngrade()
                return ResolvedMuteReason(
                    reason = candidate.reason,
                    label = candidate.label,
                    wasHeldByHysteresis = false
                )
            }
            return ResolvedMuteReason(
                reason = current,
                label = latchedLabel ?: current.badgeLabel,
                wasHeldByHysteresis = true
            )
        }
    }

    private data class SpeedLimitMuteDecision(
        val isMuted: Boolean,
        val reason: String?
    )

    private val controller = BsmFilterAndModeController().apply {
        val existingMode = RadarAppState.unidenAutomation.value.activeMode
        if (existingMode != UnidenSensitivityMode.AUTO) {
            forceSetMode(existingMode)
        }
    }
    private val splitAutoMuteTracker = SplitBandAutoMuteTracker()
    private val encounterTracker = AlertEncounterTracker()
    private val recentBogeyWindow = ArrayDeque<UnidenAlert>()
    private val bogeyFreshnessLock = Any()
    /**
     * Strict innermost lock for pure in-memory coordinator state (`recentBogeyWindow`,
     * `splitAutoMuteTracker`, `sessionManager`, `speedLimitHysteresisState`,
     * `muteReasonPriorityLatch`, `controller`, `encounterTracker`, and mute tracking scalars).
     * Lock ordering: if [bogeyFreshnessLock] and [coordinatorStateLock] are both needed,
     * ALWAYS acquire [bogeyFreshnessLock] outside [coordinatorStateLock]. Never hold either lock
     * across `RadarAppState.*`, `onActiveRadarVisualChanged()`, BLE writes, or encounter callbacks.
     */
    private val coordinatorStateLock = Any()
    private val activeBogeyLastSeenMs = LinkedHashMap<String, Long>()
    private val activeNormalizedBogeysByKey = LinkedHashMap<String, Bogey>()
    private val sessionHitLock = Any()
    private val activeSessionRadarEncounters = ArrayList<ActiveSessionHitRecord>()
    private var sessionHitTripStartedAtMs: Long = -1L
    private var sessionHitSequence: Long = 0L
    private val returningLockoutCacheLock = Any()
    private val returningLockoutCache = ArrayList<ReturningLockoutCacheEntry>()
    @Volatile private var wasConnectedForLockoutCache: Boolean = false
    private var lastAutoLockoutMuteAtMs: Long = 0L
    private var lastAutoLockoutMuteAlertId: String? = null
    private var lastSpeedQuietMuteAtMs: Long = 0L
    private var lastSpeedQuietMuteAlertId: String? = null
    private var speedLimitHysteresisState: SpeedLimitHysteresisState? = null
    private val muteReasonPriorityLatch = MuteReasonPriorityLatch()
    private var lastLatchedMuteBand: RadarBand? = null
    private var lastLatchedMuteSignatureKey: String? = null
    private var lastAutoBleMuteSignatureKey: String? = null
    private var lastAutoBleMuteTxAtMs: Long = 0L
    private var hardwareMutedBySpeedSuppressionAlertId: String? = null
    private var hardwareMutedBySpeedSuppressionBand: RadarBand? = null
    private var lastGpsLossMuteTxAtMs: Long = 0L
    private var lastAutoThreatSummaryMs: Long = 0L
    private var lastLoggedBsmCount: Int = 0
    private var encounterFlushJob: Job? = null
    private var ghostTailTickerJob: Job? = null
    private var activeBogeyWatchdogJob: Job? = null
    @Volatile private var lastCompletedEncounterCallback: ((AlertEncounter) -> Unit)? = null
    @Volatile private var lastCachedAutoMuteZones: List<AutoMuteZoneEntity> = emptyList()
    private var lastGhostTickBaseNowMs: Long = 0L
    private var lastGhostTickWallMs: Long = 0L

    fun clearReturningLockoutCache() {
        synchronized(returningLockoutCacheLock) {
            returningLockoutCache.clear()
        }
    }

    private fun syncLockoutCacheConnectionLifecycle() {
        when (RadarAppState.unidenConnectionState.value) {
            is UnidenConnectionState.Connected -> wasConnectedForLockoutCache = true
            is UnidenConnectionState.Disconnected -> {
                if (wasConnectedForLockoutCache) {
                    wasConnectedForLockoutCache = false
                    clearReturningLockoutCache()
                }
            }
            else -> Unit
        }
    }

    private fun isEligibleForReturningLockoutCache(band: RadarBand): Boolean {
        if (AutoMuteIntelligenceEngine.isRadarBandProtected(band)) return false
        return band == RadarBand.K ||
            band == RadarBand.X ||
            band == RadarBand.MRCD ||
            band == RadarBand.GATSO
    }

    private fun resolveReturningLockoutKeyMhz(
        band: RadarBand,
        frequencyMhz: Int?,
        frequencyGhz: Double?
    ): Int? {
        val mhz = (frequencyMhz ?: Bogey.normalizeGhzToMhz(frequencyGhz))?.takeIf { it > 0 }
        if (mhz != null) return mhz
        return if (band == RadarBand.MRCD || band == RadarBand.GATSO) 0 else null
    }

    private fun evictExpiredReturningLockoutsLocked(nowMs: Long) {
        val windowMs = returningLockoutCacheWindowMs.coerceAtLeast(0L)
        val it = returningLockoutCache.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val ageMs = nowMs - entry.recordedAtMs
            if (ageMs < 0L || ageMs > windowMs) {
                it.remove()
            }
        }
    }

    private fun recordReturningLockout(
        band: RadarBand,
        frequencyMhz: Int?,
        frequencyGhz: Double?,
        nowMs: Long
    ) {
        if (!isEligibleForReturningLockoutCache(band)) return
        val keyMhz = resolveReturningLockoutKeyMhz(band, frequencyMhz, frequencyGhz) ?: return
        synchronized(returningLockoutCacheLock) {
            evictExpiredReturningLockoutsLocked(nowMs)
            val existing = returningLockoutCache.firstOrNull {
                it.band == band && it.frequencyMhz == keyMhz
            }
            if (existing != null) {
                existing.recordedAtMs = nowMs
            } else {
                returningLockoutCache.add(
                    ReturningLockoutCacheEntry(
                        band = band,
                        frequencyMhz = keyMhz,
                        recordedAtMs = nowMs
                    )
                )
            }
        }
    }

    private fun isReturningLockoutCached(
        band: RadarBand,
        frequencyMhz: Int?,
        frequencyGhz: Double?,
        nowMs: Long
    ): Boolean {
        if (!isEligibleForReturningLockoutCache(band)) return false
        val keyMhz = resolveReturningLockoutKeyMhz(band, frequencyMhz, frequencyGhz) ?: return false
        synchronized(returningLockoutCacheLock) {
            evictExpiredReturningLockoutsLocked(nowMs)
            return returningLockoutCache.any { entry ->
                entry.band == band &&
                    abs(entry.frequencyMhz - keyMhz) <= RETURNING_LOCKOUT_FREQ_TOLERANCE_MHZ
            }
        }
    }

    private fun applyReturningLockoutAntiFlashToBogey(bogey: Bogey, nowMs: Long): Bogey {
        if (bogey.isJunked || !isEligibleForReturningLockoutCache(bogey.band)) return bogey
        return when (bogey.hardwareMuteCode) {
            3 -> {
                recordReturningLockout(bogey.band, bogey.frequencyMhz, bogey.frequencyGhz, nowMs)
                if (bogey.isMuted) bogey else bogey.copy(isMuted = true)
            }
            1 -> {
                if (isReturningLockoutCached(bogey.band, bogey.frequencyMhz, bogey.frequencyGhz, nowMs)) {
                    bogey.copy(isMuted = true, hardwareMuteCode = 3)
                } else {
                    bogey
                }
            }
            else -> bogey
        }
    }

    private fun applyReturningLockoutAntiFlashToAlert(alert: UnidenAlert, nowMs: Long): UnidenAlert {
        if (alert.isJunked || !isEligibleForReturningLockoutCache(alert.band)) return alert
        return when (alert.hardwareMuteCode) {
            3 -> {
                recordReturningLockout(alert.band, alert.frequencyMhz, alert.frequencyGhz, nowMs)
                if (alert.isMuted && alert.hardwareMuteReason == RadarMuteReason.LOCKOUT) {
                    alert
                } else {
                    alert.copy(isMuted = true, hardwareMuteReason = RadarMuteReason.LOCKOUT)
                }
            }
            1 -> {
                if (isReturningLockoutCached(alert.band, alert.frequencyMhz, alert.frequencyGhz, nowMs)) {
                    alert.copy(
                        isMuted = true,
                        hardwareMuteCode = 3,
                        hardwareMuteReason = RadarMuteReason.LOCKOUT
                    )
                } else {
                    alert
                }
            }
            else -> alert
        }
    }

    private fun resolveHardwareMuteReason(alert: UnidenAlert): RadarMuteReason? {
        if (alert.band == RadarBand.LASER && alert.hardwareMuteCode == 6) return null
        return alert.hardwareMuteReason
            ?: UnidenPacketParser.decodeR8wField7MuteState(alert.hardwareMuteCode).second
    }

    private fun formatHardwareMuteReasonLabel(reason: RadarMuteReason?): String = when (reason) {
        RadarMuteReason.LOCKOUT -> "Detector Lockout"
        RadarMuteReason.AUTO_MUTE -> "Detector Auto-Mute"
        RadarMuteReason.LOW_SPEED -> "Detector Low Speed (Quiet Ride)"
        RadarMuteReason.DETECTOR_MUTED, null -> "Detector Muted"
        else -> reason.badgeLabel
    }

    private fun normalizeLaserJammerStateForAlert(
        rawState: LaserJammerState,
        jammerConnected: Boolean
    ): LaserJammerState = when (rawState) {
        LaserJammerState.JAMMING -> LaserJammerState.JAMMING
        LaserJammerState.RECEIVE_ONLY -> LaserJammerState.RECEIVE_ONLY
        LaserJammerState.DISARMED, LaserJammerState.NONE ->
            if (jammerConnected && RadarAppState.isLaserJammerReceiveOnlyLatched()) {
                LaserJammerState.RECEIVE_ONLY
            } else {
                LaserJammerState.NONE
            }
    }

    /**
     * Preserves R8W/R9W laser jammer connectivity, live jammer state, and LIDAR gun identity
     * (`laserJammerConnected`, `laserJammerState`, `laserGunIdCode`, `laserGunName`) across
     * `promotedAlert` / `effectiveAlert` / `displayAlert` copies passed to
     * [RadarAppState.updateActiveRadarAlert], never overwriting live fields with blank/stale defaults
     * and never emitting `DISARMED`.
     */
    private fun preserveLaserMetadata(
        target: UnidenAlert,
        source: UnidenAlert? = null
    ): UnidenAlert {
        if (target.band != RadarBand.LASER) return target
        val liveLaserBogey = RadarAppState.activeNormalizedBogeys.value
            .asSequence()
            .filter { !it.isJunked && it.band == RadarBand.LASER }
            .maxByOrNull { laserJammerSeverityRank(it.laserJammerState) }
        val connected = target.laserJammerConnected ||
            source?.laserJammerConnected == true ||
            liveLaserBogey?.laserJammerConnected == true
        val gunId = target.laserGunIdCode
            ?: source?.laserGunIdCode
            ?: liveLaserBogey?.laserGunIdCode
        val gunName = target.laserGunName?.takeIf { it.isNotBlank() }
            ?: source?.laserGunName?.takeIf { it.isNotBlank() }
            ?: liveLaserBogey?.laserGunName?.takeIf { it.isNotBlank() }
        val rawState = when {
            source != null && source.band == RadarBand.LASER -> source.laserJammerState
            target.laserJammerState != LaserJammerState.NONE &&
                target.laserJammerState != LaserJammerState.DISARMED -> target.laserJammerState
            liveLaserBogey != null -> liveLaserBogey.laserJammerState
            else -> target.laserJammerState
        }
        val effectiveState = normalizeLaserJammerStateForAlert(rawState, connected)
        return if (
            target.laserJammerConnected == connected &&
            target.laserJammerState == effectiveState &&
            target.laserGunIdCode == gunId &&
            target.laserGunName == gunName
        ) {
            target
        } else {
            target.copy(
                laserJammerConnected = connected,
                laserJammerState = effectiveState,
                laserGunIdCode = gunId,
                laserGunName = gunName
            )
        }
    }

    private fun bogeyToEnrichedUnidenAlert(
        bogey: Bogey,
        capabilities: DetectorCapabilities,
        nowMs: Long
    ): UnidenAlert {
        val dir = if (capabilities.supportsArrows) bogey.direction else RadarDirection.UNKNOWN
        val isLaser = bogey.band == RadarBand.LASER
        val effectiveMuteCode = if (isLaser && bogey.hardwareMuteCode == 6) null else bogey.hardwareMuteCode
        val (codeMuted, codeReason) = UnidenPacketParser.decodeR8wField7MuteState(effectiveMuteCode)
        val effectiveMuted = if (isLaser && bogey.hardwareMuteCode == 6) false else (bogey.isMuted || codeMuted)
        val effectiveJammerState = if (isLaser) {
            normalizeLaserJammerStateForAlert(bogey.laserJammerState, bogey.laserJammerConnected)
        } else {
            LaserJammerState.NONE
        }
        return bogey.copy(direction = dir, isMuted = effectiveMuted)
            .toUnidenAlert(timestampMs = nowMs)
            .copy(
                hardwareMuteReason = codeReason,
                hardwareMuteCode = effectiveMuteCode,
                laserJammerConnected = isLaser && bogey.laserJammerConnected,
                laserJammerState = effectiveJammerState,
                laserGunIdCode = if (isLaser) bogey.laserGunIdCode else null,
                laserGunName = if (isLaser) bogey.laserGunName else null
            )
    }

    private fun laserJammerSeverityRank(state: LaserJammerState): Int = when (state) {
        LaserJammerState.JAMMING -> 3
        LaserJammerState.RECEIVE_ONLY -> 2
        LaserJammerState.DISARMED -> 1
        LaserJammerState.NONE -> 0
    }

    private fun reconcileLaserJammerStateForActiveLaser(bogeyJammerState: LaserJammerState) {
        when (bogeyJammerState) {
            LaserJammerState.JAMMING -> RadarAppState.updateLaserJammerState(LaserJammerState.JAMMING)
            LaserJammerState.RECEIVE_ONLY -> RadarAppState.updateLaserJammerState(LaserJammerState.RECEIVE_ONLY)
            LaserJammerState.DISARMED,
            LaserJammerState.NONE -> RadarAppState.clearTransientLaserJammerState()
        }
    }

    private fun reconcileLaserJammerStateFromBogeys(validBogeys: List<Bogey>) {
        val bestLaserState = validBogeys
            .asSequence()
            .filter { !it.isJunked && it.band == RadarBand.LASER }
            .map { bogey ->
                if (bogey.laserJammerState == LaserJammerState.DISARMED) {
                    LaserJammerState.NONE
                } else {
                    bogey.laserJammerState
                }
            }
            .maxByOrNull { laserJammerSeverityRank(it) }
        if (bestLaserState != null) {
            reconcileLaserJammerStateForActiveLaser(bestLaserState)
        } else {
            RadarAppState.clearTransientLaserJammerState()
        }
    }

    internal fun currentLatchedMuteReason(): RadarMuteReason? =
        synchronized(coordinatorStateLock) { muteReasonPriorityLatch.currentReason() }

    private fun resetMuteReasonLatchLocked() {
        muteReasonPriorityLatch.reset()
        lastLatchedMuteBand = null
        lastLatchedMuteSignatureKey = null
    }

    internal fun resetMuteReasonLatch() {
        synchronized(coordinatorStateLock) {
            resetMuteReasonLatchLocked()
        }
    }

    private fun evaluateBandSafeMuteReasonLocked(
        band: RadarBand,
        signatureKey: String?,
        candidate: ActiveMuteReasonCandidate?,
        nowMs: Long
    ): ResolvedMuteReason {
        val resolved = evaluateBandSafeMuteReason(
            latch = muteReasonPriorityLatch,
            band = band,
            candidate = candidate,
            nowMs = nowMs,
            previousBand = lastLatchedMuteBand,
            previousSignatureKey = lastLatchedMuteSignatureKey,
            currentSignatureKey = signatureKey
        )
        if (resolved.reason != null) {
            lastLatchedMuteBand = band
            lastLatchedMuteSignatureKey = signatureKey
        } else {
            lastLatchedMuteBand = null
            lastLatchedMuteSignatureKey = null
        }
        return resolved
    }

    private fun clearAlertHardwareMuteTrackingLocked() {
        lastAutoLockoutMuteAlertId = null
        lastSpeedQuietMuteAlertId = null
        speedLimitHysteresisState = null
        resetMuteReasonLatchLocked()
        lastAutoBleMuteSignatureKey = null
        hardwareMutedBySpeedSuppressionAlertId = null
        hardwareMutedBySpeedSuppressionBand = null
    }

    private fun clearAlertHardwareMuteTracking() {
        synchronized(coordinatorStateLock) {
            clearAlertHardwareMuteTrackingLocked()
        }
    }

    private fun syncEffectiveGhostTailDurationMs(
        settings: RadarHudSettings = RadarAppState.settings.value
    ): Long {
        val activeMode = RadarAppState.driverMode.value
        val effectiveDurationMs = DriverModeSilo
            .effectiveIoKaGhostTailDurationSec(activeMode, settings) * 1_000L
        synchronized(coordinatorStateLock) {
            sessionManager.setGhostTailDurationMs(effectiveDurationMs)
        }
        return effectiveDurationMs
    }

    private fun isSpeedLimitSuppressionReason(reason: String?): Boolean {
        val raw = reason?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val norm = raw.uppercase(java.util.Locale.US)
        if (norm.contains("LOCKOUT") || norm.contains("MANUAL") || norm.contains("AUTO-MUTE")) return false
        return norm.contains("<=") ||
            norm.contains("LIMIT") ||
            norm.contains("LOW-SPEED") ||
            norm.contains("LOW SPEED") ||
            norm.contains("QUIET")
    }

    private fun isAlertHardwareReportedMuted(alert: UnidenAlert): Boolean {
        if (alert.band == RadarBand.LASER && alert.hardwareMuteCode == 6) return false
        return alert.isMuted ||
            com.example.uniden.RadarAdapterCoordinator.isHardwareReportedMutedCode(alert.hardwareMuteCode)
    }

    /**
     * Global automated outbound `BTreqMUTE` TX cooldown (`>= 1,500 ms`) and `2,000 ms` `RDrespNAK`
     * backoff across all automated mute/unmute callers (manual user-tap mute/unmute stays immediate).
     */
    private fun isAutoBleMuteCooldownActive(nowMs: Long): Boolean {
        if (com.example.uniden.RadarAdapterCoordinator.isAutomatedBleMuteTxBlocked(nowMs)) {
            return true
        }
        val lastTxAtMs = synchronized(coordinatorStateLock) { lastAutoBleMuteTxAtMs }
        if (lastTxAtMs <= 0L) {
            return false
        }
        val elapsedMs = nowMs - lastTxAtMs
        return elapsedMs in 0L until AUTO_BLE_MUTE_COOLDOWN_MS
    }

    private fun recordAutoBleMuteTransition(signatureKey: String?, nowMs: Long) {
        synchronized(coordinatorStateLock) {
            lastAutoBleMuteSignatureKey = signatureKey
            lastAutoBleMuteTxAtMs = nowMs
        }
        com.example.uniden.RadarAdapterCoordinator.recordAutomatedBleMuteTx(nowMs)
    }

    /**
     * Single precedence check for automated BLE mute arbitration: returns true whenever ANY active
     * non-exempt mute reason still holds (GPS-Loss Mute, Lockout, Auto-Mute Zone, hardware Lockout
     * / Auto-Mute / Quiet-Ride `field[7]` in `3..6`, Timed Auto-Mute, Low-Speed Quiet, Quiet
     * `<= Limit`, or explicit manual/tap mute). Crossing above the Quiet-Limit speed threshold
     * MUST NOT emit `BTreqMUTE:0` while any of these reasons still requires mute.
     */
    private fun hasAnyActiveNonExemptMuteReason(
        gpsLossMuted: Boolean,
        lockoutOrAutoMuteZone: Boolean,
        isHardwareAutoMute: Boolean,
        isQuietRideHardwareMuted: Boolean,
        timedAutoMuteActive: Boolean,
        speedQuietReason: String?,
        speedThresholdMuted: Boolean,
        userMuteActive: Boolean
    ): Boolean = gpsLossMuted ||
        lockoutOrAutoMuteZone ||
        isHardwareAutoMute ||
        isQuietRideHardwareMuted ||
        timedAutoMuteActive ||
        speedQuietReason != null ||
        speedThresholdMuted ||
        userMuteActive

    private fun openPostMuteHoldoverForOutboundUnidenTx(
        capabilities: DetectorCapabilities,
        expectedMuted: Boolean,
        nowMs: Long
    ) {
        if (capabilities.adapterType != com.example.state.AdapterType.UNIDEN) return
        val hasActiveAlert = RadarAppState.activeRadarAlert.value?.let { !it.isGhostTail } == true ||
            synchronized(bogeyFreshnessLock) { activeBogeyLastSeenMs.isNotEmpty() }
        if (!hasActiveAlert) return
        com.example.uniden.RadarAdapterCoordinator.openPostMuteTxSilenceHoldover(
            expectedMuted = expectedMuted,
            nowMs = nowMs
        )
        startActiveBogeyWatchdog()
    }

    private fun dispatchAutomatedUnmuteIfAllowed(
        capabilities: DetectorCapabilities,
        signatureKey: String?,
        anyNonExemptMuteReasonActive: Boolean,
        nowMs: Long
    ): Boolean {
        if (anyNonExemptMuteReasonActive) return false
        if (!capabilities.supportsRemoteMute) return false
        if (isAutoBleMuteCooldownActive(nowMs)) return false
        com.example.uniden.RadarAdapterCoordinator.openUnmuteHardwareGraceWindow(nowMs)
        return sendActiveAdapterCommand(DetectorCommand.Unmute).also { ok ->
            if (ok) {
                openPostMuteHoldoverForOutboundUnidenTx(
                    capabilities = capabilities,
                    expectedMuted = false,
                    nowMs = nowMs
                )
                recordAutoBleMuteTransition(signatureKey, nowMs)
            }
        }
    }

    /**
     * Evaluates speed-limit / low-speed quiet auto-mute with asymmetric hysteresis (`-2 mph` to
     * enter mute once unmuted, `+3 mph` to exit mute), `2,000 ms` sustained dwell gating, and
     * `1,500 ms` automatic BLE cooldown holding so HUD, app audio, and R8w stay strictly in sync.
     *
     * Protected bands (Laser, Ka, POP) and SABRE-correlated threats are always exempt and remain
     * unmuted immediately. Applies to K, X, MRCD, and Gatso.
     */
    private fun evaluateSpeedLimitAutoMuteWithHysteresis(
        alert: UnidenAlert,
        isCorrelatedThreat: Boolean,
        speedMph: Double,
        speedLimitMph: Int?,
        settings: RadarHudSettings,
        nowMs: Long
    ): SpeedLimitMuteDecision {
        if (isCorrelatedThreat || AutoMuteIntelligenceEngine.isRadarBandProtected(alert.band)) {
            return SpeedLimitMuteDecision(isMuted = false, reason = null)
        }

        val effectiveLimitMph: Double?
        val reasonLabel: String?
        val strictLessOnOnset: Boolean
        val validLimit = speedLimitMph?.takeIf { it > 0 }
        when {
            settings.muteAllAlertsUnderSpeedLimit && validLimit != null -> {
                effectiveLimitMph = validLimit.toDouble()
                reasonLabel = "Quiet <= Speed Limit ($validLimit mph)"
                strictLessOnOnset = false
            }
            LockoutEngine.isEligibleForAutoLockout(alert.band) &&
                settings.quietBelowSpeedLimit &&
                validLimit != null -> {
                effectiveLimitMph = validLimit.toDouble()
                reasonLabel = "Quiet <= Speed Limit ($validLimit mph)"
                strictLessOnOnset = false
            }
            LockoutEngine.isEligibleForAutoLockout(alert.band) &&
                settings.lowSpeedQuietMph > 0 -> {
                effectiveLimitMph = settings.lowSpeedQuietMph.toDouble()
                reasonLabel = "Low-Speed Quiet (<${settings.lowSpeedQuietMph} mph)"
                strictLessOnOnset = true
            }
            else -> {
                effectiveLimitMph = null
                reasonLabel = null
                strictLessOnOnset = false
            }
        }

        val sigKey = bogeyFreshnessKey(alert.band, alert.frequencyMhz, alert.frequencyGhz)
        if (effectiveLimitMph == null) {
            synchronized(coordinatorStateLock) {
                if (speedLimitHysteresisState?.signatureKey == sigKey) {
                    speedLimitHysteresisState = null
                }
            }
            return SpeedLimitMuteDecision(isMuted = false, reason = null)
        }

        val safeSpeedMph = if (speedMph.isFinite()) speedMph else 0.0
        val cooldownActive = isAutoBleMuteCooldownActive(nowMs)
        return synchronized(coordinatorStateLock) {
            val existing = speedLimitHysteresisState?.takeIf { it.signatureKey == sigKey }
            if (existing == null) {
                val onsetMuted = if (strictLessOnOnset) {
                    safeSpeedMph < effectiveLimitMph
                } else {
                    safeSpeedMph <= effectiveLimitMph
                }
                speedLimitHysteresisState = SpeedLimitHysteresisState(
                    signatureKey = sigKey,
                    isMuted = onsetMuted
                )
                return@synchronized SpeedLimitMuteDecision(
                    isMuted = onsetMuted,
                    reason = if (onsetMuted) reasonLabel else null
                )
            }

            if (!existing.isMuted) {
                val enterMuteThreshold = effectiveLimitMph - SPEED_LIMIT_MUTE_ENTER_MARGIN_MPH
                if (safeSpeedMph <= enterMuteThreshold) {
                    if (existing.pendingTargetMuted != true) {
                        existing.pendingTargetMuted = true
                        existing.pendingSinceMs = nowMs
                    } else {
                        val dwellMs = (nowMs - existing.pendingSinceMs).coerceAtLeast(0L)
                        if (dwellMs >= SPEED_LIMIT_MUTE_DWELL_MS && !cooldownActive) {
                            existing.isMuted = true
                            existing.pendingTargetMuted = null
                            existing.pendingSinceMs = 0L
                        }
                    }
                } else {
                    existing.pendingTargetMuted = null
                    existing.pendingSinceMs = 0L
                }
            } else {
                val exitMuteThreshold = effectiveLimitMph + SPEED_LIMIT_MUTE_EXIT_MARGIN_MPH
                if (safeSpeedMph >= exitMuteThreshold) {
                    if (existing.pendingTargetMuted != false) {
                        existing.pendingTargetMuted = false
                        existing.pendingSinceMs = nowMs
                    } else {
                        val dwellMs = (nowMs - existing.pendingSinceMs).coerceAtLeast(0L)
                        if (dwellMs >= SPEED_LIMIT_MUTE_DWELL_MS && !cooldownActive) {
                            existing.isMuted = false
                            existing.pendingTargetMuted = null
                            existing.pendingSinceMs = 0L
                        }
                    }
                } else {
                    existing.pendingTargetMuted = null
                    existing.pendingSinceMs = 0L
                }
            }

            SpeedLimitMuteDecision(
                isMuted = existing.isMuted,
                reason = if (existing.isMuted) reasonLabel else null
            )
        }
    }

    /**
     * Directly reconciles a live Uniden priority bogey/alert's `6EB675AB` `field[7]` mute code
     * (`2..6` muted, `1` unmuted — preserving `LASER && hardwareMuteCode == 6` unmuted while
     * honoring `LASER && hardwareMuteCode == 2`) into app audio suppression and HUD mute state
     * even when ZERO `RDrptMUTE` packets arrive on `5987B4EF`.
     */
    internal fun reconcileField7HardwareMuteState(
        band: RadarBand,
        hardwareMuteCode: Int?,
        isMutedFlag: Boolean,
        hasConflictingUnmutedThreat: Boolean,
        nowMs: Long
    ) {
        Companion.reconcileField7HardwareMuteState(
            band = band,
            hardwareMuteCode = hardwareMuteCode,
            isMutedFlag = isMutedFlag,
            hasConflictingUnmutedThreat = hasConflictingUnmutedThreat,
            nowMs = nowMs
        ) { muted ->
            handleHardwareMuteTransition(muted, nowMs = nowMs)
        }
    }

    /**
     * Reconciles incoming hardware mute state changes (`5987B4EF` `RDrptMUTE` and `6EB675AB`
     * `field[7]` `1 <-> 2`) into app audio suppression, session mute state, and HUD state without
     * echoing an outbound `BTreqMUTE` write back to the detector.
     */
    fun handleHardwareMuteTransition(
        hardwareMuted: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (hardwareMuted) {
            if (!com.example.uniden.RadarAdapterCoordinator.isHardwareDetectorMuted()) {
                return
            }
            if (!com.example.uniden.RadarAdapterCoordinator.isExplicitUserMuteActive(nowMs) &&
                com.example.uniden.RadarAdapterCoordinator.hasConflictingUnmutedPriorityBogey(
                    RadarAppState.activeNormalizedBogeys.value
                )
            ) {
                return
            }
            synchronized(coordinatorStateLock) {
                sessionManager.updateActiveSessionMuteState(true)
            }
            audioManager.silenceRadarSpeech()
            val activeAlert = RadarAppState.activeRadarAlert.value
            if (activeAlert != null && !activeAlert.isGhostTail) {
                if (RadarAppState.activeAlertSuppressionReason.value.isNullOrBlank()) {
                    val resolvedReasonLabel = formatHardwareMuteReasonLabel(
                        RadarAppState.detectorHardwareMuteReason.value ?: resolveHardwareMuteReason(activeAlert)
                    )
                    RadarAppState.updateRfIntelligence(
                        bogeys = maxOf(RadarAppState.activeBogeyCount.value, 1),
                        instantOn = activeAlert.isInstantOnHit,
                        suppressionReason = resolvedReasonLabel
                    )
                }
                onActiveRadarVisualChanged()
            }
            return
        }

        if (RadarAppState.r8Muted.value || com.example.uniden.RadarAdapterCoordinator.isManualMuteLatched()) {
            return
        }
        synchronized(coordinatorStateLock) {
            sessionManager.updateActiveSessionMuteState(false)
            hardwareMutedBySpeedSuppressionAlertId = null
            hardwareMutedBySpeedSuppressionBand = null
            lastSpeedQuietMuteAlertId = null
            speedLimitHysteresisState?.let {
                it.isMuted = false
                it.pendingTargetMuted = null
                it.pendingSinceMs = 0L
            }
            resetMuteReasonLatchLocked()
        }
        val activeAlert = RadarAppState.activeRadarAlert.value
        if (RadarAppState.activeAlertSuppressionReason.value == "Detector Muted") {
            RadarAppState.updateRfIntelligence(
                bogeys = RadarAppState.activeBogeyCount.value,
                instantOn = activeAlert?.isInstantOnHit == true,
                suppressionReason = null
            )
        }
        if (activeAlert != null) {
            onActiveRadarVisualChanged()
        }
    }

    private fun dispatchHardwareMuteIfNeeded(
        alertId: String,
        isHardwareMuted: Boolean,
        capabilities: DetectorCapabilities,
        isLockout: Boolean,
        reasonLabel: String,
        nowMs: Long,
        isQuietRideMuted: Boolean = false,
        hardwareMuteCode: Int? = null,
        signatureKey: String? = null,
        band: RadarBand? = null
    ): Boolean {
        val isUnidenAdapter = capabilities.adapterType == com.example.state.AdapterType.UNIDEN
        val isPostMuteHoldoverActive = isUnidenAdapter &&
            com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(nowMs)
        val lastAutoTxAtMs = synchronized(coordinatorStateLock) { lastAutoBleMuteTxAtMs }
        val isField7AudibleLockoutRetry = isLockout &&
            band != null &&
            shouldRetryAppSuppressionBleMute(
                band = band,
                hardwareMuteCode = hardwareMuteCode,
                isUnidenAdapter = isUnidenAdapter,
                supportsRemoteMute = capabilities.supportsRemoteMute,
                isPostMuteHoldoverActive = isPostMuteHoldoverActive,
                nowMs = nowMs,
                lastAutoBleMuteTxAtMs = lastAutoTxAtMs,
                isAllowedByGarageRule = false
            )
        if (isHardwareMuted ||
            isQuietRideMuted ||
            com.example.uniden.RadarAdapterCoordinator.isHardwareReportedMutedCode(hardwareMuteCode) ||
            (!isField7AudibleLockoutRetry && com.example.uniden.RadarAdapterCoordinator.isHardwareDetectorMuted()) ||
            com.example.uniden.RadarAdapterCoordinator.isPriorityAlertQuietRideMuted() ||
            !capabilities.supportsRemoteMute ||
            isPostMuteHoldoverActive
        ) {
            return false
        }
        if (isAutoBleMuteCooldownActive(nowMs)) {
            return false
        }
        val activeBandForSpeedTracking = if (!isLockout) {
            RadarAppState.activeRadarAlert.value?.band
        } else {
            null
        }
        val shouldDispatch = synchronized(coordinatorStateLock) {
            val isNewAlert: Boolean
            val elapsedMs: Long
            if (isLockout) {
                isNewAlert = lastAutoLockoutMuteAlertId != alertId
                elapsedMs = nowMs - lastAutoLockoutMuteAtMs
            } else {
                isNewAlert = lastSpeedQuietMuteAlertId != alertId
                elapsedMs = nowMs - lastSpeedQuietMuteAtMs
            }
            if (!isField7AudibleLockoutRetry && !isNewAlert && elapsedMs <= 15_000L) {
                false
            } else {
                if (isLockout) {
                    lastAutoLockoutMuteAtMs = nowMs
                    lastAutoLockoutMuteAlertId = alertId
                } else {
                    lastSpeedQuietMuteAtMs = nowMs
                    lastSpeedQuietMuteAlertId = alertId
                    hardwareMutedBySpeedSuppressionAlertId = alertId
                    hardwareMutedBySpeedSuppressionBand = activeBandForSpeedTracking
                }
                true
            }
        }
        if (!shouldDispatch) return false
        if (isLockout) {
            RadarAppState.startAutoMuteHold(VoiceAlertPolicy.MAX_MUTE_DURATION_MS, nowMs)
        }
        val sent = sendActiveAdapterCommand(DetectorCommand.Mute)
        if (sent) {
            openPostMuteHoldoverForOutboundUnidenTx(
                capabilities = capabilities,
                expectedMuted = true,
                nowMs = nowMs
            )
            synchronized(coordinatorStateLock) {
                sessionManager.updateActiveSessionMuteState(true)
            }
            recordAutoBleMuteTransition(signatureKey, nowMs)
        }
        val logTag = if (isLockout) "LOCKOUT" else "QUIET MUTE"
        RadarAppState.appendLog(logTag, "Auto-muted detector via $reasonLabel (BLE TX=${if (sent) "OK" else "queued"})")
        return sent
    }

    private fun formatEncounterBandAndFrequency(encounter: AlertEncounter): String {
        val freqGhz = encounter.frequencyGhz ?: encounter.frequencyMhz?.let { Bogey.mhzToGhz(it) }
        return if (freqGhz != null && freqGhz.isFinite() && freqGhz > 0.0) {
            String.format(java.util.Locale.US, "%s %.3f GHz", encounter.band.displayName, freqGhz)
        } else {
            encounter.band.displayName
        }
    }

    /**
     * Increments the SESSION band counter (`MRCD`, `K`, `Ka`, `X`, `Laser`) exactly ONCE per
     * distinct non-BSM radar encounter — including GPS-locked-out (`hardwareMuteCode == 4` or
     * app GPS lockout), Quiet-Ride (`hardwareMuteCode == 6`), weak-signal, and short passes —
     * while suppressing duplicate increments across continuous packets of the same encounter.
     */
    private fun recordNonBsmSessionRadarHit(
        alert: UnidenAlert,
        location: Location?,
        speedMph: Double,
        nowMs: Long,
        markEncounterTracker: Boolean
    ): Boolean {
        if (alert.isJunked) return false
        val freqMhz = alert.frequencyMhz ?: Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        val resolvedBand = resolveBandForFrequencyMhz(alert.band, freqMhz)
        val sigKey = RadarSignalIntelligence.frequencyKeyMhz(resolvedBand, freqMhz)
        val isStationary = speedMph.isFinite() && speedMph < SESSION_HIT_STATIONARY_SPEED_MPH
        val continuityGapMs = if (isStationary) SESSION_HIT_STATIONARY_GAP_MS else SESSION_HIT_CONTINUITY_GAP_MS

        var mintedEncounterKey: String? = null
        synchronized(sessionHitLock) {
            val currentTripStartMs = RadarAppState.activeTrip.value.startedAtMs
            if (sessionHitTripStartedAtMs >= 0L && currentTripStartMs != sessionHitTripStartedAtMs) {
                activeSessionRadarEncounters.clear()
            }
            sessionHitTripStartedAtMs = currentTripStartMs

            val pruneWindowMs = maxOf(continuityGapMs, SESSION_HIT_STATIONARY_GAP_MS)
            activeSessionRadarEncounters.removeAll { record ->
                val ageMs = nowMs - record.lastSeenMs
                ageMs < 0L || ageMs > pruneWindowMs
            }

            val existing = activeSessionRadarEncounters.firstOrNull { record ->
                if (record.band != resolvedBand) return@firstOrNull false
                val gapMs = nowMs - record.lastSeenMs
                if (gapMs !in 0L..continuityGapMs) return@firstOrNull false
                if (resolvedBand == RadarBand.LASER) return@firstOrNull true
                if (record.sigKey == sigKey) return@firstOrNull true
                val recMhz = record.frequencyMhz
                recMhz != null && freqMhz != null && abs(recMhz - freqMhz) <= SESSION_HIT_FREQ_TOLERANCE_MHZ
            }

            if (existing != null) {
                existing.lastSeenMs = nowMs
                if (freqMhz != null && freqMhz > 0) {
                    existing.frequencyMhz = freqMhz
                }
            } else {
                val encounterKey = "session_${sigKey}_${++sessionHitSequence}"
                activeSessionRadarEncounters.add(
                    ActiveSessionHitRecord(
                        encounterKey = encounterKey,
                        sigKey = sigKey,
                        band = resolvedBand,
                        frequencyMhz = freqMhz,
                        firstSeenMs = nowMs,
                        lastSeenMs = nowMs
                    )
                )
                mintedEncounterKey = encounterKey
            }
        }

        if (markEncounterTracker) {
            synchronized(coordinatorStateLock) {
                encounterTracker.markActiveSessionCountedInTrip(
                    band = resolvedBand,
                    frequencyMhz = freqMhz
                )
            }
        }

        val newKey = mintedEncounterKey ?: return false
        val alertForLabel = if (resolvedBand != alert.band) alert.copy(band = resolvedBand) else alert
        RadarAppState.updateActiveTrip(
            tripTracker.onRadarAlert(
                alertKey = newKey,
                band = resolvedBand,
                nowMs = nowMs,
                lat = location?.latitude,
                lng = location?.longitude,
                label = formatBandAndFrequency(alertForLabel),
                frequencyMhz = freqMhz,
                speedMph = speedMph
            )
        )
        val startMuteTag = if (alertForLabel.isMuted) " [MUTED]" else ""
        RadarAppState.appendLog(
            "R8 ALERT",
            "START ${formatBandAndFrequency(alertForLabel)} • ${alertForLabel.direction.displayName} • " +
                "S${alertForLabel.signalBars}/${alertForLabel.maxBars} • " +
                "${String.format(java.util.Locale.US, "%.0f", speedMph.coerceAtLeast(0.0))} mph$startMuteTag"
        )
        synchronized(sessionHitLock) {
            sessionHitTripStartedAtMs = RadarAppState.activeTrip.value.startedAtMs
        }
        return true
    }

    private fun hasRecentSessionRadarHit(
        band: RadarBand,
        frequencyMhz: Int?,
        referenceMs: Long
    ): Boolean {
        val sigKey = RadarSignalIntelligence.frequencyKeyMhz(band, frequencyMhz)
        return synchronized(sessionHitLock) {
            activeSessionRadarEncounters.any { record ->
                if (record.band != band) return@any false
                val ageMs = abs(referenceMs - record.lastSeenMs)
                if (ageMs > SESSION_HIT_STATIONARY_GAP_MS) return@any false
                if (band == RadarBand.LASER) return@any true
                if (record.sigKey == sigKey) return@any true
                val recMhz = record.frequencyMhz
                recMhz != null && frequencyMhz != null && abs(recMhz - frequencyMhz) <= SESSION_HIT_FREQ_TOLERANCE_MHZ
            }
        }
    }

    private fun clearActiveSessionRadarEncounters() {
        synchronized(sessionHitLock) {
            activeSessionRadarEncounters.clear()
        }
    }

    /**
     * Keeps active session radar continuity records alive across post-mute TX silence holdover
     * (`0&0&0&0` absorption) so resuming muted packets from the same pass never double-count.
     */
    private fun refreshActiveSessionRadarHitsForHoldover(nowMs: Long) {
        val heldAlert = RadarAppState.activeRadarAlert.value?.takeIf { !it.isGhostTail }
        val heldFreqMhz = heldAlert?.let { it.frequencyMhz ?: Bogey.normalizeGhzToMhz(it.frequencyGhz) }
        val heldBand = heldAlert?.let { resolveBandForFrequencyMhz(it.band, heldFreqMhz) }
        synchronized(sessionHitLock) {
            activeSessionRadarEncounters.forEach { record ->
                val matchesHeld = heldBand != null &&
                    record.band == heldBand &&
                    (heldBand == RadarBand.LASER ||
                        record.frequencyMhz == null ||
                        heldFreqMhz == null ||
                        abs(record.frequencyMhz!! - heldFreqMhz) <= SESSION_HIT_FREQ_TOLERANCE_MHZ)
                val withinHoldoverAge = (nowMs - record.lastSeenMs) in 0L..SESSION_HIT_CONTINUITY_GAP_MS
                if ((matchesHeld || heldBand == null) && withinHoldoverAge && nowMs > record.lastSeenMs) {
                    record.lastSeenMs = nowMs
                }
            }
        }
    }

    /**
     * Reconciles finalized non-BSM radar encounters into `TripSessionTracker` as a safety net
     * if an encounter finalized without being counted live, while guaranteeing zero double-counts
     * and continuing to exclude BSM-filtered and detector-junked falses.
     */
    private fun reconcileCompletedEncounterWithTripSession(
        encounter: AlertEncounter,
        autoMuteZones: List<AutoMuteZoneEntity> = lastCachedAutoMuteZones
    ) {
        if (encounter.isBsmFlagged || encounter.isJunked) return
        val resolvedBand = resolveBandForFrequencyMhz(encounter.band, encounter.frequencyMhz)
        if (GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                state = RadarAppState.gpsLossMuteState.value,
                band = resolvedBand,
                settings = RadarAppState.settings.value
            )
        ) return
        val alreadyCounted = synchronized(coordinatorStateLock) {
            encounterTracker.markAndCheckAlreadyCountedInTrip(encounter.id)
        }
        if (alreadyCounted) {
            return
        }
        val referenceMs = encounter.endedAtMs.takeIf { it > 0L } ?: clockMs()
        if (hasRecentSessionRadarHit(resolvedBand, encounter.frequencyMhz, referenceMs)) {
            return
        }
        RadarAppState.updateActiveTrip(
            tripTracker.onRadarAlert(
                alertKey = encounter.id,
                band = resolvedBand,
                nowMs = referenceMs,
                lat = encounter.lat,
                lng = encounter.lng,
                label = formatEncounterBandAndFrequency(encounter),
                frequencyMhz = encounter.frequencyMhz,
                speedMph = encounter.speedMph
            )
        )
    }

    private fun deliverCompletedEncounter(
        encounter: AlertEncounter,
        onCompletedEncounter: (AlertEncounter) -> Unit,
        autoMuteZones: List<AutoMuteZoneEntity> = lastCachedAutoMuteZones
    ) {
        if (!encounter.isJunked) {
            val durSec = ((encounter.endedAtMs - encounter.startedAtMs).coerceAtLeast(0L) + 500L) / 1000L
            val bsmTag = if (encounter.isBsmFlagged) " [BSM]" else ""
            RadarAppState.appendLog(
                "R8 ALERT",
                "PEAK ${formatEncounterBandAndFrequency(encounter)} • S${encounter.peakBars}/8 • dur=${durSec}s$bsmTag"
            )
        }
        reconcileCompletedEncounterWithTripSession(encounter, autoMuteZones)
        onCompletedEncounter(encounter)
    }

    /**
     * Schedules a post-clear encounter finalization aligned with [AlertEncounterTracker.IDLE_FLUSH_MS]
     * (`4,000 ms`) using [clockMs], deferring while a Uniden post-mute TX silence holdover is active
     * so mid-pass muted Ka passes never stay unfinalized after `0&0&0&0` or prematurely flush mid-gap.
     */
    private fun scheduleEncounterClearFlush(
        scheduledAtMs: Long,
        onCompletedEncounter: (AlertEncounter) -> Unit
    ) {
        val hasActiveEncounter = synchronized(coordinatorStateLock) {
            encounterTracker.hasActiveSession()
        }
        if (!hasActiveEncounter) return
        if (encounterFlushJob?.isActive == true) return
        encounterFlushJob = scope.launch {
            delay(AlertEncounterTracker.IDLE_FLUSH_MS)
            var flushNowMs = maxOf(clockMs(), scheduledAtMs + AlertEncounterTracker.IDLE_FLUSH_MS)
            val isUniden = RadarAppState.activeDetectorCapabilities.value.adapterType == com.example.state.AdapterType.UNIDEN
            if (isUniden && com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(flushNowMs)) {
                delay(POST_MUTE_TX_SILENCE_HOLDOVER_MS)
                flushNowMs = maxOf(clockMs(), flushNowMs + POST_MUTE_TX_SILENCE_HOLDOVER_MS)
                if (com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(flushNowMs)) {
                    return@launch
                }
            }
            val weakThreshold = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
            val completed = synchronized(coordinatorStateLock) {
                encounterTracker.flushIfIdle(
                    nowMs = flushNowMs,
                    weakSignalThresholdTen = weakThreshold
                )
            }
            completed?.let { deliverCompletedEncounter(it, onCompletedEncounter) }
        }
    }

    val currentSessionState: RadarSessionState
        get() = synchronized(coordinatorStateLock) { sessionManager.currentState }

    private fun bogeyFreshnessKey(band: RadarBand, frequencyMhz: Int?, frequencyGhz: Double?): String {
        val normalizedMhz = frequencyMhz ?: Bogey.normalizeGhzToMhz(frequencyGhz)
        return RadarSignalIntelligence.frequencyKeyMhz(band, normalizedMhz)
    }

    private fun recordActiveBogeySeen(
        band: RadarBand,
        frequencyMhz: Int?,
        frequencyGhz: Double?,
        nowMs: Long,
        normalizedBogey: Bogey? = null
    ) {
        val key = bogeyFreshnessKey(band, frequencyMhz, frequencyGhz)
        synchronized(bogeyFreshnessLock) {
            activeBogeyLastSeenMs[key] = nowMs
            if (normalizedBogey != null) {
                activeNormalizedBogeysByKey[key] = normalizedBogey
            }
        }
        startActiveBogeyWatchdog()
    }

    private fun clearTrackedActiveBogeyMap() {
        synchronized(bogeyFreshnessLock) {
            activeBogeyLastSeenMs.clear()
            activeNormalizedBogeysByKey.clear()
        }
    }

    private fun startActiveBogeyWatchdog() {
        if (activeBogeyWatchdogJob?.isActive == true) return
        activeBogeyWatchdogJob = scope.launch {
            while (isActive) {
                delay(ACTIVE_BOGEY_WATCHDOG_POLL_MS)
                val hasTracked = synchronized(bogeyFreshnessLock) { activeBogeyLastSeenMs.isNotEmpty() }
                val liveAlert = RadarAppState.activeRadarAlert.value
                val hasLiveNonGhostAlert = liveAlert != null && !liveAlert.isGhostTail
                if (!hasTracked && !hasLiveNonGhostAlert) {
                    break
                }
                sweepStaleActiveBogeys(clockMs())
                val stillTracked = synchronized(bogeyFreshnessLock) { activeBogeyLastSeenMs.isNotEmpty() }
                val stillLive = RadarAppState.activeRadarAlert.value?.let { !it.isGhostTail } == true
                if (!stillTracked && !stillLive) {
                    break
                }
            }
            activeBogeyWatchdogJob = null
        }
    }

    /**
     * Expires any active bogey that has not been refreshed within [ACTIVE_BOGEY_STALENESS_MS] (2,800 ms),
     * running independently of the 5-second BLE connection watchdog. When all active bogeys expire,
     * clears `activeRadarAlert`, resets `ActiveThreatUiState` radar state to idle, and immediately clears
     * alert-scoped mute/suppression states (`<= LIMIT`, `LOCKOUT`, `AUTO-MUTE`, `LOW SPEED`, `LOW BAR`,
     * `BSM`, `DETECTOR`) while preserving explicit manual user mute independently.
     */
    fun sweepStaleActiveBogeys(nowMs: Long = clockMs()): Boolean {
        val activeAlert = RadarAppState.activeRadarAlert.value
        val isActiveGhostTail = synchronized(coordinatorStateLock) { sessionManager.isGhostTailActive } &&
            activeAlert?.isGhostTail == true
        if (!isActiveGhostTail &&
            RadarAppState.activeDetectorCapabilities.value.adapterType == com.example.state.AdapterType.UNIDEN &&
            com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(nowMs)
        ) {
            return false
        }
        val weakThreshold = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
        val completedCallback = lastCompletedEncounterCallback
        val hadAnyTracked: Boolean
        val expiredKeys = mutableListOf<String>()
        val remainingNormalized: List<Bogey>
        val remainingCount: Int
        val liveAlertStaleWithoutEntry: Boolean
        var didFullClear = false
        var flushedCompletedEncounter: AlertEncounter? = null

        // Atomic check-then-act under strict lock order (bogeyFreshnessLock -> coordinatorStateLock):
        // re-validate activeBogeyLastSeenMs.isEmpty() immediately before resetting in-memory session state
        // so a concurrently arriving live bogey can never be wiped out, then release ALL locks before
        // publishing RadarAppState updates, UI visual callbacks, or encounter delivery.
        synchronized(bogeyFreshnessLock) {
            hadAnyTracked = activeBogeyLastSeenMs.isNotEmpty()
            val it = activeBogeyLastSeenMs.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if ((nowMs - entry.value) > ACTIVE_BOGEY_STALENESS_MS) {
                    expiredKeys.add(entry.key)
                    activeNormalizedBogeysByKey.remove(entry.key)
                    it.remove()
                }
            }
            remainingCount = activeBogeyLastSeenMs.size
            remainingNormalized = activeNormalizedBogeysByKey.values.toList()
            liveAlertStaleWithoutEntry = activeAlert != null &&
                !activeAlert.isGhostTail &&
                remainingCount == 0 &&
                (nowMs - activeAlert.timestampMs) > ACTIVE_BOGEY_STALENESS_MS

            if (activeBogeyLastSeenMs.isEmpty() &&
                (hadAnyTracked || liveAlertStaleWithoutEntry) &&
                !isActiveGhostTail
            ) {
                synchronized(coordinatorStateLock) {
                    if (!(sessionManager.isGhostTailActive && activeAlert?.isGhostTail == true)) {
                        sessionManager.reset()
                        clearAlertHardwareMuteTrackingLocked()
                        recentBogeyWindow.clear()
                        splitAutoMuteTracker.reset()
                        if (completedCallback != null) {
                            flushedCompletedEncounter = encounterTracker.flushIfIdle(
                                nowMs = nowMs + AlertEncounterTracker.IDLE_FLUSH_MS,
                                weakSignalThresholdTen = weakThreshold
                            )
                        }
                        didFullClear = true
                    }
                }
            }
        }

        if (expiredKeys.isEmpty() && !liveAlertStaleWithoutEntry) {
            return false
        }

        if (!isActiveGhostTail) {
            RadarAppState.updateActiveNormalizedBogeys(remainingNormalized)
            RadarAppState.pruneTrackedBogeys(nowMs, ttlMs = ACTIVE_BOGEY_STALENESS_MS)
        }

        if (didFullClear) {
            cancelGhostTailTicker()
            val newBogeyArrivedAfterRelease = synchronized(bogeyFreshnessLock) {
                activeBogeyLastSeenMs.isNotEmpty()
            }
            if (!newBogeyArrivedAfterRelease) {
                RadarAppState.clearAlertScopedMuteAndSuppressionStates(nowMs)
                RadarAppState.updateActiveRadarAlert(null)
                RadarAppState.updateActiveThreatUiState(
                    RadarAppState.activeThreatUiState.value.withoutActiveRadar(nowMs)
                )
                onActiveRadarVisualChanged()
            }
            if (flushedCompletedEncounter != null && completedCallback != null) {
                deliverCompletedEncounter(flushedCompletedEncounter!!, completedCallback)
            }
            return true
        }

        if (expiredKeys.isNotEmpty() && !isActiveGhostTail) {
            if (remainingNormalized.none { !it.isJunked && it.band == RadarBand.LASER }) {
                RadarAppState.clearTransientLaserJammerState()
            }
            onActiveRadarVisualChanged()
        }
        return expiredKeys.isNotEmpty()
    }

    /**
     * Processes a normalized [Bogey] frame from a [com.example.uniden.RadarDetectorAdapter],
     * filtering out any `isJunked == true` bogey before Heatmap logging, Risk Score, or AutoMute
     * candidate generation, and routing the priority bogey through the capability-aware pipeline.
     */
    fun handleBogeyFrame(
        bogeys: List<Bogey>,
        cachedAutoMuteZones: List<AutoMuteZoneEntity>,
        cachedLockoutRules: List<GeoLockoutRule> = emptyList(),
        capabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
        nowMs: Long = clockMs(),
        onCompletedEncounter: (AlertEncounter) -> Unit
    ) {
        lastCompletedEncounterCallback = onCompletedEncounter
        syncLockoutCacheConnectionLifecycle()
        val bandReconciledBogeys = bogeys.map { b ->
            val freqMhz = b.frequencyMhz ?: Bogey.normalizeGhzToMhz(b.frequencyGhz)
            val resolvedBand = resolveBandForFrequencyMhz(b.band, freqMhz)
            val withBand = if (resolvedBand != b.band) b.copy(band = resolvedBand) else b
            val laserSafe = if (withBand.band == RadarBand.LASER && withBand.hardwareMuteCode == 6) {
                withBand.copy(isMuted = false, hardwareMuteCode = null)
            } else {
                withBand
            }
            applyReturningLockoutAntiFlashToBogey(laserSafe, nowMs)
        }
        val validBogeys = com.example.uniden.RadarAdapterCoordinator
            .reconcileMixedMutePriorityOrder(bandReconciledBogeys.filterNot { it.isJunked })
        if (validBogeys.isEmpty() &&
            capabilities.adapterType == com.example.state.AdapterType.UNIDEN &&
            com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(nowMs)
        ) {
            val hasHeldLiveAlert = RadarAppState.activeRadarAlert.value?.let { !it.isGhostTail } == true ||
                synchronized(bogeyFreshnessLock) { activeBogeyLastSeenMs.isNotEmpty() }
            if (hasHeldLiveAlert) {
                refreshActiveSessionRadarHitsForHoldover(nowMs)
                startActiveBogeyWatchdog()
                return
            }
        }
        if (validBogeys.isNotEmpty() &&
            capabilities.adapterType == com.example.state.AdapterType.UNIDEN &&
            com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(nowMs)
        ) {
            val expectedMuted = com.example.uniden.RadarAdapterCoordinator.getPostMuteTxHoldoverExpectedMuted(nowMs)
            val candidatePrimary = validBogeys.firstOrNull { it.isPriority } ?: validBogeys.first()
            val primaryReportedMuted = !(candidatePrimary.band == RadarBand.LASER && candidatePrimary.hardwareMuteCode == 6) &&
                (candidatePrimary.isMuted ||
                    com.example.uniden.RadarAdapterCoordinator.isHardwareReportedMutedCode(candidatePrimary.hardwareMuteCode))
            if (expectedMuted == null || primaryReportedMuted == expectedMuted) {
                com.example.uniden.RadarAdapterCoordinator.clearPostMuteTxSilenceHoldover()
            }
        }
        reconcileLaserJammerStateFromBogeys(validBogeys)
        val presentTrackedKeys = HashSet<String>(validBogeys.size)
        if (validBogeys.isEmpty()) {
            clearTrackedActiveBogeyMap()
        } else {
            val presentKeys = HashSet<String>(validBogeys.size)
            synchronized(bogeyFreshnessLock) {
                validBogeys.forEach { b ->
                    val freqMhz = b.frequencyMhz ?: Bogey.normalizeGhzToMhz(b.frequencyGhz)
                    val key = bogeyFreshnessKey(b.band, b.frequencyMhz, b.frequencyGhz)
                    presentKeys.add(key)
                    presentTrackedKeys.add(RadarSignalIntelligence.frequencyKeyMhz(b.band, freqMhz))
                    activeBogeyLastSeenMs[key] = nowMs
                    activeNormalizedBogeysByKey[key] = b
                }
                // Drop bogeys no longer present in this complete frame once past staleness TTL
                val it = activeBogeyLastSeenMs.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next()
                    if (entry.key !in presentKeys && (nowMs - entry.value) > ACTIVE_BOGEY_STALENESS_MS) {
                        activeNormalizedBogeysByKey.remove(entry.key)
                        it.remove()
                    }
                }
            }
            val isGhostTailActive = synchronized(coordinatorStateLock) { sessionManager.isGhostTailActive }
            if (!isGhostTailActive) {
                RadarAppState.reconcileTrackedBogeysForCompleteFrame(presentKeys = presentTrackedKeys)
            }
            startActiveBogeyWatchdog()
        }
        RadarAppState.updateActiveNormalizedBogeys(validBogeys)
        val hasConflictingUnmuted = com.example.uniden.RadarAdapterCoordinator
            .hasConflictingUnmutedPriorityBogey(validBogeys)
        if (!com.example.uniden.RadarAdapterCoordinator.isExplicitUserMuteActive(nowMs) &&
            hasConflictingUnmuted
        ) {
            RadarAppState.updateDetectorHardwareMuteReason(null)
            if (RadarAppState.r8Muted.value || com.example.uniden.RadarAdapterCoordinator.isHardwareDetectorMuted()) {
                com.example.uniden.RadarAdapterCoordinator.syncHardwareMuteState(false, nowMs = nowMs)
            }
        }
        val junked = bandReconciledBogeys.filter { it.isJunked }
        if (junked.isNotEmpty()) {
            synchronized(coordinatorStateLock) {
                for (junk in junked) {
                    encounterTracker.markActiveSessionAsBsm(junk.band)
                }
            }
        }
        val primary = validBogeys.firstOrNull { it.isPriority } ?: validBogeys.firstOrNull()
        if (primary != null && capabilities.adapterType == com.example.state.AdapterType.UNIDEN) {
            reconcileField7HardwareMuteState(
                band = primary.band,
                hardwareMuteCode = primary.hardwareMuteCode,
                isMutedFlag = primary.isMuted,
                hasConflictingUnmutedThreat = hasConflictingUnmuted,
                nowMs = nowMs
            )
        }
        // Keep secondary concurrent bogeys (Slots 2..4, e.g. simultaneous Ka + K) tracked alongside
        // Slot 1 with their own band labels, BSM/lockout gating, and session band counter attribution.
        if (validBogeys.size > 1) {
            val loc = RadarAppState.currentLocation.value
            val speedMph = RadarAppState.currentSpeedMph.value
            val settings = RadarAppState.settings.value
            val xBandMinBars = settings.clampedXBandMinAlertBars
            val gpsLossState = RadarAppState.gpsLossMuteState.value
            val rawSabreAlertsForSecondary = RadarAppState.rawSabreAlerts.value
            validBogeys.forEach { b ->
                if (b === primary) return@forEach
                val dir = if (capabilities.supportsArrows) b.direction else RadarDirection.UNKNOWN
                val freqMhz = b.frequencyMhz ?: Bogey.normalizeGhzToMhz(b.frequencyGhz)
                val secondaryAlert = bogeyToEnrichedUnidenAlert(b, capabilities, nowMs)
                if (SessionManager.isXBandBelowThreshold(secondaryAlert, xBandMinBars)) {
                    return@forEach
                }
                val bsmEval = if (b.band != RadarBand.LASER) {
                    synchronized(coordinatorStateLock) {
                        controller.evaluateBsm(
                            alert = secondaryAlert,
                            location = loc,
                            speedMph = speedMph,
                            settings = settings,
                            sabreAlerts = rawSabreAlertsForSecondary,
                            nowMs = nowMs
                        )
                    }
                } else {
                    null
                }
                val trackedKey = RadarSignalIntelligence.frequencyKeyMhz(b.band, freqMhz)
                if (bsmEval?.isLikelyBsm == true) {
                    RadarAppState.upsertTrackedBogey(
                        bogey = TrackedBogey(
                            key = trackedKey,
                            alertId = b.id,
                            band = b.band,
                            frequencyGhz = b.frequencyGhz,
                            direction = dir,
                            signalBars = b.signalStrength,
                            maxBars = 8,
                            status = BogeyTelemetryStatus.BSM,
                            detailLabel = bsmEval.matchedManufacturer?.displayName?.let { "$it BSM" } ?: "K-Band BSM",
                            isPriority = false,
                            lastSeenMs = nowMs
                        ),
                        nowMs = nowMs
                    )
                    return@forEach
                }
                val matchedSecondaryLockout = settings.autoLockoutsEnabled &&
                    !AutoMuteIntelligenceEngine.isRadarBandProtected(b.band) &&
                    (
                        AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
                            alert = secondaryAlert,
                            location = loc,
                            zones = cachedAutoMuteZones,
                            capabilities = capabilities,
                            speedMph = speedMph
                        ) != null || (
                            cachedLockoutRules.isNotEmpty() && loc != null &&
                                LockoutEngine.findMatchingLockout(
                                    alert = secondaryAlert,
                                    location = loc,
                                    lockouts = cachedLockoutRules,
                                    capabilities = capabilities,
                                    speedMph = speedMph
                                ) != null
                            )
                        )
                val gunHint = if (b.band == RadarBand.LASER) {
                    b.laserGunName?.takeIf { it.isNotBlank() }
                } else {
                    RadarSignalIntelligence.identifyGunFamilyHintMhz(b.band, freqMhz)
                }
                val secondaryHwReason = resolveHardwareMuteReason(secondaryAlert)
                val isSecondaryHwLockout = b.band != RadarBand.LASER &&
                    (secondaryAlert.hardwareMuteCode == 3 || secondaryHwReason == RadarMuteReason.LOCKOUT)
                val secondaryStatus = when {
                    matchedSecondaryLockout || isSecondaryHwLockout -> BogeyTelemetryStatus.LOCKED_OUT
                    secondaryAlert.isMuted -> BogeyTelemetryStatus.MUTED
                    else -> BogeyTelemetryStatus.LIVE_THREAT
                }
                val secondaryDetail = when {
                    matchedSecondaryLockout -> "GPS Lockout"
                    isSecondaryHwLockout -> "Detector Lockout"
                    secondaryAlert.isMuted -> {
                        val muteLabel = formatHardwareMuteReasonLabel(secondaryHwReason)
                        listOfNotNull(gunHint, muteLabel).joinToString(" • ").ifBlank { muteLabel }
                    }
                    else -> gunHint
                }
                RadarAppState.upsertTrackedBogey(
                    bogey = TrackedBogey(
                        key = trackedKey,
                        alertId = b.id,
                        band = b.band,
                        frequencyGhz = b.frequencyGhz,
                        direction = dir,
                        signalBars = b.signalStrength,
                        maxBars = 8,
                        status = secondaryStatus,
                        detailLabel = secondaryDetail,
                        isPriority = false,
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs
                )
                val secondaryGpsLossMuted = GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                    state = gpsLossState,
                    band = secondaryAlert.band,
                    settings = settings
                )
                if (!secondaryGpsLossMuted) {
                    recordNonBsmSessionRadarHit(
                        alert = secondaryAlert,
                        location = loc,
                        speedMph = speedMph,
                        nowMs = nowMs,
                        markEncounterTracker = false
                    )
                }
            }
        }
        val normalizedAlert = primary?.let { b ->
            bogeyToEnrichedUnidenAlert(b, capabilities, nowMs)
        }
        handleAlertInternal(
            alert = normalizedAlert,
            cachedAutoMuteZones = cachedAutoMuteZones,
            cachedLockoutRules = cachedLockoutRules,
            capabilities = capabilities,
            nowMs = nowMs,
            isPriority = primary?.isPriority == true,
            frameBogeyCount = validBogeys.size,
            skipReturningLockoutCache = true,
            skipLaserJammerReconcile = true,
            skipField7MuteReconcile = true,
            onCompletedEncounter = onCompletedEncounter
        )
    }

    private fun resolveCurrentEncounterRoadName(): String {
        val candidates = listOf(
            RadarAppState.currentRoadName.value,
            RadarAppState.activeNavigationState.value.currentRoad,
            RadarAppState.freeDriveLocationInfo.value.streetName
        )
        for (raw in candidates) {
            val cleaned = AddressDisplayFormatter.stripHouseNumber(raw)
            if (cleaned.isNotEmpty()) return cleaned
        }
        return ""
    }

    private fun formatBandAndFrequency(alert: UnidenAlert): String {
        val freq = alert.formattedFrequency().trim()
        return if (freq.isEmpty() || freq.equals(alert.band.displayName, ignoreCase = true)) {
            alert.band.displayName
        } else {
            "${alert.band.displayName} $freq"
        }
    }

    fun handleAlert(
        alert: UnidenAlert?,
        cachedAutoMuteZones: List<AutoMuteZoneEntity>,
        cachedLockoutRules: List<GeoLockoutRule> = emptyList(),
        capabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
        nowMs: Long = clockMs(),
        isPriority: Boolean = false,
        frameBogeyCount: Int = if (alert != null) 1 else 0,
        onCompletedEncounter: (AlertEncounter) -> Unit
    ) {
        handleAlertInternal(
            alert = alert,
            cachedAutoMuteZones = cachedAutoMuteZones,
            cachedLockoutRules = cachedLockoutRules,
            capabilities = capabilities,
            nowMs = nowMs,
            isPriority = isPriority,
            frameBogeyCount = frameBogeyCount,
            skipReturningLockoutCache = false,
            skipLaserJammerReconcile = false,
            skipField7MuteReconcile = false,
            onCompletedEncounter = onCompletedEncounter
        )
    }

    private fun handleAlertInternal(
        alert: UnidenAlert?,
        cachedAutoMuteZones: List<AutoMuteZoneEntity>,
        cachedLockoutRules: List<GeoLockoutRule>,
        capabilities: DetectorCapabilities,
        nowMs: Long,
        isPriority: Boolean,
        frameBogeyCount: Int,
        skipReturningLockoutCache: Boolean,
        skipLaserJammerReconcile: Boolean,
        skipField7MuteReconcile: Boolean,
        onCompletedEncounter: (AlertEncounter) -> Unit
    ) {
        lastCompletedEncounterCallback = onCompletedEncounter
        lastCachedAutoMuteZones = cachedAutoMuteZones
        syncLockoutCacheConnectionLifecycle()
        if (alert == null &&
            capabilities.adapterType == com.example.state.AdapterType.UNIDEN &&
            com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(nowMs)
        ) {
            val hasHeldLiveAlert = RadarAppState.activeRadarAlert.value?.let { !it.isGhostTail } == true ||
                synchronized(bogeyFreshnessLock) { activeBogeyLastSeenMs.isNotEmpty() }
            if (hasHeldLiveAlert) {
                refreshActiveSessionRadarHitsForHoldover(nowMs)
                startActiveBogeyWatchdog()
                return
            }
        }
        if (alert != null &&
            !alert.isJunked &&
            capabilities.adapterType == com.example.state.AdapterType.UNIDEN &&
            com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(nowMs)
        ) {
            val expectedMuted = com.example.uniden.RadarAdapterCoordinator.getPostMuteTxHoldoverExpectedMuted(nowMs)
            val alertReportedMuted = isAlertHardwareReportedMuted(alert)
            if (expectedMuted == null || alertReportedMuted == expectedMuted) {
                com.example.uniden.RadarAdapterCoordinator.clearPostMuteTxSilenceHoldover()
            }
        }
        val loc = RadarAppState.currentLocation.value
        val speedMph = RadarAppState.currentSpeedMph.value
        val speedLimit = RadarAppState.speedLimitMph.value
        val roadName = resolveCurrentEncounterRoadName()
        val settings = RadarAppState.settings.value
        syncEffectiveGhostTailDurationMs(settings)

        RadarAppState.enforceMuteExpirations(nowMs)

        // Normalize arrow direction against active DetectorCapabilities (e.g. R4/R4w -> UNKNOWN)
        // and reconcile band against frequency so 24 GHz K detections never inherit Ka.
        val capabilityNormalizedAlert = alert?.let { a ->
            val alertFreqMhz = a.frequencyMhz ?: Bogey.normalizeGhzToMhz(a.frequencyGhz)
            val resolvedBand = resolveBandForFrequencyMhz(a.band, alertFreqMhz)
            val resolvedDir = if (!capabilities.supportsArrows) RadarDirection.UNKNOWN else a.direction
            val baseNormalized = if (resolvedBand != a.band || resolvedDir != a.direction) {
                a.copy(band = resolvedBand, direction = resolvedDir)
            } else {
                a
            }
            val laserSafe = if (baseNormalized.band == RadarBand.LASER && baseNormalized.hardwareMuteCode == 6) {
                baseNormalized.copy(isMuted = false, hardwareMuteCode = null, hardwareMuteReason = null)
            } else {
                baseNormalized
            }
            val antiFlashApplied = if (skipReturningLockoutCache) {
                laserSafe
            } else {
                applyReturningLockoutAntiFlashToAlert(laserSafe, nowMs)
            }
            val (codeMuted, codeReason) = UnidenPacketParser.decodeR8wField7MuteState(antiFlashApplied.hardwareMuteCode)
            val resolvedReason = antiFlashApplied.hardwareMuteReason ?: codeReason
            val resolvedMuted = if (antiFlashApplied.band == RadarBand.LASER && antiFlashApplied.hardwareMuteCode == 6) {
                false
            } else {
                antiFlashApplied.isMuted || codeMuted
            }
            val mutedReconciled = if (resolvedMuted != antiFlashApplied.isMuted || resolvedReason != antiFlashApplied.hardwareMuteReason) {
                antiFlashApplied.copy(isMuted = resolvedMuted, hardwareMuteReason = resolvedReason)
            } else {
                antiFlashApplied
            }
            preserveLaserMetadata(mutedReconciled)
        }
        if (!skipField7MuteReconcile &&
            capabilityNormalizedAlert != null &&
            !capabilityNormalizedAlert.isJunked &&
            capabilities.adapterType == com.example.state.AdapterType.UNIDEN
        ) {
            reconcileField7HardwareMuteState(
                band = capabilityNormalizedAlert.band,
                hardwareMuteCode = capabilityNormalizedAlert.hardwareMuteCode,
                isMutedFlag = capabilityNormalizedAlert.isMuted,
                hasConflictingUnmutedThreat = com.example.uniden.RadarAdapterCoordinator
                    .hasConflictingUnmutedPriorityBogey(RadarAppState.activeNormalizedBogeys.value),
                nowMs = nowMs
            )
        }
        if (!skipLaserJammerReconcile) {
            if (capabilityNormalizedAlert != null &&
                !capabilityNormalizedAlert.isJunked &&
                capabilityNormalizedAlert.band == RadarBand.LASER
            ) {
                reconcileLaserJammerStateForActiveLaser(capabilityNormalizedAlert.laserJammerState)
            } else if (capabilityNormalizedAlert == null ||
                capabilityNormalizedAlert.isJunked ||
                capabilityNormalizedAlert.band != RadarBand.LASER
            ) {
                RadarAppState.clearTransientLaserJammerState()
            }
        }
        if (capabilityNormalizedAlert != null && !capabilityNormalizedAlert.isJunked) {
            recordActiveBogeySeen(
                band = capabilityNormalizedAlert.band,
                frequencyMhz = capabilityNormalizedAlert.frequencyMhz,
                frequencyGhz = capabilityNormalizedAlert.frequencyGhz,
                nowMs = nowMs
            )
        } else if (capabilityNormalizedAlert == null) {
            clearTrackedActiveBogeyMap()
        }

        // Reject detector-flagged junk (isJunked == true) immediately before Heatmap, Risk Score, or AutoMute
        if (capabilityNormalizedAlert != null && capabilityNormalizedAlert.isJunked) {
            val rawSabreAlertsForJunk = RadarAppState.rawSabreAlerts.value
            synchronized(coordinatorStateLock) {
                encounterTracker.markActiveSessionAsBsm(capabilityNormalizedAlert.band)
                controller.evaluateBsm(
                    alert = capabilityNormalizedAlert,
                    location = loc,
                    speedMph = speedMph,
                    settings = settings,
                    sabreAlerts = rawSabreAlertsForJunk,
                    nowMs = nowMs
                )
            }
            publishAutomationState()
            if (RadarAppState.activeRadarAlert.value?.band == capabilityNormalizedAlert.band) {
                RadarAppState.updateActiveRadarAlert(null)
                onActiveRadarVisualChanged()
            }
            return
        }

        // 0. GPS-Loss Dead Zone / Parking Garage Mute (honors saved-garage band prefs; road GPS loss protects Ka/Laser/POP)
        val gpsLossState = RadarAppState.gpsLossMuteState.value
        if (capabilityNormalizedAlert != null &&
            GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                state = gpsLossState,
                band = capabilityNormalizedAlert.band,
                settings = settings
            )
        ) {
            val zoneLabel = gpsLossState.matchedZoneLabel ?: "GPS Dead Zone"
            val gpsLossSigKey = bogeyFreshnessKey(
                capabilityNormalizedAlert.band,
                capabilityNormalizedAlert.frequencyMhz,
                capabilityNormalizedAlert.frequencyGhz
            )
            val isUnidenAdapter = capabilities.adapterType == com.example.state.AdapterType.UNIDEN
            val isPostMuteHoldoverActive = isUnidenAdapter &&
                com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(nowMs)
            val lastAutoTxAtMs = synchronized(coordinatorStateLock) { lastAutoBleMuteTxAtMs }
            val isAllowedByGarageRule = !gpsLossState.matchedZoneId.isNullOrBlank() &&
                GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                    state = gpsLossState,
                    band = capabilityNormalizedAlert.band,
                    settings = settings
                )
            val shouldRetryAudibleField7 = shouldRetryAppSuppressionBleMute(
                band = capabilityNormalizedAlert.band,
                hardwareMuteCode = capabilityNormalizedAlert.hardwareMuteCode,
                isUnidenAdapter = isUnidenAdapter,
                supportsRemoteMute = capabilities.supportsRemoteMute,
                isPostMuteHoldoverActive = isPostMuteHoldoverActive,
                nowMs = nowMs,
                lastAutoBleMuteTxAtMs = lastAutoTxAtMs,
                isAllowedByGarageRule = isAllowedByGarageRule
            )
            if (!isAlertHardwareReportedMuted(capabilityNormalizedAlert) &&
                (!com.example.uniden.RadarAdapterCoordinator.isHardwareDetectorMuted() || shouldRetryAudibleField7) &&
                !com.example.uniden.RadarAdapterCoordinator.isPriorityAlertQuietRideMuted() &&
                capabilities.supportsRemoteMute &&
                !isPostMuteHoldoverActive &&
                !isAutoBleMuteCooldownActive(nowMs)
            ) {
                val shouldTxGpsLossMute = synchronized(coordinatorStateLock) {
                    if (shouldRetryAudibleField7 ||
                        (nowMs - lastGpsLossMuteTxAtMs) >= RadarForegroundService.GARAGE_MUTE_BLE_TX_COOLDOWN_MS
                    ) {
                        lastGpsLossMuteTxAtMs = nowMs
                        true
                    } else {
                        false
                    }
                }
                if (shouldTxGpsLossMute) {
                    val sent = sendActiveAdapterCommand(DetectorCommand.Mute)
                    if (sent) {
                        openPostMuteHoldoverForOutboundUnidenTx(
                            capabilities = capabilities,
                            expectedMuted = true,
                            nowMs = nowMs
                        )
                        recordAutoBleMuteTransition(gpsLossSigKey, nowMs)
                    }
                    RadarAppState.appendLog(
                        "GPS-LOSS MUTE",
                        "Muted ${capabilityNormalizedAlert.band.displayName} in $zoneLabel until GPS lock recovers"
                    )
                }
            }
            if (RadarAppState.activeRadarAlert.value != null) {
                RadarAppState.updateActiveRadarAlert(null)
            }
            return
        }

        // 1. K-Band Moving Blind Spot Monitor (BSM) Classifier (never suppresses Ka/Laser/MRCD/POP)
        val rawSabreAlertsForBsm = if (capabilityNormalizedAlert != null && capabilityNormalizedAlert.band != RadarBand.LASER) {
            RadarAppState.rawSabreAlerts.value
        } else {
            emptyList()
        }
        val bsmEval = if (capabilityNormalizedAlert != null && capabilityNormalizedAlert.band != RadarBand.LASER) {
            synchronized(coordinatorStateLock) {
                controller.evaluateBsm(
                    alert = capabilityNormalizedAlert,
                    location = loc,
                    speedMph = speedMph,
                    settings = settings,
                    sabreAlerts = rawSabreAlertsForBsm,
                    nowMs = nowMs
                )
            }
        } else {
            null
        }

        // BSM-filtered K-band hit: drop any active K-band encounter so it is NEVER logged to the heatmap
        if (bsmEval?.isLikelyBsm == true && capabilityNormalizedAlert != null) {
            val shouldLogBsm = synchronized(coordinatorStateLock) {
                encounterTracker.markActiveSessionAsBsm(RadarBand.K)
                if (controller.totalBsmFilteredCount != lastLoggedBsmCount) {
                    lastLoggedBsmCount = controller.totalBsmFilteredCount
                    true
                } else {
                    false
                }
            }
            publishAutomationState()
            val bsmFreqMhz = capabilityNormalizedAlert.frequencyMhz ?: Bogey.normalizeGhzToMhz(capabilityNormalizedAlert.frequencyGhz)
            RadarAppState.upsertTrackedBogey(
                bogey = TrackedBogey(
                    key = RadarSignalIntelligence.frequencyKeyMhz(capabilityNormalizedAlert.band, bsmFreqMhz),
                    alertId = capabilityNormalizedAlert.id,
                    band = capabilityNormalizedAlert.band,
                    frequencyGhz = capabilityNormalizedAlert.frequencyGhz,
                    direction = capabilityNormalizedAlert.direction,
                    signalBars = capabilityNormalizedAlert.signalBars,
                    maxBars = capabilityNormalizedAlert.maxBars,
                    status = BogeyTelemetryStatus.BSM,
                    detailLabel = bsmEval.matchedManufacturer?.displayName?.let { "$it BSM" } ?: "K-Band BSM",
                    lastSeenMs = nowMs
                ),
                nowMs = nowMs
            )
            if (shouldLogBsm) {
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
        // Restricted to KA, LASER, MRCD/MRCT, GATSO, or strong non-BSM K (>= 3/8 bars).
        val candidateSabreAlerts = RadarAppState.filteredSabreAlerts.value.ifEmpty {
            RadarAppState.rawSabreAlerts.value
        }
        val correlation = if (capabilityNormalizedAlert != null &&
            RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(
                band = capabilityNormalizedAlert.band,
                signalBars = capabilityNormalizedAlert.signalBars,
                maxBars = capabilityNormalizedAlert.maxBars,
                isLikelyBsm = bsmEval?.isLikelyBsm == true,
                isJunked = capabilityNormalizedAlert.isJunked
            )
        ) {
            RadarSignalIntelligence.correlateWithSabrePolice(
                alert = capabilityNormalizedAlert,
                isLikelyBsm = bsmEval?.isLikelyBsm == true,
                carLocation = loc,
                aheadSabreAlerts = candidateSabreAlerts
            )
        } else {
            RadarSignalIntelligence.SabreCorrelationResult(isCorrelated = false)
        }
        val isCorrelatedThreat = correlation.isCorrelated
        val effectiveAlert = if (capabilityNormalizedAlert != null && isCorrelatedThreat) {
            capabilityNormalizedAlert.copy(isCorrelatedThreat = true)
        } else {
            capabilityNormalizedAlert
        }

        // 2b. Per-profile X-Band minimum alert threshold (2..8 bars, default 4).
        // Suppresses HUD banners, audio/TTS, SESSION X counter, and GPX encounter logging while
        // signalBars < xBandMinAlertBars. Never applies to Ka, Laser, MRCD, K, POP, or Gatso.
        val xBandMinBars = settings.clampedXBandMinAlertBars
        if (effectiveAlert != null && SessionManager.isXBandBelowThreshold(effectiveAlert, xBandMinBars)) {
            synchronized(coordinatorStateLock) {
                sessionManager.onPacket(
                    alert = effectiveAlert,
                    nowMs = nowMs,
                    speedMph = speedMph,
                    lat = loc?.latitude,
                    lng = loc?.longitude,
                    xBandMinAlertBars = xBandMinBars
                )
            }
            if (RadarAppState.activeRadarAlert.value?.band == RadarBand.X) {
                RadarAppState.updateActiveRadarAlert(null)
                RadarAppState.updateRfIntelligence(
                    bogeys = 0,
                    instantOn = false,
                    suppressionReason = null
                )
                onActiveRadarVisualChanged()
            }
            return
        }

        // 2c. Count every distinct non-BSM radar encounter once in SESSION band counters
        // (including GPS-locked-out `hardwareMuteCode == 4`, app GPS lockouts, Quiet-Ride
        // `hardwareMuteCode == 6`, weak-bar non-BSM hits, and short passes during DEBOUNCING)
        // while keeping BSM-filtered falses and X-band below threshold strictly excluded.
        if (effectiveAlert != null) {
            recordNonBsmSessionRadarHit(
                alert = effectiveAlert,
                location = loc,
                speedMph = speedMph,
                nowMs = nowMs,
                markEncounterTracker = false
            )
        }

        // 3. Consistent Saved GPS Lockout & Geofenced Auto-Mute Zone handling across K, X, and MRCD.
        // Evaluated BEFORE encounterTracker so LOCKOUT-muted falses never pollute GPX/Heatmap
        // encounters across K/X/MRCD, while still exposing MUTED · LOCKOUT on the active radar
        // card and ActiveThreatUiState (with LOCKOUT taking precedence over <= LIMIT).
        if (effectiveAlert != null &&
            settings.autoLockoutsEnabled &&
            !isCorrelatedThreat &&
            !AutoMuteIntelligenceEngine.isRadarBandProtected(effectiveAlert.band)
        ) {
            val matchedZone = AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
                alert = effectiveAlert,
                location = loc,
                zones = cachedAutoMuteZones,
                capabilities = capabilities,
                speedMph = speedMph
            )
            val matchedRule = if (matchedZone == null && cachedLockoutRules.isNotEmpty() && loc != null) {
                LockoutEngine.findMatchingLockout(
                    alert = effectiveAlert,
                    location = loc,
                    lockouts = cachedLockoutRules,
                    capabilities = capabilities,
                    speedMph = speedMph
                )
            } else {
                null
            }
            val cameraConfirmedRule = if (loc != null && LockoutEngine.isMrcdOrGatsoBand(effectiveAlert.band)) {
                onEvaluateLiveMrcdCameraConfirmation?.invoke(effectiveAlert, loc, speedMph)
            } else {
                null
            }
            val effectiveMatchedRule = matchedRule ?: cameraConfirmedRule
            if (matchedZone != null || effectiveMatchedRule != null) {
                synchronized(coordinatorStateLock) {
                    encounterTracker.markActiveSessionAsBsm(effectiveAlert.band)
                }
                val omniFallback = !capabilities.supportsArrows || effectiveAlert.direction == RadarDirection.UNKNOWN
                val isMrcdCameraConfirmed = cameraConfirmedRule?.mrcdConfirmed == true ||
                    matchedZone?.mrcdConfirmed == true ||
                    effectiveMatchedRule?.mrcdConfirmed == true
                val mrcdNote = if (isMrcdCameraConfirmed) " • MRCD Confirmed" else ""
                val lockoutReason = when {
                    matchedZone != null -> {
                        val dirNote = when {
                            omniFallback -> " • 360° Omni"
                            matchedZone.matchHeading && matchedZone.bearingDeg != null -> " • Directional"
                            else -> ""
                        }
                        "GPS Lockout (${matchedZone.roadName.ifBlank { effectiveAlert.band.displayName }}$dirNote$mrcdNote)"
                    }
                    else -> {
                        val rule = effectiveMatchedRule!!
                        val dirNote = when {
                            omniFallback -> " • 360° Omni"
                            rule.bearingDeg != null -> " • Directional"
                            else -> ""
                        }
                        "GPS Lockout (${rule.roadName.ifBlank { effectiveAlert.band.displayName }}$dirNote$mrcdNote)"
                    }
                }
                val earlyTapMuted = RadarAppState.isAlertMuted(effectiveAlert.id, nowMs)
                val earlyManualMuted = RadarAppState.isManualMuteActive(nowMs) &&
                    com.example.uniden.RadarAdapterCoordinator.isExplicitUserMuteActive(nowMs)
                val earlyInstantMuted = RadarAppState.isInstantMuteActive(nowMs)
                val earlyUserTapLabel = when {
                    earlyTapMuted -> {
                        val rem = RadarAppState.remainingAlertMuteSeconds(effectiveAlert.id, nowMs)
                        if (rem > 0) "Manual Mute (${rem}s)" else "Manual Mute"
                    }
                    earlyManualMuted -> {
                        val rem = RadarAppState.remainingManualMuteSeconds(nowMs)
                        if (rem > 0) "Manual Mute (${rem}s)" else "Manual Mute"
                    }
                    earlyInstantMuted -> {
                        val rem = RadarAppState.remainingInstantMuteSeconds(nowMs)
                        if (rem > 0) "Manual Mute (${rem}s)" else "Manual Mute"
                    }
                    else -> null
                }
                val lockoutSigKey = bogeyFreshnessKey(
                    effectiveAlert.band,
                    effectiveAlert.frequencyMhz,
                    effectiveAlert.frequencyGhz
                )
                val earlyCandidate = resolveHighestPriorityMuteReason(
                    userTapLabel = earlyUserTapLabel,
                    lockoutLabel = lockoutReason
                )
                val earlyResolvedMute = synchronized(coordinatorStateLock) {
                    evaluateBandSafeMuteReasonLocked(
                        band = effectiveAlert.band,
                        signatureKey = lockoutSigKey,
                        candidate = earlyCandidate,
                        nowMs = nowMs
                    )
                }
                val effectiveLockoutSuppression = earlyResolvedMute.label ?: lockoutReason
                val lockoutFreqMhz = effectiveAlert.frequencyMhz ?: Bogey.normalizeGhzToMhz(effectiveAlert.frequencyGhz)
                RadarAppState.upsertTrackedBogey(
                    bogey = TrackedBogey(
                        key = RadarSignalIntelligence.frequencyKeyMhz(effectiveAlert.band, lockoutFreqMhz),
                        alertId = effectiveAlert.id,
                        band = effectiveAlert.band,
                        frequencyGhz = effectiveAlert.frequencyGhz,
                        direction = effectiveAlert.direction,
                        signalBars = effectiveAlert.signalBars,
                        maxBars = effectiveAlert.maxBars,
                        status = BogeyTelemetryStatus.LOCKED_OUT,
                        detailLabel = lockoutReason,
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs
                )
                val isUnidenAdapter = capabilities.adapterType == com.example.state.AdapterType.UNIDEN
                dispatchHardwareMuteIfNeeded(
                    alertId = effectiveAlert.id,
                    isHardwareMuted = isAlertHardwareReportedMuted(effectiveAlert),
                    capabilities = capabilities,
                    isLockout = true,
                    reasonLabel = "$lockoutReason (max 30s)",
                    nowMs = nowMs,
                    isQuietRideMuted = effectiveAlert.hardwareMuteCode == 6,
                    hardwareMuteCode = effectiveAlert.hardwareMuteCode,
                    signatureKey = lockoutSigKey,
                    band = effectiveAlert.band
                )
                val isPostMuteHoldoverActive = isUnidenAdapter &&
                    com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(nowMs)
                val postMuteHoldoverExpectedMuted = if (isPostMuteHoldoverActive) {
                    com.example.uniden.RadarAdapterCoordinator.getPostMuteTxHoldoverExpectedMuted(nowMs)
                } else {
                    null
                }
                val hudLockoutMuted = resolveEffectiveLockoutHudMuted(
                    band = effectiveAlert.band,
                    hardwareMuteCode = effectiveAlert.hardwareMuteCode,
                    isAlertAlreadyMuted = effectiveAlert.isMuted,
                    isUnidenAdapter = isUnidenAdapter,
                    isPostMuteHoldoverActive = isPostMuteHoldoverActive,
                    postMuteHoldoverExpectedMuted = postMuteHoldoverExpectedMuted
                )
                RadarAppState.updateRfIntelligence(
                    bogeys = maxOf(RadarAppState.activeBogeyCount.value, frameBogeyCount, 1),
                    instantOn = false,
                    suppressionReason = if (hudLockoutMuted) effectiveLockoutSuppression else null
                )
                RadarAppState.updateActiveRadarAlert(
                    preserveLaserMetadata(effectiveAlert.copy(isMuted = hudLockoutMuted), effectiveAlert)
                )
                onActiveRadarVisualChanged()
                return
            }
        }

        // Record non-BSM, non-lockout, threshold-passing packets into AlertEncounterTracker
        val weakThreshold = settings.heatmapWeakSignalThresholdTen
        val rawSabreAlertsForEncounter = RadarAppState.rawSabreAlerts.value
        val completedEncounterFromPacket = synchronized(coordinatorStateLock) {
            val completed = encounterTracker.onAlertPacket(
                alert = effectiveAlert,
                location = loc,
                speedMph = speedMph,
                speedLimitMph = speedLimit,
                roadName = roadName,
                sabreAlerts = rawSabreAlertsForEncounter,
                nowMs = nowMs,
                weakSignalThresholdTen = weakThreshold
            )
            if (effectiveAlert != null) {
                val effectiveFreqMhz = effectiveAlert.frequencyMhz ?: Bogey.normalizeGhzToMhz(effectiveAlert.frequencyGhz)
                encounterTracker.markActiveSessionCountedInTrip(
                    band = resolveBandForFrequencyMhz(effectiveAlert.band, effectiveFreqMhz),
                    frequencyMhz = effectiveFreqMhz
                )
            }
            completed
        }
        completedEncounterFromPacket?.let { completed ->
            deliverCompletedEncounter(completed, onCompletedEncounter, cachedAutoMuteZones)
        }

        // 4. SessionManager: 0ms IO Ka fast-path vs. 1,500ms persistence debounce vs. 6s GHOST_TAIL
        //    plus stationary (< 3 mph) dropout bridging & ±15 MHz / 30s / <25m re-lock coalescing
        val sessionUpdate = synchronized(coordinatorStateLock) {
            sessionManager.onPacket(
                alert = effectiveAlert,
                nowMs = nowMs,
                speedMph = speedMph,
                lat = loc?.latitude,
                lng = loc?.longitude,
                xBandMinAlertBars = xBandMinBars
            )
        }

        if (sessionUpdate.state == RadarSessionState.DEBOUNCING) {
            encounterFlushJob?.cancel()
            encounterFlushJob = null
            return
        }

        if (sessionUpdate.state == RadarSessionState.GHOST_TAIL && sessionUpdate.displayAlert != null) {
            if (effectiveAlert == null) {
                synchronized(coordinatorStateLock) {
                    splitAutoMuteTracker.pruneExpired(nowMs)
                }
                scheduleEncounterClearFlush(
                    scheduledAtMs = nowMs,
                    onCompletedEncounter = onCompletedEncounter
                )
            }
            publishGhostTailVisualState(sessionUpdate, nowMs)
            startGhostTailTicker(nowMs)
            return
        }

        cancelGhostTailTicker()

        val promotedAlert = sessionUpdate.displayAlert?.let { preserveLaserMetadata(it, effectiveAlert) }
        if (promotedAlert == null) {
            clearTrackedActiveBogeyMap()
            synchronized(coordinatorStateLock) {
                clearAlertHardwareMuteTrackingLocked()
                splitAutoMuteTracker.pruneExpired(nowMs)
            }
            RadarAppState.clearAlertScopedMuteAndSuppressionStates(nowMs)
            scheduleEncounterClearFlush(
                scheduledAtMs = nowMs,
                onCompletedEncounter = onCompletedEncounter
            )
            RadarAppState.updateActiveRadarAlert(null)
            onActiveRadarVisualChanged()
            return
        } else {
            encounterFlushJob?.cancel()
            encounterFlushJob = null
        }

        val matchesSpeedMutedTracker = synchronized(coordinatorStateLock) {
            hardwareMutedBySpeedSuppressionAlertId == promotedAlert.id ||
                (hardwareMutedBySpeedSuppressionAlertId != null && hardwareMutedBySpeedSuppressionBand == promotedAlert.band)
        }
        val instantMuteActive = RadarAppState.isInstantMuteActive(nowMs)
        val manualMuted = RadarAppState.isManualMuteActive(nowMs) &&
            (!matchesSpeedMutedTracker || com.example.uniden.RadarAdapterCoordinator.isExplicitUserMuteActive(nowMs))
        val tapMuted = RadarAppState.isAlertMuted(promotedAlert.id, nowMs)
        val isProtectedBand = AutoMuteIntelligenceEngine.isRadarBandProtected(promotedAlert.band) || isCorrelatedThreat
        val inUnmuteGrace = com.example.uniden.RadarAdapterCoordinator.isUnmuteGraceWindowActive(nowMs)
        val displayAlert = preserveLaserMetadata(
            target = if (inUnmuteGrace && promotedAlert.isMuted) {
                promotedAlert.copy(isMuted = false)
            } else {
                promotedAlert
            },
            source = effectiveAlert
        )

        RadarAppState.updateActiveRadarAlert(displayAlert)
        onActiveRadarVisualChanged()

        val (isIoJump, recentWindowSnapshot) = synchronized(coordinatorStateLock) {
            val prevAlert = recentBogeyWindow.lastOrNull()
            val ioJump = prevAlert != null &&
                prevAlert.band == promotedAlert.band &&
                RadarSignalIntelligence.isInstantOnJump(prevAlert.signalBars, promotedAlert.signalBars, nowMs - prevAlert.timestampMs)
            recentBogeyWindow.addLast(promotedAlert)
            while (recentBogeyWindow.size > 24 || (recentBogeyWindow.isNotEmpty() && nowMs - recentBogeyWindow.first().timestampMs > 8_000L)) {
                recentBogeyWindow.removeFirst()
            }
            ioJump to recentBogeyWindow.toList()
        }
        val bogeyCount = maxOf(
            RadarSignalIntelligence.countActiveBogeys(recentWindowSnapshot, nowMs),
            frameBogeyCount
        )

        val promotedSignatureKey = bogeyFreshnessKey(
            promotedAlert.band,
            promotedAlert.frequencyMhz,
            promotedAlert.frequencyGhz
        )
        val isLaserThreat = promotedAlert.band == RadarBand.LASER
        val resolvedHwMuteReason = resolveHardwareMuteReason(promotedAlert)
        val isHardwareLockout = !isLaserThreat &&
            (promotedAlert.hardwareMuteCode == 3 ||
                promotedAlert.hardwareMuteCode == 5 ||
                resolvedHwMuteReason == RadarMuteReason.LOCKOUT)
        val isHardwareAutoMute = !isLaserThreat &&
            (promotedAlert.hardwareMuteCode == 4 || resolvedHwMuteReason == RadarMuteReason.AUTO_MUTE)
        val isQuietRideHardwareMuted = !isLaserThreat &&
            (promotedAlert.hardwareMuteCode == 6 || resolvedHwMuteReason == RadarMuteReason.LOW_SPEED)
        val overSpeedLimitOverride = VoiceAlertPolicy.isOverSpeedLimitThreshold(
            currentSpeedMph = speedMph,
            speedLimitMph = speedLimit,
            settings = settings
        )
        val matchedZone = if (settings.autoLockoutsEnabled && !isProtectedBand) {
            AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
                alert = promotedAlert,
                location = loc,
                zones = cachedAutoMuteZones,
                capabilities = capabilities,
                speedMph = speedMph
            )
        } else {
            null
        }
        val suppression = if (isCorrelatedThreat || isLaserThreat) {
            LockoutEngine.AudioSuppressionDecision(shouldMuteAudio = false, matchedLockout = null, reason = null)
        } else {
            LockoutEngine.evaluateSuppression(
                alert = promotedAlert,
                location = loc,
                speedMph = speedMph,
                speedLimitMph = speedLimit,
                settings = settings,
                lockouts = cachedLockoutRules,
                capabilities = capabilities
            )
        }
        val matchedLockoutMuted = matchedZone != null || suppression.matchedLockout != null
        val isInstantOn = isIoJump ||
            promotedAlert.band == RadarBand.POP ||
            promotedAlert.isInstantOnHit ||
            sessionUpdate.isInstantOnHit
        val lowLevelSilentReason = if (isCorrelatedThreat || overSpeedLimitOverride || isLaserThreat) {
            null
        } else {
            LowLevelAlertPolicy.silentReasonForRadar(
                alert = promotedAlert,
                settings = settings,
                isInstantOn = isInstantOn
            )
        }
        // Keep Rear Ka/Laser/MRCD/POP and correlated threats active; suppress Rear K/X chatter
        val rearChatterMuted = if (isCorrelatedThreat || overSpeedLimitOverride || isLaserThreat) {
            false
        } else {
            VoiceAlertPolicy.shouldSuppressRearRadarVoice(promotedAlert)
        }
        val speedThresholdMuted = if (isProtectedBand || overSpeedLimitOverride) {
            false
        } else {
            VoiceAlertPolicy.shouldSuppressVoiceForSpeed(
                currentSpeedMph = speedMph,
                speedLimitMph = speedLimit,
                settings = settings
            )
        }
        val speedLimitDecision = evaluateSpeedLimitAutoMuteWithHysteresis(
            alert = promotedAlert,
            isCorrelatedThreat = isCorrelatedThreat,
            speedMph = speedMph,
            speedLimitMph = speedLimit,
            settings = settings,
            nowMs = nowMs
        )
        val underSpeedLimitMuted = speedLimitDecision.isMuted
        val preTimerMuted = manualMuted ||
            instantMuteActive ||
            tapMuted ||
            isHardwareLockout ||
            isHardwareAutoMute ||
            isQuietRideHardwareMuted ||
            underSpeedLimitMuted ||
            matchedLockoutMuted ||
            rearChatterMuted ||
            speedThresholdMuted ||
            lowLevelSilentReason != null
        val timedAutoMute = if (!preTimerMuted &&
            !isProtectedTimedAutoMuteBand(promotedAlert.band) &&
            !isCorrelatedThreat
        ) {
            synchronized(coordinatorStateLock) {
                splitAutoMuteTracker.evaluate(promotedAlert, settings, nowMs)
            }
        } else {
            SplitBandAutoMuteTracker.Decision(isMutedByTimer = false, shouldSendBleMute = false, delaySec = 0)
        }
        val speedQuietReason = speedLimitDecision.reason
        val prevSuppressionReason = RadarAppState.activeAlertSuppressionReason.value
        val gpsLossMuted = GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
            state = RadarAppState.gpsLossMuteState.value,
            band = promotedAlert.band,
            settings = settings
        )
        val anyNonExemptMuteReasonActive = hasAnyActiveNonExemptMuteReason(
            gpsLossMuted = gpsLossMuted,
            lockoutOrAutoMuteZone = matchedLockoutMuted || isHardwareLockout,
            isHardwareAutoMute = isHardwareAutoMute,
            isQuietRideHardwareMuted = isQuietRideHardwareMuted,
            timedAutoMuteActive = timedAutoMute.isMutedByTimer,
            speedQuietReason = speedQuietReason,
            speedThresholdMuted = speedThresholdMuted,
            userMuteActive = manualMuted ||
                instantMuteActive ||
                tapMuted ||
                com.example.uniden.RadarAdapterCoordinator.isManualMuteLatched()
        )
        val releasedFromSpeedSuppression = (matchesSpeedMutedTracker ||
            isSpeedLimitSuppressionReason(prevSuppressionReason)) &&
            !anyNonExemptMuteReasonActive
        val detectorHardwareMuted = !releasedFromSpeedSuppression &&
            ((isAlertHardwareReportedMuted(promotedAlert) && !inUnmuteGrace) ||
                isHardwareLockout ||
                isHardwareAutoMute ||
                isQuietRideHardwareMuted ||
                RadarAppState.r8Muted.value)
        if (detectorHardwareMuted && resolvedHwMuteReason != null) {
            RadarAppState.updateDetectorHardwareMuteReason(resolvedHwMuteReason)
        }
        // Strict priority ladder with 1.5s downgrade hysteresis:
        // USER_TAP > GARAGE/GPS_LOSS > LOCKOUT > <= LIMIT > QUIET_RIDE > R8_MUTE
        val userTapLabel = when {
            tapMuted -> {
                val rem = RadarAppState.remainingAlertMuteSeconds(promotedAlert.id, nowMs)
                if (rem > 0) "Manual Mute (${rem}s)" else "Manual Mute"
            }
            manualMuted -> {
                val rem = RadarAppState.remainingManualMuteSeconds(nowMs)
                if (rem > 0) "Manual Mute (${rem}s)" else "Manual Mute"
            }
            instantMuteActive -> {
                val rem = RadarAppState.remainingInstantMuteSeconds(nowMs)
                if (rem > 0) "Manual Mute (${rem}s)" else "Manual Mute"
            }
            else -> null
        }
        val garageOrGpsLossLabel = if (gpsLossMuted) {
            RadarAppState.gpsLossMuteState.value.matchedZoneLabel?.takeIf { it.isNotBlank() }
                ?.let { "GPS Loss ($it)" }
                ?: "GPS Dead Zone"
        } else {
            null
        }
        val lockoutLabel = when {
            suppression.matchedLockout != null -> suppression.reason ?: "GPS Lockout"
            matchedZone != null -> "GPS Lockout (${matchedZone.roadName.ifBlank { promotedAlert.band.displayName }})"
            isHardwareLockout -> formatHardwareMuteReasonLabel(RadarMuteReason.LOCKOUT)
            else -> null
        }
        val isLowSpeedQuietOnly = speedQuietReason != null &&
            speedQuietReason.contains("Low-Speed", ignoreCase = true)
        val underSpeedLimitLabel = when {
            !isProtectedBand && speedQuietReason != null && !isLowSpeedQuietOnly -> speedQuietReason
            !isProtectedBand && speedThresholdMuted -> VoiceAlertPolicy.formatSpeedSuppressionReason(
                speedLimit,
                settings.speedThresholdMarginPercent
            )
            else -> null
        }
        val quietRideLabel = when {
            isQuietRideHardwareMuted -> formatHardwareMuteReasonLabel(RadarMuteReason.LOW_SPEED)
            !isProtectedBand && isLowSpeedQuietOnly -> speedQuietReason
            else -> null
        }
        val secondaryCandidates = buildList {
            if (rearChatterMuted) {
                add(ActiveMuteReasonCandidate(RadarMuteReason.REAR_FILTER, "Rear ${promotedAlert.band.displayName} Filtered"))
            }
            if (lowLevelSilentReason != null) {
                val lowNorm = lowLevelSilentReason.uppercase(java.util.Locale.US)
                val lowReason = if (lowNorm.contains("X-BAND") || lowNorm.contains("K-BAND") || lowNorm.contains("SILENT BAND")) {
                    RadarMuteReason.BAND_SILENT
                } else {
                    RadarMuteReason.LOW_BAR
                }
                add(ActiveMuteReasonCandidate(lowReason, lowLevelSilentReason))
            }
            if (isHardwareAutoMute) {
                add(ActiveMuteReasonCandidate(RadarMuteReason.AUTO_MUTE, formatHardwareMuteReasonLabel(RadarMuteReason.AUTO_MUTE)))
            } else if (timedAutoMute.isMutedByTimer && !isProtectedTimedAutoMuteBand(promotedAlert.band)) {
                add(ActiveMuteReasonCandidate(RadarMuteReason.AUTO_MUTE, "Auto-Mute (${timedAutoMute.delaySec}s)"))
            }
        }
        val r8HardwareMuteLabel = if (detectorHardwareMuted) {
            formatHardwareMuteReasonLabel(resolvedHwMuteReason)
        } else {
            null
        }
        val highestPriorityCandidate = resolveHighestPriorityMuteReason(
            userTapLabel = userTapLabel,
            garageOrGpsLossLabel = garageOrGpsLossLabel,
            lockoutLabel = lockoutLabel,
            underSpeedLimitLabel = underSpeedLimitLabel,
            quietRideLabel = quietRideLabel,
            r8HardwareMuteLabel = r8HardwareMuteLabel,
            extraCandidates = secondaryCandidates
        )
        val resolvedMuteDecision = synchronized(coordinatorStateLock) {
            evaluateBandSafeMuteReasonLocked(
                band = promotedAlert.band,
                signatureKey = promotedSignatureKey,
                candidate = highestPriorityCandidate,
                nowMs = nowMs
            )
        }
        val effectiveSuppressionReason = resolvedMuteDecision.label
        val isSilentLowLevel = lowLevelSilentReason != null &&
            !manualMuted &&
            !instantMuteActive &&
            !tapMuted &&
            !underSpeedLimitMuted &&
            !matchedLockoutMuted
        val muteAudio = preTimerMuted || timedAutoMute.isMutedByTimer || detectorHardwareMuted

        val bogeyStatus = when {
            matchedLockoutMuted || isHardwareLockout -> BogeyTelemetryStatus.LOCKED_OUT
            muteAudio -> BogeyTelemetryStatus.MUTED
            else -> BogeyTelemetryStatus.LIVE_THREAT
        }
        val promotedFreqMhz = promotedAlert.frequencyMhz ?: Bogey.normalizeGhzToMhz(promotedAlert.frequencyGhz)
        val promotedBand = resolveBandForFrequencyMhz(promotedAlert.band, promotedFreqMhz)
        val bogeyGunHint = if (promotedBand == RadarBand.LASER) {
            promotedAlert.laserGunName?.takeIf { it.isNotBlank() }
        } else {
            RadarSignalIntelligence.identifyGunFamilyHintMhz(
                promotedBand,
                promotedFreqMhz
            )
        }
        RadarAppState.upsertTrackedBogey(
            bogey = TrackedBogey(
                key = RadarSignalIntelligence.frequencyKeyMhz(promotedBand, promotedFreqMhz),
                alertId = promotedAlert.id,
                band = promotedBand,
                frequencyGhz = promotedAlert.frequencyGhz,
                direction = promotedAlert.direction,
                signalBars = promotedAlert.signalBars,
                maxBars = promotedAlert.maxBars,
                status = bogeyStatus,
                detailLabel = when {
                    suppression.matchedLockout != null -> suppression.reason ?: "GPS Lockout"
                    matchedZone != null -> "GPS Lockout (${matchedZone.roadName.ifBlank { promotedAlert.band.displayName }})"
                    isHardwareLockout -> formatHardwareMuteReasonLabel(RadarMuteReason.LOCKOUT)
                    isHardwareAutoMute -> formatHardwareMuteReasonLabel(RadarMuteReason.AUTO_MUTE)
                    effectiveSuppressionReason != null -> listOfNotNull(bogeyGunHint, effectiveSuppressionReason).joinToString(" • ")
                    else -> bogeyGunHint
                },
                isInstantOn = isInstantOn,
                isCorrelatedThreat = promotedAlert.isCorrelatedThreat,
                isPriority = isPriority || frameBogeyCount <= 1,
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

        if (matchedLockoutMuted && !isHardwareLockout && !isHardwareAutoMute) {
            dispatchHardwareMuteIfNeeded(
                alertId = promotedAlert.id,
                isHardwareMuted = isAlertHardwareReportedMuted(promotedAlert),
                capabilities = capabilities,
                isLockout = true,
                reasonLabel = "${suppression.reason ?: "GPS Lockout"} (max 30s)",
                nowMs = nowMs,
                isQuietRideMuted = isQuietRideHardwareMuted,
                hardwareMuteCode = promotedAlert.hardwareMuteCode,
                signatureKey = promotedSignatureKey
            )
        } else if (speedQuietReason != null &&
            !matchedLockoutMuted &&
            !isHardwareLockout &&
            !isHardwareAutoMute &&
            !isQuietRideHardwareMuted
        ) {
            dispatchHardwareMuteIfNeeded(
                alertId = promotedAlert.id,
                isHardwareMuted = isAlertHardwareReportedMuted(promotedAlert),
                capabilities = capabilities,
                isLockout = false,
                reasonLabel = speedQuietReason,
                nowMs = nowMs,
                isQuietRideMuted = isQuietRideHardwareMuted,
                hardwareMuteCode = promotedAlert.hardwareMuteCode,
                signatureKey = promotedSignatureKey
            )
        } else if (timedAutoMute.shouldSendBleMute &&
            !isProtectedTimedAutoMuteBand(promotedAlert.band) &&
            !isCorrelatedThreat &&
            !isAlertHardwareReportedMuted(promotedAlert) &&
            !isHardwareLockout &&
            !isHardwareAutoMute &&
            !isQuietRideHardwareMuted &&
            !isAutoBleMuteCooldownActive(nowMs) &&
            !com.example.uniden.RadarAdapterCoordinator.isHardwareDetectorMuted() &&
            !com.example.uniden.RadarAdapterCoordinator.isPriorityAlertQuietRideMuted() &&
            capabilities.supportsRemoteMute
        ) {
            val sent = sendActiveAdapterCommand(DetectorCommand.Mute)
            if (sent) {
                openPostMuteHoldoverForOutboundUnidenTx(
                    capabilities = capabilities,
                    expectedMuted = true,
                    nowMs = nowMs
                )
                synchronized(coordinatorStateLock) {
                    sessionManager.updateActiveSessionMuteState(true)
                }
                recordAutoBleMuteTransition(promotedSignatureKey, nowMs)
            }
            RadarAppState.appendLog(
                "AUTO-MUTE",
                "${promotedAlert.band.displayName} auto-muted after ${timedAutoMute.delaySec}s (BLE TX)"
            )
        } else if (!muteAudio && releasedFromSpeedSuppression) {
            synchronized(coordinatorStateLock) {
                hardwareMutedBySpeedSuppressionAlertId = null
                hardwareMutedBySpeedSuppressionBand = null
                lastSpeedQuietMuteAlertId = null
                sessionManager.updateActiveSessionMuteState(false)
            }
            RadarAppState.updateR8MutedValue(false)
            RadarAppState.syncConnectedMuteFlag(false)
            RadarAppState.syncActiveAlertMuteFlag(false)
            RadarAppState.clearManualAlertSuppressionReason()
            audioManager.clearRadarAnnouncementCooldown(promotedAlert)
            val sent = dispatchAutomatedUnmuteIfAllowed(
                capabilities = capabilities,
                signatureKey = promotedSignatureKey,
                anyNonExemptMuteReasonActive = anyNonExemptMuteReasonActive,
                nowMs = nowMs
            )
            RadarAppState.appendLog(
                "QUIET UNMUTE",
                "Speed exceeded quiet threshold — unmuted detector (BLE TX=${if (sent) "OK" else "skipped"})"
            )
        }

        val radarLoc = RadarAppState.currentLocation.value
        val promotedAlertWithBand = promotedAlert.let { base ->
            val withBand = if (promotedBand != base.band) base.copy(band = promotedBand) else base
            if (releasedFromSpeedSuppression && withBand.isMuted) withBand.copy(isMuted = false) else withBand
        }
        if (matchedLockoutMuted) {
            synchronized(coordinatorStateLock) {
                encounterTracker.markActiveSessionAsBsm(promotedBand)
            }
        }
        recordNonBsmSessionRadarHit(
            alert = promotedAlertWithBand,
            location = radarLoc,
            speedMph = speedMph,
            nowMs = nowMs,
            markEncounterTracker = !matchedLockoutMuted
        )

        val isUnidenLaser = capabilities.adapterType == com.example.state.AdapterType.UNIDEN &&
            promotedAlertWithBand.band == RadarBand.LASER
        val barsText = "${promotedAlertWithBand.signalBars}/${promotedAlertWithBand.maxBars}"
        val gunHint = if (promotedAlertWithBand.band == RadarBand.LASER) {
            promotedAlertWithBand.laserGunName?.takeIf { it.isNotBlank() }
        } else {
            RadarSignalIntelligence.identifyGunFamilyHintMhz(promotedAlertWithBand.band, promotedFreqMhz)
        }
        val dirSegment = if (capabilities.supportsArrows && promotedAlertWithBand.direction != RadarDirection.UNKNOWN) {
            " • ${promotedAlertWithBand.direction.displayName}"
        } else {
            ""
        }
        val title = formatBandAndFrequency(promotedAlertWithBand) + dirSegment
        val subtitle = buildList {
            if (!isUnidenLaser) {
                add("Signal $barsText")
            }
            if (gunHint != null) add(gunHint)
            if (isCorrelatedThreat) {
                val distMi = (correlation.distanceMeters ?: 0.0) / 1609.344
                add(String.format(java.util.Locale.US, "CONFIRMED (WzSabre %.2f mi)", distMi))
            } else if (effectiveSuppressionReason != null) {
                add(effectiveSuppressionReason)
            } else {
                add(if (promotedAlertWithBand.isMuted) "Detector Muted" else "Active Threat")
            }
        }.joinToString(" • ")

        val threatBanner = ThreatBanner(
            id = promotedAlert.id,
            title = title,
            subtitle = subtitle,
            isRadar = true,
            isCritical = !muteAudio && (isCorrelatedThreat || promotedAlert.signalBars >= 5 || promotedAlert.band == RadarBand.LASER || isInstantOn),
            isSilent = muteAudio,
            radarBand = promotedAlert.band,
            radarFrequencyGhz = promotedAlert.frequencyGhz,
            radarSignalBars = promotedAlert.signalBars,
            radarMaxBars = promotedAlert.maxBars,
            radarDirection = promotedAlert.direction,
            radarGunFamily = gunHint,
            isCorrelatedThreat = isCorrelatedThreat,
            isInstantOnHit = isInstantOn,
            isGhostTail = false,
            ghostTailRemainingSec = 0
        )

        if (!muteAudio) {
            RadarAppState.postThreatBanner(threatBanner)
            if (sessionUpdate.suppressDuplicateTts && !releasedFromSpeedSuppression) {
                // Re-trigger during the 6-second Ghost Tail window: promote back to ACTIVE
                // without re-firing duplicate TTS voice alerts.
                audioManager.refreshRadarAnnouncementWindow(promotedAlertWithBand, nowMs)
                audioManager.maybePlayGeigerTick(promotedAlertWithBand, nowMs)
            } else if (audioManager.shouldAnnounceRadar(promotedAlertWithBand, nowMs)) {
                // Uses existing band tone (no extra TTS phrase for correlated threats in standard mode;
                // speaks Channel 19 correlated callout when Bandit Mode + Voice Prompts are active)
                audioManager.speakRadarAlert(
                    alert = promotedAlertWithBand,
                    isInstantOn = isInstantOn,
                    isCorrelatedThreat = isCorrelatedThreat
                )
                val tag = if (isCorrelatedThreat) "CORRELATED" else "R8 HIT"
                RadarAppState.appendLog(tag, "$title ($barsText)", isWarning = true)
            } else {
                audioManager.maybePlayGeigerTick(promotedAlert, nowMs)
            }
        } else {
            RadarAppState.postThreatBanner(threatBanner)
        }

        if (!muteAudio) {
            val shouldTriggerThreatSummary = synchronized(coordinatorStateLock) {
                if (UnidenThreatSummaryService.shouldAutoTrigger(
                        alert = promotedAlert,
                        nowMs = nowMs,
                        lastAutoTriggerMs = lastAutoThreatSummaryMs,
                        settings = settings
                    )
                ) {
                    lastAutoThreatSummaryMs = nowMs
                    true
                } else {
                    false
                }
            }
            if (shouldTriggerThreatSummary) {
                UnidenThreatSummaryService.requestSummary(
                    context = context,
                    speakResult = true,
                    autoTriggered = true
                )
            }
        }
    }

    /**
     * Dynamically re-evaluates active radar alert mute suppression whenever vehicle speed or
     * posted speed limit changes so `MUTED · <= LIMIT` immediately clears when exceeding the limit
     * (e.g., 32 MPH in a 30 MPH zone) and `LOCKOUT` retains strict precedence over `<= LIMIT`.
     */
    fun reevaluateActiveAlertForSpeedOrLimitChange(
        speedMph: Double,
        speedLimitMph: Int?,
        cachedAutoMuteZones: List<AutoMuteZoneEntity>,
        cachedLockoutRules: List<GeoLockoutRule>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val activeAlert = RadarAppState.activeRadarAlert.value ?: return
        if (activeAlert.isGhostTail) return
        val loc = RadarAppState.currentLocation.value
        val settings = RadarAppState.settings.value
        val capabilities = RadarAppState.activeDetectorCapabilities.value
        RadarAppState.enforceMuteExpirations(nowMs)

        val activeSignatureKey = bogeyFreshnessKey(
            activeAlert.band,
            activeAlert.frequencyMhz,
            activeAlert.frequencyGhz
        )
        val isCorrelatedThreat = activeAlert.isCorrelatedThreat
        val isProtectedBand = AutoMuteIntelligenceEngine.isRadarBandProtected(activeAlert.band) || isCorrelatedThreat
        val matchedZone = if (settings.autoLockoutsEnabled &&
            !isProtectedBand
        ) {
            AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
                alert = activeAlert,
                location = loc,
                zones = cachedAutoMuteZones,
                capabilities = capabilities,
                speedMph = speedMph
            )
        } else {
            null
        }
        val suppression = if (isCorrelatedThreat) {
            LockoutEngine.AudioSuppressionDecision(shouldMuteAudio = false, matchedLockout = null, reason = null)
        } else {
            LockoutEngine.evaluateSuppression(
                alert = activeAlert,
                location = loc,
                speedMph = speedMph,
                speedLimitMph = speedLimitMph,
                settings = settings,
                lockouts = cachedLockoutRules,
                capabilities = capabilities
            )
        }
        val overSpeedLimitOverride = VoiceAlertPolicy.isOverSpeedLimitThreshold(
            currentSpeedMph = speedMph,
            speedLimitMph = speedLimitMph,
            settings = settings
        )
        val speedLimitDecision = evaluateSpeedLimitAutoMuteWithHysteresis(
            alert = activeAlert,
            isCorrelatedThreat = isCorrelatedThreat,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            settings = settings,
            nowMs = nowMs
        )
        val speedThresholdMuted = if (isProtectedBand || overSpeedLimitOverride) {
            false
        } else {
            VoiceAlertPolicy.shouldSuppressVoiceForSpeed(
                currentSpeedMph = speedMph,
                speedLimitMph = speedLimitMph,
                settings = settings
            )
        }
        val lowLevelSilentReason = if (isCorrelatedThreat || overSpeedLimitOverride) {
            null
        } else {
            LowLevelAlertPolicy.silentReasonForRadar(
                alert = activeAlert,
                settings = settings,
                isInstantOn = activeAlert.isInstantOnHit
            )
        }
        val rearChatterMuted = if (isCorrelatedThreat || overSpeedLimitOverride) {
            false
        } else {
            VoiceAlertPolicy.shouldSuppressRearRadarVoice(activeAlert)
        }
        val instantMuteActive = RadarAppState.isInstantMuteActive(nowMs)
        val matchesSpeedMutedTracker = synchronized(coordinatorStateLock) {
            hardwareMutedBySpeedSuppressionAlertId == activeAlert.id ||
                (hardwareMutedBySpeedSuppressionAlertId != null && hardwareMutedBySpeedSuppressionBand == activeAlert.band)
        }
        val manualMuted = RadarAppState.isManualMuteActive(nowMs) &&
            (!matchesSpeedMutedTracker || com.example.uniden.RadarAdapterCoordinator.isExplicitUserMuteActive(nowMs))
        val tapMuted = RadarAppState.isAlertMuted(activeAlert.id, nowMs)
        val prevReason = RadarAppState.activeAlertSuppressionReason.value
        val wasTimedAutoMuted = prevReason?.contains("Auto-Mute", ignoreCase = true) == true
        val isLaserThreat = activeAlert.band == RadarBand.LASER
        val resolvedHwMuteReason = resolveHardwareMuteReason(activeAlert)
        val isHardwareLockout = !isLaserThreat &&
            (activeAlert.hardwareMuteCode == 3 ||
                activeAlert.hardwareMuteCode == 5 ||
                resolvedHwMuteReason == RadarMuteReason.LOCKOUT)
        val isHardwareAutoMute = !isLaserThreat &&
            (activeAlert.hardwareMuteCode == 4 || resolvedHwMuteReason == RadarMuteReason.AUTO_MUTE)
        val isQuietRideHardwareMuted = !isLaserThreat &&
            (activeAlert.hardwareMuteCode == 6 || resolvedHwMuteReason == RadarMuteReason.LOW_SPEED)
        val isLockoutSuppressed = matchedZone != null || suppression.matchedLockout != null || isHardwareLockout
        val speedQuietReason = speedLimitDecision.reason
        val inUnmuteGrace = com.example.uniden.RadarAdapterCoordinator.isUnmuteGraceWindowActive(nowMs)
        val wasSpeedSuppressed = matchesSpeedMutedTracker || isSpeedLimitSuppressionReason(prevReason)
        val gpsLossMuted = GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
            state = RadarAppState.gpsLossMuteState.value,
            band = activeAlert.band,
            settings = settings
        )
        val timedAutoMuteHolding = wasTimedAutoMuted &&
            !overSpeedLimitOverride &&
            !isProtectedTimedAutoMuteBand(activeAlert.band) &&
            !isCorrelatedThreat
        val anyNonExemptMuteReasonActive = hasAnyActiveNonExemptMuteReason(
            gpsLossMuted = gpsLossMuted,
            lockoutOrAutoMuteZone = isLockoutSuppressed,
            isHardwareAutoMute = isHardwareAutoMute,
            isQuietRideHardwareMuted = isQuietRideHardwareMuted,
            timedAutoMuteActive = timedAutoMuteHolding,
            speedQuietReason = speedQuietReason,
            speedThresholdMuted = speedThresholdMuted,
            userMuteActive = manualMuted ||
                instantMuteActive ||
                tapMuted ||
                com.example.uniden.RadarAdapterCoordinator.isManualMuteLatched()
        )
        val releasedFromSpeedSuppression = wasSpeedSuppressed && !anyNonExemptMuteReasonActive
        val detectorHardwareMuted = !releasedFromSpeedSuppression &&
            ((isAlertHardwareReportedMuted(activeAlert) && !inUnmuteGrace) ||
                isHardwareLockout ||
                isHardwareAutoMute ||
                isQuietRideHardwareMuted ||
                RadarAppState.r8Muted.value)

        val userTapLabel = when {
            tapMuted -> {
                val rem = RadarAppState.remainingAlertMuteSeconds(activeAlert.id, nowMs)
                if (rem > 0) "Manual Mute (${rem}s)" else "Manual Mute"
            }
            manualMuted -> {
                val rem = RadarAppState.remainingManualMuteSeconds(nowMs)
                if (rem > 0) "Manual Mute (${rem}s)" else "Manual Mute"
            }
            instantMuteActive -> {
                val rem = RadarAppState.remainingInstantMuteSeconds(nowMs)
                if (rem > 0) "Manual Mute (${rem}s)" else "Manual Mute"
            }
            else -> null
        }
        val garageOrGpsLossLabel = if (gpsLossMuted) {
            RadarAppState.gpsLossMuteState.value.matchedZoneLabel?.takeIf { it.isNotBlank() }
                ?.let { "GPS Loss ($it)" }
                ?: "GPS Dead Zone"
        } else {
            null
        }
        val lockoutLabel = when {
            matchedZone != null -> {
                val omniFallback = !capabilities.supportsArrows || activeAlert.direction == RadarDirection.UNKNOWN
                val dirNote = when {
                    omniFallback -> " • 360° Omni"
                    matchedZone.matchHeading && matchedZone.bearingDeg != null -> " • Directional"
                    else -> ""
                }
                val mrcdNote = if (matchedZone.mrcdConfirmed) " • MRCD Confirmed" else ""
                "GPS Lockout (${matchedZone.roadName.ifBlank { activeAlert.band.displayName }}$dirNote$mrcdNote)"
            }
            suppression.matchedLockout != null -> {
                val base = suppression.reason ?: "GPS Lockout"
                if (suppression.matchedLockout.mrcdConfirmed && !base.contains("MRCD Confirmed", ignoreCase = true)) {
                    if (base.endsWith(")")) base.dropLast(1) + " • MRCD Confirmed)"
                    else "$base • MRCD Confirmed"
                } else {
                    base
                }
            }
            isHardwareLockout -> formatHardwareMuteReasonLabel(RadarMuteReason.LOCKOUT)
            else -> null
        }
        val isLowSpeedQuietOnly = speedQuietReason != null &&
            speedQuietReason.contains("Low-Speed", ignoreCase = true)
        val underSpeedLimitLabel = when {
            !isProtectedBand && speedQuietReason != null && !isLowSpeedQuietOnly -> speedQuietReason
            !isProtectedBand && speedThresholdMuted -> VoiceAlertPolicy.formatSpeedSuppressionReason(
                speedLimitMph,
                settings.speedThresholdMarginPercent
            )
            else -> null
        }
        val quietRideLabel = when {
            isQuietRideHardwareMuted -> formatHardwareMuteReasonLabel(RadarMuteReason.LOW_SPEED)
            !isProtectedBand && isLowSpeedQuietOnly -> speedQuietReason
            else -> null
        }
        val secondaryCandidates = buildList {
            if (!isLaserThreat && rearChatterMuted) {
                add(ActiveMuteReasonCandidate(RadarMuteReason.REAR_FILTER, "Rear ${activeAlert.band.displayName} Filtered"))
            }
            if (!isLaserThreat && lowLevelSilentReason != null) {
                val lowNorm = lowLevelSilentReason.uppercase(java.util.Locale.US)
                val lowReason = if (lowNorm.contains("X-BAND") || lowNorm.contains("K-BAND") || lowNorm.contains("SILENT BAND")) {
                    RadarMuteReason.BAND_SILENT
                } else {
                    RadarMuteReason.LOW_BAR
                }
                add(ActiveMuteReasonCandidate(lowReason, lowLevelSilentReason))
            }
            if (isHardwareAutoMute) {
                add(ActiveMuteReasonCandidate(RadarMuteReason.AUTO_MUTE, formatHardwareMuteReasonLabel(RadarMuteReason.AUTO_MUTE)))
            } else if (timedAutoMuteHolding && !isProtectedTimedAutoMuteBand(activeAlert.band) && !prevReason.isNullOrBlank()) {
                add(ActiveMuteReasonCandidate(RadarMuteReason.AUTO_MUTE, prevReason))
            }
        }
        val r8HardwareMuteLabel = if (detectorHardwareMuted) {
            formatHardwareMuteReasonLabel(resolvedHwMuteReason)
        } else {
            null
        }
        val highestPriorityCandidate = resolveHighestPriorityMuteReason(
            userTapLabel = userTapLabel,
            garageOrGpsLossLabel = garageOrGpsLossLabel,
            lockoutLabel = lockoutLabel,
            underSpeedLimitLabel = underSpeedLimitLabel,
            quietRideLabel = quietRideLabel,
            r8HardwareMuteLabel = r8HardwareMuteLabel,
            extraCandidates = secondaryCandidates
        )
        val resolvedNextMute = synchronized(coordinatorStateLock) {
            evaluateBandSafeMuteReasonLocked(
                band = activeAlert.band,
                signatureKey = activeSignatureKey,
                candidate = highestPriorityCandidate,
                nowMs = nowMs
            )
        }
        val nextReason = resolvedNextMute.label

        val didReleaseSpeedMute = nextReason == null && releasedFromSpeedSuppression
        val effectiveAlert = if (didReleaseSpeedMute && activeAlert.isMuted) {
            activeAlert.copy(isMuted = false)
        } else {
            activeAlert
        }

        if (isLockoutSuppressed && !isProtectedTimedAutoMuteBand(activeAlert.band) && !isHardwareLockout && !isHardwareAutoMute) {
            dispatchHardwareMuteIfNeeded(
                alertId = activeAlert.id,
                isHardwareMuted = isAlertHardwareReportedMuted(activeAlert),
                capabilities = capabilities,
                isLockout = true,
                reasonLabel = nextReason ?: "GPS Lockout",
                nowMs = nowMs,
                isQuietRideMuted = isQuietRideHardwareMuted,
                hardwareMuteCode = activeAlert.hardwareMuteCode,
                signatureKey = activeSignatureKey
            )
        } else if (speedQuietReason != null &&
            !isProtectedTimedAutoMuteBand(activeAlert.band) &&
            !isLockoutSuppressed &&
            !isHardwareAutoMute &&
            !isQuietRideHardwareMuted
        ) {
            dispatchHardwareMuteIfNeeded(
                alertId = activeAlert.id,
                isHardwareMuted = isAlertHardwareReportedMuted(activeAlert),
                capabilities = capabilities,
                isLockout = false,
                reasonLabel = speedQuietReason,
                nowMs = nowMs,
                isQuietRideMuted = isQuietRideHardwareMuted,
                hardwareMuteCode = activeAlert.hardwareMuteCode,
                signatureKey = activeSignatureKey
            )
        } else if (didReleaseSpeedMute) {
            synchronized(coordinatorStateLock) {
                hardwareMutedBySpeedSuppressionAlertId = null
                hardwareMutedBySpeedSuppressionBand = null
                lastSpeedQuietMuteAlertId = null
                sessionManager.updateActiveSessionMuteState(false)
            }
            RadarAppState.updateR8MutedValue(false)
            RadarAppState.syncConnectedMuteFlag(false)
            RadarAppState.syncActiveAlertMuteFlag(false)
            RadarAppState.clearManualAlertSuppressionReason()
            if (activeAlert.isMuted) {
                RadarAppState.updateActiveRadarAlert(preserveLaserMetadata(effectiveAlert, activeAlert))
            }
            val sent = dispatchAutomatedUnmuteIfAllowed(
                capabilities = capabilities,
                signatureKey = activeSignatureKey,
                anyNonExemptMuteReasonActive = anyNonExemptMuteReasonActive,
                nowMs = nowMs
            )
            RadarAppState.appendLog(
                "QUIET UNMUTE",
                "Speed exceeded quiet threshold — unmuted detector (BLE TX=${if (sent) "OK" else "skipped"})"
            )
        }

        if (nextReason != prevReason || didReleaseSpeedMute) {
            val activeFreqMhz = effectiveAlert.frequencyMhz ?: Bogey.normalizeGhzToMhz(effectiveAlert.frequencyGhz)
            val activeBand = resolveBandForFrequencyMhz(effectiveAlert.band, activeFreqMhz)
            val isUnidenLaser = capabilities.adapterType == com.example.state.AdapterType.UNIDEN &&
                activeBand == RadarBand.LASER
            val gunHint = if (activeBand == RadarBand.LASER) {
                effectiveAlert.laserGunName?.takeIf { it.isNotBlank() }
            } else {
                RadarSignalIntelligence.identifyGunFamilyHintMhz(activeBand, activeFreqMhz)
            }
            RadarAppState.upsertTrackedBogey(
                bogey = TrackedBogey(
                    key = RadarSignalIntelligence.frequencyKeyMhz(activeBand, activeFreqMhz),
                    alertId = effectiveAlert.id,
                    band = activeBand,
                    frequencyGhz = effectiveAlert.frequencyGhz,
                    direction = effectiveAlert.direction,
                    signalBars = effectiveAlert.signalBars,
                    maxBars = effectiveAlert.maxBars,
                    status = when {
                        isLockoutSuppressed -> BogeyTelemetryStatus.LOCKED_OUT
                        nextReason != null -> BogeyTelemetryStatus.MUTED
                        else -> BogeyTelemetryStatus.LIVE_THREAT
                    },
                    detailLabel = when {
                        isLockoutSuppressed -> nextReason ?: "GPS Lockout"
                        nextReason != null -> listOfNotNull(gunHint, nextReason).joinToString(" • ")
                        else -> gunHint
                    },
                    isInstantOn = effectiveAlert.isInstantOnHit,
                    isCorrelatedThreat = isCorrelatedThreat,
                    isPriority = true,
                    lastSeenMs = nowMs
                ),
                nowMs = nowMs
            )
            RadarAppState.updateRfIntelligence(
                bogeys = maxOf(RadarAppState.activeBogeyCount.value, 1),
                instantOn = effectiveAlert.isInstantOnHit,
                suppressionReason = nextReason
            )
            val dirSegment = if (capabilities.supportsArrows && effectiveAlert.direction != RadarDirection.UNKNOWN) {
                " • ${effectiveAlert.direction.displayName}"
            } else {
                ""
            }
            val bannerTitle = formatBandAndFrequency(effectiveAlert) + dirSegment
            val bannerSubtitle = buildList {
                if (!isUnidenLaser) {
                    add("Signal ${effectiveAlert.signalBars}/${effectiveAlert.maxBars}")
                }
                if (gunHint != null) add(gunHint)
                if (nextReason != null) {
                    add(nextReason)
                } else {
                    add("Active Threat")
                }
            }.joinToString(" • ")
            RadarAppState.postThreatBanner(
                ThreatBanner(
                    id = effectiveAlert.id,
                    title = bannerTitle,
                    subtitle = bannerSubtitle,
                    isRadar = true,
                    isCritical = nextReason == null && (isCorrelatedThreat || effectiveAlert.signalBars >= 5 || effectiveAlert.band == RadarBand.LASER || effectiveAlert.isInstantOnHit),
                    isSilent = nextReason != null,
                    radarBand = activeBand,
                    radarFrequencyGhz = effectiveAlert.frequencyGhz,
                    radarSignalBars = effectiveAlert.signalBars,
                    radarMaxBars = effectiveAlert.maxBars,
                    radarDirection = effectiveAlert.direction,
                    radarGunFamily = gunHint,
                    isCorrelatedThreat = isCorrelatedThreat,
                    isInstantOnHit = effectiveAlert.isInstantOnHit,
                    isGhostTail = false,
                    ghostTailRemainingSec = 0
                )
            )
            onActiveRadarVisualChanged()
            if (nextReason == null) {
                if (didReleaseSpeedMute) {
                    audioManager.clearRadarAnnouncementCooldown(effectiveAlert)
                }
                if (audioManager.shouldAnnounceRadar(effectiveAlert, nowMs)) {
                    audioManager.speakRadarAlert(
                        alert = effectiveAlert,
                        isInstantOn = effectiveAlert.isInstantOnHit,
                        isCorrelatedThreat = isCorrelatedThreat
                    )
                } else {
                    audioManager.maybePlayGeigerTick(effectiveAlert, nowMs)
                }
            } else if (prevReason == null) {
                audioManager.silenceRadarSpeech()
            }
        }
    }

    /**
     * Dispatches [DetectorCommand.Unmute] when a timed mute (`instantMute`, 30s `manualMute`, or
     * per-alert tap mute) expires while a non-ghost radar alert is still active and no other
     * suppression rule continues to hold the alert silent.
     */
    fun handleTimedMuteExpired(
        cachedAutoMuteZones: List<AutoMuteZoneEntity>,
        cachedLockoutRules: List<GeoLockoutRule>,
        nowMs: Long = System.currentTimeMillis(),
        gpsLossState: GpsLossMuteState = RadarAppState.gpsLossMuteState.value,
        settings: RadarHudSettings = RadarAppState.settings.value,
        dispatchFallbackUnmute: Boolean = true
    ): Boolean {
        val activeAlert = RadarAppState.activeRadarAlert.value ?: return false
        if (activeAlert.isGhostTail) return false
        RadarAppState.enforceMuteExpirations(nowMs = nowMs, dispatchFallbackUnmute = false)
        if (RadarAppState.isInstantMuteActive(nowMs) ||
            RadarAppState.isManualMuteActive(nowMs) ||
            RadarAppState.isAlertMuted(activeAlert.id, nowMs)
        ) {
            return false
        }
        val capabilities = RadarAppState.activeDetectorCapabilities.value
        val isConnected = RadarAppState.unidenConnectionState.value is com.example.state.UnidenConnectionState.Connected
        val loc = RadarAppState.currentLocation.value
        val speedMph = RadarAppState.currentSpeedMph.value
        val speedLimitMph = RadarAppState.speedLimitMph.value
        val isProtectedBand = AutoMuteIntelligenceEngine.isRadarBandProtected(activeAlert.band) ||
            activeAlert.isCorrelatedThreat
        val matchedZone = if (settings.autoLockoutsEnabled && !isProtectedBand) {
            AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
                alert = activeAlert,
                location = loc,
                zones = cachedAutoMuteZones,
                capabilities = capabilities,
                speedMph = speedMph
            )
        } else {
            null
        }
        val matchedLockout = if (!isProtectedBand && cachedLockoutRules.isNotEmpty() && loc != null) {
            LockoutEngine.findMatchingLockout(
                alert = activeAlert,
                location = loc,
                lockouts = cachedLockoutRules,
                capabilities = capabilities,
                speedMph = speedMph
            )
        } else {
            null
        }
        val isLaserThreat = activeAlert.band == RadarBand.LASER
        val resolvedHwMuteReason = resolveHardwareMuteReason(activeAlert)
        val isHardwareLockout = !isLaserThreat &&
            (activeAlert.hardwareMuteCode == 3 ||
                activeAlert.hardwareMuteCode == 5 ||
                resolvedHwMuteReason == RadarMuteReason.LOCKOUT)
        val isHardwareAutoMute = !isLaserThreat &&
            (activeAlert.hardwareMuteCode == 4 || resolvedHwMuteReason == RadarMuteReason.AUTO_MUTE)
        val isQuietRideHardwareMuted = !isLaserThreat &&
            (activeAlert.hardwareMuteCode == 6 || resolvedHwMuteReason == RadarMuteReason.LOW_SPEED)
        val speedLimitDecision = evaluateSpeedLimitAutoMuteWithHysteresis(
            alert = activeAlert,
            isCorrelatedThreat = activeAlert.isCorrelatedThreat,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            settings = settings,
            nowMs = nowMs
        )
        val overSpeedLimitOverride = VoiceAlertPolicy.isOverSpeedLimitThreshold(
            currentSpeedMph = speedMph,
            speedLimitMph = speedLimitMph,
            settings = settings
        )
        val speedThresholdMuted = if (isProtectedBand || overSpeedLimitOverride) {
            false
        } else {
            VoiceAlertPolicy.shouldSuppressVoiceForSpeed(
                currentSpeedMph = speedMph,
                speedLimitMph = speedLimitMph,
                settings = settings
            )
        }
        val isProtectedTimedBand = isProtectedTimedAutoMuteBand(activeAlert.band)
        if (isProtectedTimedBand) {
            synchronized(coordinatorStateLock) {
                splitAutoMuteTracker.pruneExpired(nowMs)
            }
        }
        val gpsLossMutedForBand = GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
            state = gpsLossState,
            band = activeAlert.band,
            settings = settings
        )
        val stillRequiresMute = hasAnyActiveNonExemptMuteReason(
            gpsLossMuted = gpsLossMutedForBand,
            lockoutOrAutoMuteZone = !isProtectedTimedBand && (matchedZone != null || matchedLockout != null || isHardwareLockout),
            isHardwareAutoMute = !isProtectedTimedBand && isHardwareAutoMute,
            isQuietRideHardwareMuted = !isProtectedTimedBand && isQuietRideHardwareMuted,
            timedAutoMuteActive = false,
            speedQuietReason = if (isProtectedTimedBand) null else speedLimitDecision.reason,
            speedThresholdMuted = !isProtectedTimedBand && speedThresholdMuted,
            userMuteActive = com.example.uniden.RadarAdapterCoordinator.isManualMuteLatched()
        )
        val shouldDispatchUnmuteTx = shouldReleaseTimedMuteToUnmute(
            band = activeAlert.band,
            gpsLossState = gpsLossState,
            settings = settings,
            otherNonExemptMuteReasonActive = stillRequiresMute,
            dispatchFallbackUnmute = dispatchFallbackUnmute
        )

        RadarAppState.clearManualAlertSuppressionReason()
        synchronized(coordinatorStateLock) {
            hardwareMutedBySpeedSuppressionAlertId = null
            hardwareMutedBySpeedSuppressionBand = null
            lastSpeedQuietMuteAlertId = null
            if (!stillRequiresMute) {
                speedLimitHysteresisState = null
                sessionManager.updateActiveSessionMuteState(false)
                resetMuteReasonLatchLocked()
            }
        }

        val activeSignatureKey = bogeyFreshnessKey(
            activeAlert.band,
            activeAlert.frequencyMhz,
            activeAlert.frequencyGhz
        )
        val sentUnmute = if (!stillRequiresMute) {
            RadarAppState.updateR8MutedValue(false)
            RadarAppState.syncConnectedMuteFlag(false)
            if (activeAlert.isMuted) {
                RadarAppState.updateActiveRadarAlert(
                    preserveLaserMetadata(activeAlert.copy(isMuted = false), activeAlert)
                )
            }
            if (isConnected && shouldDispatchUnmuteTx) {
                val sent = dispatchAutomatedUnmuteIfAllowed(
                    capabilities = capabilities,
                    signatureKey = activeSignatureKey,
                    anyNonExemptMuteReasonActive = false,
                    nowMs = nowMs
                )
                RadarAppState.appendLog(
                    "MUTE",
                    "Timed mute expired during active ${activeAlert.band.displayName} alert — dispatched detector UNMUTE (BLE TX=${if (sent) "OK" else "skipped"})"
                )
                sent
            } else {
                false
            }
        } else {
            false
        }
        reevaluateActiveAlertForSpeedOrLimitChange(
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            cachedAutoMuteZones = cachedAutoMuteZones,
            cachedLockoutRules = cachedLockoutRules,
            nowMs = nowMs
        )
        return sentUnmute
    }

    fun evaluateSpeedMode(
        location: Location,
        isConnected: Boolean,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis(),
        drivingMode: DrivingEnvironmentMode = RadarAppState.drivingEnvironmentMode.value
    ) {
        val speedMph = if (location.hasSpeed()) location.speed * 2.23693629 else RadarAppState.currentSpeedMph.value
        val activeCaps = RadarAppState.activeDetectorCapabilities.value
        if (isConnected &&
            settings.autoR8ModeEnabled &&
            activeCaps.adapterType == com.example.state.AdapterType.UNIDEN
        ) {
            val switched = synchronized(coordinatorStateLock) {
                controller.evaluateLocationAwareModeSwitch(
                    environmentMode = drivingMode,
                    settings = settings,
                    nowMs = nowMs,
                    speedMph = speedMph
                )
            }
            if (switched != null) {
                val sent = sendActiveAdapterCommand(DetectorCommand.SetSensitivityMode(switched))
                val modelName = activeCaps.modelName
                RadarAppState.appendLog(
                    "R8 MODE",
                    "Auto-switched $modelName mode to ${switched.displayName} (${drivingMode.displayName}, ${speedMph.toInt()} mph, ${if (sent) "BLE TX" else "queued"})"
                )
            }
        }
        publishAutomationState()
    }

    fun setManualSensitivityMode(mode: UnidenSensitivityMode): Boolean {
        synchronized(coordinatorStateLock) {
            controller.forceSetMode(mode)
        }
        val sent = sendActiveAdapterCommand(DetectorCommand.SetSensitivityMode(mode))
        publishAutomationState()
        val isConnected = RadarAppState.unidenConnectionState.value is com.example.state.UnidenConnectionState.Connected
        val modelName = if (isConnected) RadarAppState.activeDetectorCapabilities.value.modelName.ifBlank { "Radar" } else "Radar"
        val shortName = if (isConnected) RadarAppState.activeDetectorCapabilities.value.shortName.ifBlank { "Radar" } else "Radar"
        val msg = if (sent) {
            "$modelName sensitivity set to ${mode.displayName}"
        } else {
            "$shortName mode set to ${mode.displayName} locally (link $shortName in Devices)"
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

    fun sendDetectorCommand(command: DetectorCommand): Boolean {
        return when (command) {
            is DetectorCommand.SetSensitivityMode -> setManualSensitivityMode(command.mode)
            DetectorCommand.Mute, DetectorCommand.Unmute -> {
                val sent = sendActiveAdapterCommand(command)
                if (sent) {
                    openPostMuteHoldoverForOutboundUnidenTx(
                        capabilities = RadarAppState.activeDetectorCapabilities.value,
                        expectedMuted = command == DetectorCommand.Mute,
                        nowMs = clockMs()
                    )
                }
                sent
            }
            else -> sendActiveAdapterCommand(command)
        }
    }

    fun syncAutomationState() {
        publishAutomationState()
    }

    fun startNewTripSession() {
        synchronized(coordinatorStateLock) {
            encounterTracker.startNewTrip()
        }
        clearActiveSessionRadarEncounters()
    }

    fun flushIfIdle(nowMs: Long, onCompletedEncounter: (AlertEncounter) -> Unit) {
        lastCompletedEncounterCallback = onCompletedEncounter
        if (RadarAppState.activeDetectorCapabilities.value.adapterType == com.example.state.AdapterType.UNIDEN &&
            com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(nowMs)
        ) {
            return
        }
        val weakThreshold = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
        val completed = synchronized(coordinatorStateLock) {
            encounterTracker.flushIfIdle(
                nowMs = nowMs,
                weakSignalThresholdTen = weakThreshold
            )
        }
        completed?.let { deliverCompletedEncounter(it, onCompletedEncounter) }
    }

    fun forceFlush(): AlertEncounter? {
        val weakThreshold = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
        val completed = synchronized(coordinatorStateLock) {
            encounterTracker.forceFlush(weakSignalThresholdTen = weakThreshold)
        }
        return completed?.also { reconcileCompletedEncounterWithTripSession(it) }
    }

    fun tickGhostTail(nowMs: Long = System.currentTimeMillis()): SessionUpdate {
        val update = synchronized(coordinatorStateLock) {
            sessionManager.tick(nowMs)
        }
        if (update.state == RadarSessionState.GHOST_TAIL && update.displayAlert != null) {
            publishGhostTailVisualState(update, nowMs)
        } else if (update.expiredGhostTail) {
            cancelGhostTailTicker()
            clearAlertHardwareMuteTracking()
            RadarAppState.clearAlertScopedMuteAndSuppressionStates(nowMs)
            RadarAppState.pruneTrackedBogeys(nowMs)
            RadarAppState.updateActiveRadarAlert(null)
            onActiveRadarVisualChanged()
            lastCompletedEncounterCallback?.let { cb ->
                val isUniden = RadarAppState.activeDetectorCapabilities.value.adapterType == com.example.state.AdapterType.UNIDEN
                if (!isUniden || !com.example.uniden.RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(nowMs)) {
                    val weakThreshold = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
                    val completed = synchronized(coordinatorStateLock) {
                        encounterTracker.flushIfIdle(
                            nowMs = nowMs,
                            weakSignalThresholdTen = weakThreshold
                        )
                    }
                    completed?.let { deliverCompletedEncounter(it, cb) }
                }
            }
        }
        return update
    }

    private fun publishGhostTailVisualState(update: SessionUpdate, nowMs: Long) {
        val ghostAlert = update.displayAlert ?: return
        synchronized(coordinatorStateLock) {
            resetMuteReasonLatchLocked()
        }
        val effectiveDurationMs = syncEffectiveGhostTailDurationMs()
        val maxGhostSec = (SessionManager.MAX_GHOST_TAIL_DURATION_MS / 1_000L).toInt()
        val remainingSec = update.ghostTailRemainingSec.coerceIn(1, maxGhostSec)
        RadarAppState.updateActiveRadarAlert(ghostAlert)

        val ghostFreqMhz = ghostAlert.frequencyMhz ?: Bogey.normalizeGhzToMhz(ghostAlert.frequencyGhz)
        val gunHint = RadarSignalIntelligence.identifyGunFamilyHintMhz(
            ghostAlert.band,
            ghostFreqMhz
        )
        RadarAppState.upsertTrackedBogey(
            bogey = TrackedBogey(
                key = RadarSignalIntelligence.frequencyKeyMhz(ghostAlert.band, ghostFreqMhz),
                alertId = ghostAlert.id,
                band = ghostAlert.band,
                frequencyGhz = ghostAlert.frequencyGhz,
                direction = ghostAlert.direction,
                signalBars = ghostAlert.signalBars,
                maxBars = ghostAlert.maxBars,
                status = BogeyTelemetryStatus.LIVE_THREAT,
                detailLabel = listOfNotNull("IO • ${remainingSec}s", gunHint).joinToString(" • "),
                isInstantOn = true,
                isCorrelatedThreat = ghostAlert.isCorrelatedThreat,
                isPriority = true,
                lastSeenMs = nowMs
            ),
            nowMs = nowMs,
            ttlMs = if (effectiveDurationMs > 0L) effectiveDurationMs + 1_000L else 0L
        )
        RadarAppState.updateRfIntelligence(
            bogeys = maxOf(RadarAppState.activeBogeyCount.value, 1),
            instantOn = true,
            suppressionReason = null
        )

        val barsText = "${ghostAlert.signalBars}/${ghostAlert.maxBars}"
        val title = "${formatBandAndFrequency(ghostAlert)} • ${ghostAlert.direction.displayName}"
        val subtitle = buildString {
            append("IO Hold • Peak $barsText")
            if (gunHint != null) append(" • $gunHint")
        }
        // Visual hold only — audio and Geiger ticks remain strictly silent during GHOST_TAIL
        RadarAppState.postThreatBanner(
            ThreatBanner(
                id = ghostAlert.id,
                title = title,
                subtitle = subtitle,
                isRadar = true,
                isCritical = true,
                isSilent = true,
                radarBand = ghostAlert.band,
                radarFrequencyGhz = ghostAlert.frequencyGhz,
                radarSignalBars = ghostAlert.signalBars,
                radarMaxBars = ghostAlert.maxBars,
                radarDirection = ghostAlert.direction,
                radarGunFamily = gunHint,
                isCorrelatedThreat = ghostAlert.isCorrelatedThreat,
                isInstantOnHit = true,
                isGhostTail = true,
                ghostTailRemainingSec = remainingSec
            )
        )
        onActiveRadarVisualChanged()
    }

    private fun startGhostTailTicker(baseNowMs: Long) {
        lastGhostTickBaseNowMs = baseNowMs
        lastGhostTickWallMs = System.currentTimeMillis()
        if (ghostTailTickerJob?.isActive == true) return
        ghostTailTickerJob = scope.launch {
            while (isActive && synchronized(coordinatorStateLock) { sessionManager.isGhostTailActive }) {
                delay(1_000L)
                val wallDelta = (System.currentTimeMillis() - lastGhostTickWallMs).coerceAtLeast(1_000L)
                val syntheticNowMs = lastGhostTickBaseNowMs + wallDelta
                val update = tickGhostTail(syntheticNowMs)
                if (update.state != RadarSessionState.GHOST_TAIL) {
                    break
                }
            }
        }
    }

    private fun cancelGhostTailTicker() {
        ghostTailTickerJob?.cancel()
        ghostTailTickerJob = null
    }

    fun cancelJobs() {
        com.example.uniden.RadarAdapterCoordinator.clearPostMuteTxSilenceHoldover()
        encounterFlushJob?.cancel()
        encounterFlushJob = null
        activeBogeyWatchdogJob?.cancel()
        activeBogeyWatchdogJob = null
        clearTrackedActiveBogeyMap()
        clearActiveSessionRadarEncounters()
        clearReturningLockoutCache()
        synchronized(coordinatorStateLock) {
            resetMuteReasonLatchLocked()
        }
        cancelGhostTailTicker()
    }

    private fun publishAutomationState() {
        val autoModeEnabled = RadarAppState.settings.value.autoR8ModeEnabled
        val snapshot = synchronized(coordinatorStateLock) {
            UnidenAutomationState(
                activeMode = controller.activeSensitivityMode,
                autoModeEnabled = autoModeEnabled,
                lastModeSwitchMs = controller.lastSwitchTimestampMs,
                bsmFilteredCount = controller.totalBsmFilteredCount,
                lastBsmReason = controller.lastBsmReason
            )
        }
        RadarAppState.updateUnidenAutomation(snapshot)
    }
}
