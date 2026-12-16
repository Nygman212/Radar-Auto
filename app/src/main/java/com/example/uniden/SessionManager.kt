package com.example.uniden

import com.example.sabre.AheadFilter
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.UnidenAlert
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Lifecycle state for an active Uniden R8 radar encounter managed by [SessionManager].
 */
enum class RadarSessionState {
    /** No active or pending radar signal. */
    IDLE,
    /** Low-priority / weak off-center signal awaiting 1,500 ms continuous persistence. */
    DEBOUNCING,
    /** Live RF threat currently being received. */
    ACTIVE,
    /**
     * 6-second visual hold following RF drop on an Instant-On (IO) Ka-band encounter
     * whose active RF duration lasted < 3,000 ms. Preserves peak strength, exact frequency,
     * and last directional arrow without re-firing audio.
     */
    GHOST_TAIL
}

/**
 * Deterministic state transition snapshot returned by [SessionManager].
 */
data class SessionUpdate(
    val state: RadarSessionState,
    val displayAlert: UnidenAlert? = null,
    val isInstantOnHit: Boolean = false,
    val isGhostTail: Boolean = false,
    val ghostTailRemainingMs: Long = 0L,
    val ghostTailRemainingSec: Int = 0,
    val bypassDebounceTriggered: Boolean = false,
    val promotedFromGhostTail: Boolean = false,
    val suppressDuplicateTts: Boolean = false,
    val enteredGhostTail: Boolean = false,
    val expiredGhostTail: Boolean = false,
    val droppedDebounceAlert: UnidenAlert? = null
)

/**
 * Manages Uniden R8 radar encounter promotion, Instant-On (IO) Ka-band zero-debounce fast-path,
 * and 6-second visual "IO Ghost Tail" holds:
 *
 * 1. Persistence Debounce (`1,500 ms`):
 *    - Retains a `1,500 ms` continuous persistence debounce for K-band, X-band, and weak/off-center
 *      Ka noise (such as `33.750 GHz` automotive interference at `< 3/10` strength).
 * 2. IO Ka Fast-Path (`0 ms` delay):
 *    - Bypasses the `1,500 ms` debounce immediately whenever a Ka-band packet matches EITHER:
 *      * Frequency within `±0.050 GHz` (strictly `< 50 MHz`) of standard US police Ka centers
 *        (`33.800 GHz`, `34.700 GHz`, or `35.500 GHz`), OR
 *      * Normalized signal strength `>= 3` (out of 10) on any Ka frequency.
 *    - Also bypasses debounce for Laser, POP, and WzSabre-correlated police threats.
 * 3. Instant-On Classification (`< 3,000 ms` active RF) & 6-Second `GHOST_TAIL` Hold:
 *    - When an active Ka session loses RF after `< 3,000 ms` of active reception, it is flagged
 *      `isInstantOnHit = true` and transitions to `GHOST_TAIL` for `6,000 ms`, preserving peak
 *      signal strength, exact frequency, and last directional arrow.
 *    - If the same Ka frequency re-triggers during the 6-second ghost window, it promotes
 *      seamlessly back to `ACTIVE` with `suppressDuplicateTts = true` so voice alerts do not repeat.
 */
class SessionManager {

    companion object {
        const val PERSISTENCE_DEBOUNCE_MS: Long = 1_500L
        const val IO_HIT_MAX_ACTIVE_RF_MS: Long = 3_000L
        const val GHOST_TAIL_DURATION_MS: Long = 6_000L
        const val MIN_GHOST_TAIL_DURATION_MS: Long = 0L
        const val MAX_GHOST_TAIL_DURATION_MS: Long = 10_000L
        const val NON_KA_DROPOUT_BRIDGE_MS: Long = 2_800L
        const val STATIONARY_SPEED_THRESHOLD_MPH: Double = 3.0
        const val STATIONARY_RELOCK_WINDOW_MS: Long = 30_000L
        const val STATIONARY_RELOCK_TOLERANCE_MHZ: Int = 15
        const val STATIONARY_RELOCK_MAX_DISPLACEMENT_METERS: Double = 25.0
        const val POLICE_KA_TOLERANCE_GHZ: Double = 0.050
        const val IO_KA_MIN_STRENGTH_TEN: Int = 3
        private const val POLICE_KA_TOLERANCE_MHZ: Int = 50
        private const val RETRIGGER_FREQ_TOLERANCE_GHZ: Double = 0.005
        private const val RETRIGGER_FREQ_TOLERANCE_MHZ: Int = 5
        private const val DEBOUNCE_GAP_RESET_MS: Long = 2_000L

        val POLICE_KA_CENTERS_GHZ: List<Double> = listOf(33.800, 34.700, 35.500)
        private val POLICE_KA_CENTERS_MHZ: IntArray = intArrayOf(33_800, 34_700, 35_500)

        /**
         * Normalizes Uniden R8 bar counts (typically 1..8, or 1..10) to a 0..10 scale.
         * Uses round-half-to-even so 1/8 -> 1, 2/8 -> 2, 3/8 -> 4, 2/10 -> 2, 3/10 -> 3.
         */
        fun normalizedStrengthTen(signalBars: Int, maxBars: Int = 8): Int {
            if (signalBars <= 0) return 0
            val safeMax = maxBars.coerceAtLeast(1)
            val safeBars = signalBars.coerceIn(1, safeMax)
            return kotlin.math.round(safeBars * 10.0 / safeMax.toDouble()).toInt().coerceIn(1, 10)
        }

        /**
         * Returns true when integer [frequencyMhz] lies inside `±50 MHz` (strictly `< 50 MHz`) of a
         * standard US police Ka center (`33,800`, `34,700`, or `35,500 MHz`).
         */
        fun isNearStandardPoliceKaMhz(frequencyMhz: Int?): Boolean {
            if (frequencyMhz == null || frequencyMhz <= 0) return false
            return POLICE_KA_CENTERS_MHZ.any { centerMhz ->
                abs(frequencyMhz - centerMhz) < POLICE_KA_TOLERANCE_MHZ
            }
        }

        /**
         * Returns true when [frequencyGhz] lies inside `±0.050 GHz` (strictly `< 50 MHz`) of a
         * standard US police Ka center (`33.800`, `34.700`, or `35.500 GHz`).
         * Off-center automotive interference at `33.750 GHz` (`delta == 50 MHz`) returns false.
         */
        fun isNearStandardPoliceKa(frequencyGhz: Double?): Boolean {
            if (frequencyGhz == null || !frequencyGhz.isFinite() || frequencyGhz <= 0.0) return false
            val freqMhz = (frequencyGhz * 1_000.0).roundToInt()
            return isNearStandardPoliceKaMhz(freqMhz)
        }

        fun isInstantOnKaFastPath(bogey: Bogey): Boolean {
            if (bogey.isJunked || bogey.band != RadarBand.KA) return false
            if (isNearStandardPoliceKaMhz(bogey.frequencyMhz)) return true
            return normalizedStrengthTen(bogey.signalStrength, 8) >= IO_KA_MIN_STRENGTH_TEN
        }

        /**
         * Returns true when a Ka-band packet qualifies for the zero-debounce IO Ka fast-path.
         */
        fun isInstantOnKaFastPath(alert: UnidenAlert): Boolean {
            if (alert.isJunked || alert.band != RadarBand.KA) return false
            val freqMhz = alert.frequencyMhz ?: Bogey.normalizeGhzToMhz(alert.frequencyGhz)
            if (isNearStandardPoliceKaMhz(freqMhz)) return true
            return normalizedStrengthTen(alert.signalBars, alert.maxBars) >= IO_KA_MIN_STRENGTH_TEN
        }

        /**
         * Returns true when [alert] should bypass the 1,500 ms persistence debounce and promote
         * immediately (`0 ms` delay) to `ACTIVE`.
         */
        fun shouldBypassDebounce(alert: UnidenAlert): Boolean {
            if (alert.isJunked) return false
            if (isInstantOnKaFastPath(alert)) return true
            return alert.band == RadarBand.LASER ||
                alert.band == RadarBand.POP ||
                alert.isCorrelatedThreat
        }

        fun matchesSameSourceMhz(
            bandA: RadarBand,
            freqAMhz: Int?,
            bandB: RadarBand,
            freqBMhz: Int?
        ): Boolean {
            if (bandA != bandB) return false
            if (freqAMhz == null || freqBMhz == null) return freqAMhz == freqBMhz
            return RadarSignalIntelligence.frequenciesMatchMhz(freqAMhz, freqBMhz, RETRIGGER_FREQ_TOLERANCE_MHZ)
        }

        /**
         * Matches two radar signals by band and frequency within [RETRIGGER_FREQ_TOLERANCE_GHZ].
         */
        fun matchesSameSource(
            bandA: RadarBand,
            freqA: Double?,
            bandB: RadarBand,
            freqB: Double?
        ): Boolean = matchesSameSourceMhz(
            bandA = bandA,
            freqAMhz = Bogey.normalizeGhzToMhz(freqA),
            bandB = bandB,
            freqBMhz = Bogey.normalizeGhzToMhz(freqB)
        )

        fun isSameKaFrequencyMhz(ghostFreqMhz: Int?, incomingFreqMhz: Int?): Boolean {
            if (ghostFreqMhz == null || incomingFreqMhz == null) return true
            return RadarSignalIntelligence.frequenciesMatchMhz(
                ghostFreqMhz,
                incomingFreqMhz,
                RETRIGGER_FREQ_TOLERANCE_MHZ
            )
        }

        /**
         * Returns true when a Ka-band re-trigger packet matches the held Ghost Tail frequency.
         */
        fun isSameKaFrequency(ghostFreqGhz: Double?, incomingFreqGhz: Double?): Boolean =
            isSameKaFrequencyMhz(
                ghostFreqMhz = Bogey.normalizeGhzToMhz(ghostFreqGhz),
                incomingFreqMhz = Bogey.normalizeGhzToMhz(incomingFreqGhz)
            )

        fun matchesStationaryRelockMhz(
            bandA: RadarBand,
            freqAMhz: Int?,
            bandB: RadarBand,
            freqBMhz: Int?
        ): Boolean {
            if (bandA != bandB) return false
            if (freqAMhz == null || freqBMhz == null) return true
            return RadarSignalIntelligence.frequenciesMatchMhz(
                freqAMhz,
                freqBMhz,
                STATIONARY_RELOCK_TOLERANCE_MHZ
            )
        }

        internal fun isWithinStationaryDisplacement(
            latA: Double?,
            lngA: Double?,
            latB: Double?,
            lngB: Double?
        ): Boolean {
            if (latA == null || lngA == null || latB == null || lngB == null) return true
            if (!latA.isFinite() || !lngA.isFinite() || !latB.isFinite() || !lngB.isFinite()) return true
            return AheadFilter.haversineMeters(
                LatLngPoint(latA, lngA),
                LatLngPoint(latB, lngB)
            ) < STATIONARY_RELOCK_MAX_DISPLACEMENT_METERS
        }

        /**
         * Returns true ONLY for X-band signals strictly below [minAlertBars] (clamped to `2..8`).
         * Never applies to Ka-band, Laser, MRCD, K-band, POP, or Gatso.
         */
        fun isXBandBelowThreshold(
            alert: UnidenAlert?,
            minAlertBars: Int
        ): Boolean {
            if (alert == null || alert.band != RadarBand.X) return false
            val clampedMin = minAlertBars.coerceIn(
                com.example.state.RadarHudSettings.MIN_X_BAND_MIN_ALERT_BARS,
                com.example.state.RadarHudSettings.MAX_X_BAND_MIN_ALERT_BARS
            )
            return alert.signalBars < clampedMin
        }
    }

    private data class DebounceCandidate(
        val sessionId: String,
        val band: RadarBand,
        val frequencyGhz: Double?,
        val frequencyMhz: Int?,
        val startedAtMs: Long,
        var lastSeenAtMs: Long,
        var peakSignalBars: Int,
        var maxBars: Int,
        var lastDirection: RadarDirection,
        var latestAlert: UnidenAlert,
        var anchorLat: Double? = null,
        var anchorLng: Double? = null
    )

    private data class ActiveSession(
        val sessionId: String,
        val band: RadarBand,
        var frequencyGhz: Double?,
        var frequencyMhz: Int?,
        var activeRfStartedAtMs: Long,
        var lastRfSeenAtMs: Long,
        var peakSignalBars: Int,
        var maxBars: Int,
        var lastDirection: RadarDirection,
        var isInstantOnHit: Boolean,
        var latestAlert: UnidenAlert,
        var anchorLat: Double? = null,
        var anchorLng: Double? = null
    )

    private data class GhostTailSession(
        val sessionId: String,
        val templateAlert: UnidenAlert,
        val band: RadarBand,
        val frequencyGhz: Double?,
        val frequencyMhz: Int?,
        val peakSignalBars: Int,
        val maxBars: Int,
        val lastDirection: RadarDirection,
        val startedAtMs: Long,
        val expiresAtMs: Long,
        val anchorLat: Double? = null,
        val anchorLng: Double? = null
    )

    private data class ClosedSessionMemory(
        val sessionId: String,
        val band: RadarBand,
        val frequencyGhz: Double?,
        val frequencyMhz: Int?,
        val lastDirection: RadarDirection,
        val closedAtMs: Long,
        val anchorLat: Double? = null,
        val anchorLng: Double? = null
    )

    var currentState: RadarSessionState = RadarSessionState.IDLE
        private set

    private var debounceCandidate: DebounceCandidate? = null
    private var activeSession: ActiveSession? = null
    private var ghostSession: GhostTailSession? = null
    private var lastClosedSession: ClosedSessionMemory? = null
    private var lastSuppressedXBandAtMs: Long = 0L

    @Volatile
    var ghostTailDurationMs: Long = GHOST_TAIL_DURATION_MS
        private set

    fun setGhostTailDurationMs(durationMs: Long) {
        ghostTailDurationMs = durationMs.coerceIn(MIN_GHOST_TAIL_DURATION_MS, MAX_GHOST_TAIL_DURATION_MS)
    }

    val isGhostTailActive: Boolean
        get() = currentState == RadarSessionState.GHOST_TAIL && ghostSession != null

    val activeGhostRemainingMs: Long
        get() {
            val ghost = ghostSession ?: return 0L
            return (ghost.expiresAtMs - System.currentTimeMillis()).coerceAtLeast(0L)
        }

    fun reset() {
        currentState = RadarSessionState.IDLE
        debounceCandidate = null
        activeSession = null
        ghostSession = null
        lastClosedSession = null
        lastSuppressedXBandAtMs = 0L
    }

    /**
     * Synchronizes the hardware mute flag on an active (or stationary-bridged) session so
     * explicit unmutes and timed mute expirations do not replay a stale `isMuted` flag.
     */
    fun updateActiveSessionMuteState(isMuted: Boolean) {
        val active = activeSession ?: return
        if (active.latestAlert.isMuted != isMuted) {
            active.latestAlert = active.latestAlert.copy(isMuted = isMuted)
        }
    }

    /**
     * Advances any active `GHOST_TAIL` countdown timer at [nowMs] without an incoming RF packet.
     */
    fun tick(nowMs: Long = System.currentTimeMillis()): SessionUpdate {
        val ghost = ghostSession
        if (currentState == RadarSessionState.GHOST_TAIL && ghost != null) {
            return buildGhostTailUpdate(ghost, nowMs, entered = false)
        }
        val active = activeSession
        if (currentState == RadarSessionState.ACTIVE && active != null) {
            return SessionUpdate(
                state = RadarSessionState.ACTIVE,
                displayAlert = active.latestAlert.copy(
                    id = active.sessionId,
                    isInstantOnHit = active.isInstantOnHit,
                    isGhostTail = false,
                    ghostTailRemainingSec = 0
                ),
                isInstantOnHit = active.isInstantOnHit,
                isGhostTail = false
            )
        }
        return SessionUpdate(state = currentState, displayAlert = null)
    }

    /**
     * Processes a normalized [Bogey] (or `null` when RF signal clears) taking [capabilities] into account.
     * Any bogey with `isJunked == true` is rejected.
     */
    fun onBogey(
        bogey: Bogey?,
        capabilities: DetectorCapabilities = DetectorCapabilities.UNIDEN_R8,
        isCorrelatedThreat: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): SessionUpdate {
        if (bogey == null || bogey.isJunked) {
            return onPacket(null, nowMs)
        }
        val normalizedBogey = if (!capabilities.supportsArrows && bogey.direction != RadarDirection.UNKNOWN) {
            bogey.copy(direction = RadarDirection.UNKNOWN)
        } else {
            bogey
        }
        return onPacket(
            alert = normalizedBogey.toUnidenAlert(
                timestampMs = nowMs,
                isCorrelatedThreat = isCorrelatedThreat
            ),
            nowMs = nowMs
        )
    }

    /**
     * Processes a normalized [Bogey] frame (selecting the highest-priority non-junked bogey).
     */
    fun onBogeyFrame(
        bogeys: List<Bogey>,
        capabilities: DetectorCapabilities = DetectorCapabilities.UNIDEN_R8,
        isCorrelatedThreat: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): SessionUpdate {
        val validBogeys = bogeys.filterNot { it.isJunked }
        val primary = validBogeys.firstOrNull { it.isPriority } ?: validBogeys.firstOrNull()
        return onBogey(
            bogey = primary,
            capabilities = capabilities,
            isCorrelatedThreat = isCorrelatedThreat,
            nowMs = nowMs
        )
    }

    /**
     * Processes an incoming Uniden R8 packet (or `null` when RF signal clears) at [nowMs].
     *
     * When [speedMph] is `< 3.0 mph` (stopped at a light/intersection), preserves the active
     * encounter across brief non-Ka dropouts (`2,800 ms`) and coalesces same-band re-locks
     * within `±15 MHz` (or null frequency) for `30 s` within `< 25 m` displacement without
     * regenerating the session ID or re-firing duplicate TTS.
     */
    fun onPacket(
        alert: UnidenAlert?,
        nowMs: Long = System.currentTimeMillis(),
        speedMph: Double? = null,
        lat: Double? = null,
        lng: Double? = null,
        xBandMinAlertBars: Int = 1
    ): SessionUpdate {
        val isStationary = speedMph != null && speedMph.isFinite() && speedMph < STATIONARY_SPEED_THRESHOLD_MPH
        if (alert == null || alert.isJunked) {
            return handleSignalLoss(nowMs, isStationary = isStationary, lat = lat, lng = lng)
        }
        val xThresholdActive = alert.band == RadarBand.X &&
            xBandMinAlertBars >= com.example.state.RadarHudSettings.MIN_X_BAND_MIN_ALERT_BARS
        if (xThresholdActive && isXBandBelowThreshold(alert, xBandMinAlertBars)) {
            lastSuppressedXBandAtMs = nowMs
            // Suppress X-band below threshold without creating/keeping an active X-band session
            if (activeSession?.band == RadarBand.X || debounceCandidate?.band == RadarBand.X) {
                return handleSignalLoss(nowMs, isStationary = isStationary, lat = lat, lng = lng)
            }
            return tick(nowMs)
        }
        val xCrossedThresholdImmediately = xThresholdActive &&
            lastSuppressedXBandAtMs > 0L &&
            (nowMs - lastSuppressedXBandAtMs) in 0L..5_000L

        val incomingFreqMhz = alert.frequencyMhz ?: Bogey.normalizeGhzToMhz(alert.frequencyGhz)

        // 1. Check active GHOST_TAIL first
        val ghost = ghostSession
        if (currentState == RadarSessionState.GHOST_TAIL && ghost != null) {
            if (nowMs >= ghost.expiresAtMs) {
                rememberClosedSession(
                    sessionId = ghost.sessionId,
                    band = ghost.band,
                    frequencyGhz = ghost.frequencyGhz,
                    frequencyMhz = ghost.frequencyMhz,
                    lastDirection = ghost.lastDirection,
                    closedAtMs = ghost.expiresAtMs,
                    lat = ghost.anchorLat ?: lat,
                    lng = ghost.anchorLng ?: lng
                )
                ghostSession = null
                currentState = RadarSessionState.IDLE
            } else {
                // Same Ka frequency re-triggers seamlessly back to ACTIVE without duplicate TTS
                if (alert.band == RadarBand.KA && isSameKaFrequencyMhz(ghost.frequencyMhz, incomingFreqMhz)) {
                    val effectiveDirection = if (alert.direction != RadarDirection.UNKNOWN) {
                        alert.direction
                    } else {
                        ghost.lastDirection
                    }
                    val promotedPeak = maxOf(ghost.peakSignalBars, alert.signalBars)
                    val promotedMax = maxOf(ghost.maxBars, alert.maxBars.coerceAtLeast(1))
                    val liveAlert = alert.copy(
                        id = ghost.sessionId,
                        direction = effectiveDirection,
                        isInstantOnHit = true,
                        isGhostTail = false,
                        ghostTailRemainingSec = 0
                    )
                    val resolvedMhz = incomingFreqMhz ?: ghost.frequencyMhz
                    ghostSession = null
                    debounceCandidate = null
                    activeSession = ActiveSession(
                        sessionId = ghost.sessionId,
                        band = RadarBand.KA,
                        frequencyGhz = alert.frequencyGhz ?: Bogey.mhzToGhz(resolvedMhz) ?: ghost.frequencyGhz,
                        frequencyMhz = resolvedMhz,
                        activeRfStartedAtMs = nowMs,
                        lastRfSeenAtMs = nowMs,
                        peakSignalBars = promotedPeak,
                        maxBars = promotedMax,
                        lastDirection = effectiveDirection,
                        isInstantOnHit = true,
                        latestAlert = liveAlert,
                        anchorLat = ghost.anchorLat ?: lat,
                        anchorLng = ghost.anchorLng ?: lng
                    )
                    currentState = RadarSessionState.ACTIVE
                    return SessionUpdate(
                        state = RadarSessionState.ACTIVE,
                        displayAlert = liveAlert,
                        isInstantOnHit = true,
                        isGhostTail = false,
                        bypassDebounceTriggered = true,
                        promotedFromGhostTail = true,
                        suppressDuplicateTts = true
                    )
                }

                // A distinct high-priority threat (e.g. Laser or a different police Ka source) supersedes Ghost Tail
                if (shouldBypassDebounce(alert)) {
                    ghostSession = null
                    return promoteImmediatelyToActive(
                        alert = alert,
                        nowMs = nowMs,
                        bypassTriggered = true,
                        lat = lat,
                        lng = lng
                    )
                }

                // Weak/low-priority K/X/off-center Ka noise does NOT wipe an active police Ka Ghost Tail
                return buildGhostTailUpdate(ghost, nowMs, entered = false)
            }
        }

        // 2. Check existing ACTIVE session
        val active = activeSession
        if (currentState == RadarSessionState.ACTIVE && active != null) {
            val matchesActive = matchesSameSourceMhz(active.band, active.frequencyMhz, alert.band, incomingFreqMhz) ||
                (isStationary &&
                    matchesStationaryRelockMhz(active.band, active.frequencyMhz, alert.band, incomingFreqMhz) &&
                    isWithinStationaryDisplacement(active.anchorLat, active.anchorLng, lat, lng))

            if (matchesActive) {
                active.lastRfSeenAtMs = nowMs
                active.peakSignalBars = maxOf(active.peakSignalBars, alert.signalBars)
                active.maxBars = maxOf(active.maxBars, alert.maxBars.coerceAtLeast(1))
                if (incomingFreqMhz != null && incomingFreqMhz > 0) {
                    active.frequencyMhz = incomingFreqMhz
                    active.frequencyGhz = alert.frequencyGhz ?: Bogey.mhzToGhz(incomingFreqMhz)
                } else if (alert.frequencyGhz != null && alert.frequencyGhz > 0.0) {
                    active.frequencyGhz = alert.frequencyGhz
                }
                if (alert.direction != RadarDirection.UNKNOWN) {
                    active.lastDirection = alert.direction
                }
                if (active.anchorLat == null && lat != null && lng != null) {
                    active.anchorLat = lat
                    active.anchorLng = lng
                }
                val liveAlert = alert.copy(
                    id = active.sessionId,
                    direction = active.lastDirection,
                    isInstantOnHit = active.isInstantOnHit,
                    isGhostTail = false,
                    ghostTailRemainingSec = 0
                )
                active.latestAlert = liveAlert
                return SessionUpdate(
                    state = RadarSessionState.ACTIVE,
                    displayAlert = liveAlert,
                    isInstantOnHit = active.isInstantOnHit,
                    isGhostTail = false
                )
            }

            // Different band/frequency arrived while ACTIVE
            if (shouldBypassDebounce(alert)) {
                rememberClosedSession(
                    sessionId = active.sessionId,
                    band = active.band,
                    frequencyGhz = active.frequencyGhz,
                    frequencyMhz = active.frequencyMhz,
                    lastDirection = active.lastDirection,
                    closedAtMs = nowMs,
                    lat = active.anchorLat ?: lat,
                    lng = active.anchorLng ?: lng
                )
                return promoteImmediatelyToActive(
                    alert = alert,
                    nowMs = nowMs,
                    bypassTriggered = true,
                    lat = lat,
                    lng = lng
                )
            }

            // If active session was a short Ka burst (< 3,000 ms), preserve it in GHOST_TAIL rather than letting K/X noise drop it
            if (active.band == RadarBand.KA &&
                (active.lastRfSeenAtMs - active.activeRfStartedAtMs).coerceAtLeast(0L) < IO_HIT_MAX_ACTIVE_RF_MS &&
                ghostTailDurationMs > 0L
            ) {
                return enterGhostTail(active, nowMs)
            }

            // Otherwise begin debouncing the new non-fast-path source
            rememberClosedSession(
                sessionId = active.sessionId,
                band = active.band,
                frequencyGhz = active.frequencyGhz,
                frequencyMhz = active.frequencyMhz,
                lastDirection = active.lastDirection,
                closedAtMs = nowMs,
                lat = active.anchorLat ?: lat,
                lng = active.anchorLng ?: lng
            )
            activeSession = null
            return beginOrAdvanceDebounce(alert, nowMs, lat = lat, lng = lng)
        }

        // 3. Check short non-Ka dropout bridge (<= 2.8s) or stationary re-lock coalescing (< 3 mph, ±15 MHz, 30s, < 25m)
        val closed = lastClosedSession
        if (closed != null) {
            val sinceClosedMs = (nowMs - closed.closedAtMs).coerceAtLeast(0L)
            val nonKaShortBridge = closed.band != RadarBand.KA &&
                sinceClosedMs <= NON_KA_DROPOUT_BRIDGE_MS &&
                matchesSameSourceMhz(closed.band, closed.frequencyMhz, alert.band, incomingFreqMhz)
            val stationaryRelock = isStationary &&
                sinceClosedMs <= STATIONARY_RELOCK_WINDOW_MS &&
                matchesStationaryRelockMhz(closed.band, closed.frequencyMhz, alert.band, incomingFreqMhz) &&
                isWithinStationaryDisplacement(closed.anchorLat, closed.anchorLng, lat, lng)

            if (nonKaShortBridge || stationaryRelock) {
                val effectiveDirection = if (alert.direction != RadarDirection.UNKNOWN) {
                    alert.direction
                } else {
                    closed.lastDirection
                }
                val resolvedMhz = incomingFreqMhz ?: closed.frequencyMhz
                val bridgedAlert = alert.copy(
                    id = closed.sessionId,
                    direction = effectiveDirection,
                    frequencyMhz = resolvedMhz,
                    frequencyGhz = alert.frequencyGhz ?: Bogey.mhzToGhz(resolvedMhz) ?: closed.frequencyGhz
                )
                return promoteImmediatelyToActive(
                    alert = bridgedAlert,
                    nowMs = nowMs,
                    bypassTriggered = shouldBypassDebounce(alert),
                    overrideSessionId = closed.sessionId,
                    suppressDuplicateTts = true,
                    lat = closed.anchorLat ?: lat,
                    lng = closed.anchorLng ?: lng
                )
            }
        }

        // 4. IDLE or DEBOUNCING -> fast-path, immediate X-band threshold crossing, or 1,500 ms persistence debounce
        if (shouldBypassDebounce(alert) || xCrossedThresholdImmediately) {
            lastSuppressedXBandAtMs = 0L
            return promoteImmediatelyToActive(
                alert = alert,
                nowMs = nowMs,
                bypassTriggered = true,
                lat = lat,
                lng = lng
            )
        }
        return beginOrAdvanceDebounce(alert, nowMs, lat = lat, lng = lng)
    }

    private fun handleSignalLoss(
        nowMs: Long,
        isStationary: Boolean = false,
        lat: Double? = null,
        lng: Double? = null
    ): SessionUpdate {
        val ghost = ghostSession
        if (currentState == RadarSessionState.GHOST_TAIL && ghost != null) {
            return buildGhostTailUpdate(ghost, nowMs, entered = false)
        }

        val active = activeSession
        if (currentState == RadarSessionState.ACTIVE && active != null) {
            val activeRfDurationMs = (active.lastRfSeenAtMs - active.activeRfStartedAtMs).coerceAtLeast(0L)
            if (active.band == RadarBand.KA && activeRfDurationMs < IO_HIT_MAX_ACTIVE_RF_MS) {
                return enterGhostTail(active, nowMs)
            }
            // Hold brief non-Ka null heartbeat dropouts while stationary (< 3 mph) so the active card & ID don't flicker
            val sinceLastRfMs = (nowMs - active.lastRfSeenAtMs).coerceAtLeast(0L)
            if (isStationary && active.band != RadarBand.KA && sinceLastRfMs < NON_KA_DROPOUT_BRIDGE_MS) {
                return SessionUpdate(
                    state = RadarSessionState.ACTIVE,
                    displayAlert = active.latestAlert.copy(
                        id = active.sessionId,
                        isInstantOnHit = active.isInstantOnHit,
                        isGhostTail = false,
                        ghostTailRemainingSec = 0
                    ),
                    isInstantOnHit = active.isInstantOnHit,
                    isGhostTail = false,
                    suppressDuplicateTts = true
                )
            }
            rememberClosedSession(
                sessionId = active.sessionId,
                band = active.band,
                frequencyGhz = active.frequencyGhz,
                frequencyMhz = active.frequencyMhz,
                lastDirection = active.lastDirection,
                closedAtMs = nowMs,
                lat = active.anchorLat ?: lat,
                lng = active.anchorLng ?: lng
            )
            activeSession = null
            debounceCandidate = null
            currentState = RadarSessionState.IDLE
            return SessionUpdate(
                state = RadarSessionState.IDLE,
                displayAlert = null,
                isInstantOnHit = active.isInstantOnHit
            )
        }

        // Signal dropped during DEBOUNCING -> reject transient noise from HUD while surfacing
        // the peak debounced alert snapshot so valid Quiet-Ride encounters stay aligned with GPX.
        val droppedCandidate = debounceCandidate?.let { candidate ->
            candidate.latestAlert.copy(
                id = candidate.sessionId,
                signalBars = candidate.peakSignalBars,
                maxBars = candidate.maxBars,
                direction = candidate.lastDirection,
                frequencyGhz = candidate.frequencyGhz,
                frequencyMhz = candidate.frequencyMhz
            )
        }
        debounceCandidate = null
        currentState = RadarSessionState.IDLE
        return SessionUpdate(
            state = RadarSessionState.IDLE,
            displayAlert = null,
            droppedDebounceAlert = droppedCandidate
        )
    }

    private fun rememberClosedSession(
        sessionId: String,
        band: RadarBand,
        frequencyGhz: Double?,
        frequencyMhz: Int?,
        lastDirection: RadarDirection,
        closedAtMs: Long,
        lat: Double?,
        lng: Double?
    ) {
        lastClosedSession = ClosedSessionMemory(
            sessionId = sessionId,
            band = band,
            frequencyGhz = frequencyGhz,
            frequencyMhz = frequencyMhz,
            lastDirection = lastDirection,
            closedAtMs = closedAtMs,
            anchorLat = lat,
            anchorLng = lng
        )
    }

    private fun promoteImmediatelyToActive(
        alert: UnidenAlert,
        nowMs: Long,
        bypassTriggered: Boolean,
        overrideSessionId: String? = null,
        suppressDuplicateTts: Boolean = false,
        lat: Double? = null,
        lng: Double? = null
    ): SessionUpdate {
        debounceCandidate = null
        ghostSession = null
        val stableId = overrideSessionId ?: alert.id
        val liveAlert = alert.copy(
            id = stableId,
            isInstantOnHit = alert.isInstantOnHit,
            isGhostTail = false,
            ghostTailRemainingSec = 0
        )
        val resolvedMhz = alert.frequencyMhz ?: Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        activeSession = ActiveSession(
            sessionId = stableId,
            band = alert.band,
            frequencyGhz = alert.frequencyGhz ?: Bogey.mhzToGhz(resolvedMhz),
            frequencyMhz = resolvedMhz,
            activeRfStartedAtMs = nowMs,
            lastRfSeenAtMs = nowMs,
            peakSignalBars = alert.signalBars,
            maxBars = alert.maxBars.coerceAtLeast(1),
            lastDirection = alert.direction,
            isInstantOnHit = alert.isInstantOnHit,
            latestAlert = liveAlert,
            anchorLat = lat,
            anchorLng = lng
        )
        currentState = RadarSessionState.ACTIVE
        return SessionUpdate(
            state = RadarSessionState.ACTIVE,
            displayAlert = liveAlert,
            isInstantOnHit = alert.isInstantOnHit,
            isGhostTail = false,
            bypassDebounceTriggered = bypassTriggered,
            suppressDuplicateTts = suppressDuplicateTts
        )
    }

    private fun beginOrAdvanceDebounce(
        alert: UnidenAlert,
        nowMs: Long,
        lat: Double? = null,
        lng: Double? = null
    ): SessionUpdate {
        val incomingFreqMhz = alert.frequencyMhz ?: Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        val existing = debounceCandidate
        val sameSource = existing != null &&
            matchesSameSourceMhz(existing.band, existing.frequencyMhz, alert.band, incomingFreqMhz) &&
            (nowMs - existing.lastSeenAtMs) <= DEBOUNCE_GAP_RESET_MS

        if (sameSource) {
            existing.lastSeenAtMs = nowMs
            existing.peakSignalBars = maxOf(existing.peakSignalBars, alert.signalBars)
            existing.maxBars = maxOf(existing.maxBars, alert.maxBars.coerceAtLeast(1))
            if (alert.direction != RadarDirection.UNKNOWN) {
                existing.lastDirection = alert.direction
            }
            if (existing.anchorLat == null && lat != null && lng != null) {
                existing.anchorLat = lat
                existing.anchorLng = lng
            }
            existing.latestAlert = alert
            val elapsedMs = (nowMs - existing.startedAtMs).coerceAtLeast(0L)
            if (elapsedMs >= PERSISTENCE_DEBOUNCE_MS) {
                debounceCandidate = null
                val liveAlert = alert.copy(
                    id = existing.sessionId,
                    direction = existing.lastDirection,
                    isInstantOnHit = false,
                    isGhostTail = false,
                    ghostTailRemainingSec = 0
                )
                val resolvedMhz = incomingFreqMhz ?: existing.frequencyMhz
                activeSession = ActiveSession(
                    sessionId = existing.sessionId,
                    band = alert.band,
                    frequencyGhz = alert.frequencyGhz ?: Bogey.mhzToGhz(resolvedMhz) ?: existing.frequencyGhz,
                    frequencyMhz = resolvedMhz,
                    activeRfStartedAtMs = existing.startedAtMs,
                    lastRfSeenAtMs = nowMs,
                    peakSignalBars = existing.peakSignalBars,
                    maxBars = existing.maxBars,
                    lastDirection = existing.lastDirection,
                    isInstantOnHit = false,
                    latestAlert = liveAlert,
                    anchorLat = existing.anchorLat ?: lat,
                    anchorLng = existing.anchorLng ?: lng
                )
                currentState = RadarSessionState.ACTIVE
                return SessionUpdate(
                    state = RadarSessionState.ACTIVE,
                    displayAlert = liveAlert,
                    isInstantOnHit = false,
                    isGhostTail = false,
                    bypassDebounceTriggered = false
                )
            }
            currentState = RadarSessionState.DEBOUNCING
            return SessionUpdate(state = RadarSessionState.DEBOUNCING, displayAlert = null)
        }

        debounceCandidate = DebounceCandidate(
            sessionId = alert.id,
            band = alert.band,
            frequencyGhz = alert.frequencyGhz ?: Bogey.mhzToGhz(incomingFreqMhz),
            frequencyMhz = incomingFreqMhz,
            startedAtMs = nowMs,
            lastSeenAtMs = nowMs,
            peakSignalBars = alert.signalBars,
            maxBars = alert.maxBars.coerceAtLeast(1),
            lastDirection = alert.direction,
            latestAlert = alert,
            anchorLat = lat,
            anchorLng = lng
        )
        currentState = RadarSessionState.DEBOUNCING
        return SessionUpdate(state = RadarSessionState.DEBOUNCING, displayAlert = null)
    }

    private fun enterGhostTail(active: ActiveSession, nowMs: Long): SessionUpdate {
        val configuredDurationMs = ghostTailDurationMs.coerceIn(
            MIN_GHOST_TAIL_DURATION_MS,
            MAX_GHOST_TAIL_DURATION_MS
        )
        activeSession = null
        debounceCandidate = null
        if (configuredDurationMs <= 0L) {
            rememberClosedSession(
                sessionId = active.sessionId,
                band = active.band,
                frequencyGhz = active.frequencyGhz,
                frequencyMhz = active.frequencyMhz,
                lastDirection = active.lastDirection,
                closedAtMs = nowMs,
                lat = active.anchorLat,
                lng = active.anchorLng
            )
            ghostSession = null
            currentState = RadarSessionState.IDLE
            return SessionUpdate(
                state = RadarSessionState.IDLE,
                displayAlert = null,
                isInstantOnHit = true,
                isGhostTail = false,
                ghostTailRemainingMs = 0L,
                ghostTailRemainingSec = 0
            )
        }
        val maxGhostSec = (MAX_GHOST_TAIL_DURATION_MS / 1_000L).toInt()
        val initialRemainingSec = ceil(configuredDurationMs / 1_000.0).toInt().coerceIn(1, maxGhostSec)
        val ghost = GhostTailSession(
            sessionId = active.sessionId,
            templateAlert = active.latestAlert.copy(
                id = active.sessionId,
                band = active.band,
                frequencyGhz = active.frequencyGhz,
                signalBars = active.peakSignalBars,
                maxBars = active.maxBars,
                direction = active.lastDirection,
                isInstantOnHit = true,
                isGhostTail = true,
                ghostTailRemainingSec = initialRemainingSec,
                timestampMs = nowMs
            ),
            band = active.band,
            frequencyGhz = active.frequencyGhz,
            frequencyMhz = active.frequencyMhz,
            peakSignalBars = active.peakSignalBars,
            maxBars = active.maxBars,
            lastDirection = active.lastDirection,
            startedAtMs = nowMs,
            expiresAtMs = nowMs + configuredDurationMs,
            anchorLat = active.anchorLat,
            anchorLng = active.anchorLng
        )
        ghostSession = ghost
        currentState = RadarSessionState.GHOST_TAIL
        return buildGhostTailUpdate(ghost, nowMs, entered = true)
    }

    private fun buildGhostTailUpdate(
        ghost: GhostTailSession,
        nowMs: Long,
        entered: Boolean
    ): SessionUpdate {
        val remainingMs = (ghost.expiresAtMs - nowMs).coerceAtLeast(0L)
        if (remainingMs <= 0L) {
            rememberClosedSession(
                sessionId = ghost.sessionId,
                band = ghost.band,
                frequencyGhz = ghost.frequencyGhz,
                frequencyMhz = ghost.frequencyMhz,
                lastDirection = ghost.lastDirection,
                closedAtMs = nowMs,
                lat = ghost.anchorLat,
                lng = ghost.anchorLng
            )
            ghostSession = null
            currentState = RadarSessionState.IDLE
            return SessionUpdate(
                state = RadarSessionState.IDLE,
                displayAlert = null,
                isInstantOnHit = true,
                isGhostTail = false,
                ghostTailRemainingMs = 0L,
                ghostTailRemainingSec = 0,
                expiredGhostTail = true
            )
        }
        val maxGhostSec = (MAX_GHOST_TAIL_DURATION_MS / 1_000L).toInt()
        val remainingSec = ceil(remainingMs / 1_000.0).toInt().coerceIn(1, maxGhostSec)
        val ghostAlert = ghost.templateAlert.copy(
            id = ghost.sessionId,
            signalBars = ghost.peakSignalBars,
            maxBars = ghost.maxBars,
            frequencyGhz = ghost.frequencyGhz,
            direction = ghost.lastDirection,
            isInstantOnHit = true,
            isGhostTail = true,
            ghostTailRemainingSec = remainingSec,
            timestampMs = nowMs
        )
        return SessionUpdate(
            state = RadarSessionState.GHOST_TAIL,
            displayAlert = ghostAlert,
            isInstantOnHit = true,
            isGhostTail = true,
            ghostTailRemainingMs = remainingMs,
            ghostTailRemainingSec = remainingSec,
            enteredGhostTail = entered
        )
    }
}
