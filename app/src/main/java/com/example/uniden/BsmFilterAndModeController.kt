package com.example.uniden

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.service.DrivingEnvironmentMode
import com.example.state.Bogey
import com.example.state.BsmManufacturer
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.state.UnidenSensitivityMode
import java.util.Locale
import kotlin.math.abs

data class BsmEvaluation(
    val isLikelyBsm: Boolean,
    val shouldSuppressAudio: Boolean,
    val reason: String? = null,
    val matchedManufacturer: BsmManufacturer? = null,
    val effectiveThreshold: Int = 0,
    val isPoliceSafeguardBypass: Boolean = false
)

/**
 * Provides two R8 intelligence capabilities:
 * 1) Manufacturer-aware dynamic K-band Blind Spot Monitor (BSM) suppression engine
 *    (24.050–24.250 GHz across 10 OEM platforms, Level 1–8 threshold, +3 Stationary/Crawl Boost
 *    under 5 mph capped at Level 8, unconditional Police K-Band Safeguard at 24.125 & 24.150 GHz,
 *    and never suppresses Ka/Laser/MRCD/POP).
 * 2) Automatic speed-based Uniden R8 sensitivity mode switching preserving the hysteresis deadband
 *    between City Mode Max Speed (default 40 mph) and Highway Mode Min Speed (default 55 mph),
 *    so speeds in the interim zone retain whichever mode was previously active without flapping.
 */
class BsmFilterAndModeController {

    private data class KHitTracker(
        val key: String,
        val startLat: Double,
        val startLng: Double,
        var lastLat: Double,
        var lastLng: Double,
        var maxBars: Int,
        var minBars: Int,
        var samples: Int,
        val firstSeenMs: Long,
        var lastSeenMs: Long
    )

    private var activeKTracker: KHitTracker? = null
    private var lastSuppressedKey: String? = null
    private var lastSuppressedAtMs: Long = 0L
    private var bsmFilteredTotal: Int = 0
    private var lastBsmReasonText: String? = null

    private var currentMode: UnidenSensitivityMode = UnidenSensitivityMode.AUTO
    private var lastModeSwitchMs: Long = 0L

    val totalBsmFilteredCount: Int get() = bsmFilteredTotal
    val lastBsmReason: String? get() = lastBsmReasonText
    val activeSensitivityMode: UnidenSensitivityMode get() = currentMode
    val lastSwitchTimestampMs: Long get() = lastModeSwitchMs

    /**
     * Evaluates whether an incoming normalized [Bogey] should be suppressed as a K-band BSM or
     * detector-rejected junk (`isJunked == true`) false alert.
     */
    fun evaluateBsm(
        bogey: Bogey,
        location: Location?,
        speedMph: Double,
        settings: RadarHudSettings,
        sabreAlerts: List<RoadAlert>,
        nowMs: Long = System.currentTimeMillis()
    ): BsmEvaluation {
        return evaluateBsm(
            alert = bogey.toUnidenAlert(timestampMs = nowMs),
            location = location,
            speedMph = speedMph,
            settings = settings,
            sabreAlerts = sabreAlerts,
            nowMs = nowMs
        )
    }

    /**
     * Evaluates whether an incoming Uniden alert should be suppressed as a K-band BSM false alert.
     * Protected bands (Ka, Laser, MRCD, POP) and Police K-Band Safeguard frequencies
     * (24.125 GHz & 24.150 GHz ± 0.002 GHz / 24125 & 24150 ± 2 MHz) are NEVER suppressed.
     */
    fun evaluateBsm(
        alert: UnidenAlert,
        location: Location?,
        speedMph: Double,
        settings: RadarHudSettings,
        sabreAlerts: List<RoadAlert>,
        nowMs: Long = System.currentTimeMillis()
    ): BsmEvaluation {
        if (alert.isJunked) {
            val freqMhz = alert.frequencyMhz ?: Bogey.normalizeGhzToMhz(alert.frequencyGhz)
            val key = RadarSignalIntelligence.frequencyKeyMhz(alert.band, freqMhz)
            val reason = "Detector Junk/BSM Rejected (${alert.band.displayName})"
            recordFilteredHit(key = key, reason = reason, nowMs = nowMs)
            return BsmEvaluation(
                isLikelyBsm = true,
                shouldSuppressAudio = true,
                reason = reason
            )
        }
        if (!settings.bsmFilterEnabled) {
            return BsmEvaluation(isLikelyBsm = false, shouldSuppressAudio = false)
        }
        if (alert.band != RadarBand.K) {
            return BsmEvaluation(isLikelyBsm = false, shouldSuppressAudio = false)
        }
        // Known corroborated SABRE police/speed trap nearby -> preserve full threat alert
        if (hasNearbySabrePolice(location, sabreAlerts)) {
            return BsmEvaluation(isLikelyBsm = false, shouldSuppressAudio = false)
        }

        val freqMhz = alert.frequencyMhz ?: Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        val freq = alert.frequencyGhz ?: Bogey.mhzToGhz(freqMhz)

        // Police K-Band Safeguard: unconditionally bypass BSM suppression for 24.125 & 24.150 GHz
        if (isPoliceSafeguardedKFrequencyMhz(freqMhz) || isPoliceSafeguardedKFrequency(freq)) {
            return BsmEvaluation(
                isLikelyBsm = false,
                shouldSuppressAudio = false,
                isPoliceSafeguardBypass = true
            )
        }

        val effectiveThreshold = effectiveSuppressionThreshold(
            baseThreshold = settings.bsmSuppressionThreshold,
            speedMph = speedMph
        )
        val crawlBoostActive = isCrawlBoostActive(speedMph)

        if (freqMhz != null && freq != null) {
            if (freqMhz !in BSM_WINDOW_MIN_MHZ..BSM_WINDOW_MAX_MHZ && freq !in BSM_WINDOW_MIN_GHZ..BSM_WINDOW_MAX_GHZ) {
                return BsmEvaluation(
                    isLikelyBsm = false,
                    shouldSuppressAudio = false,
                    effectiveThreshold = effectiveThreshold
                )
            }

            val matchedManufacturer = matchingEnabledManufacturerMhz(freqMhz, settings.enabledBsmManufacturers)
                ?: matchingEnabledManufacturer(freq, settings.enabledBsmManufacturers)
            if (matchedManufacturer != null && alert.signalBars <= effectiveThreshold) {
                val key = RadarSignalIntelligence.frequencyKeyMhz(alert.band, freqMhz)
                val freqLabel = String.format(Locale.US, "%.3f", freq)
                val boostTag = if (crawlBoostActive) " +3 Crawl" else ""
                val reason = "BSM Filtered (${matchedManufacturer.displayName} $freqLabel GHz • Lvl ${alert.signalBars}/$effectiveThreshold$boostTag)"
                recordFilteredHit(key = key, reason = reason, nowMs = nowMs)
                return BsmEvaluation(
                    isLikelyBsm = true,
                    shouldSuppressAudio = true,
                    reason = reason,
                    matchedManufacturer = matchedManufacturer,
                    effectiveThreshold = effectiveThreshold
                )
            }

            return BsmEvaluation(
                isLikelyBsm = false,
                shouldSuppressAudio = false,
                matchedManufacturer = matchedManufacturer,
                effectiveThreshold = effectiveThreshold
            )
        }

        // Frequency-less K-band packet fallback: require at least one enabled manufacturer and
        // signal bars within active threshold plus multi-sample co-movement/side persistence.
        if (settings.enabledBsmManufacturers.isEmpty() || alert.signalBars > effectiveThreshold) {
            return BsmEvaluation(
                isLikelyBsm = false,
                shouldSuppressAudio = false,
                effectiveThreshold = effectiveThreshold
            )
        }

        val key = RadarSignalIntelligence.frequencyKey(alert.band, null)
        val lat = location?.latitude
        val lng = location?.longitude

        val existing = activeKTracker
        if (existing == null || existing.key != key || (nowMs - existing.lastSeenMs) > 6_000L) {
            activeKTracker = if (lat != null && lng != null) {
                KHitTracker(
                    key = key,
                    startLat = lat,
                    startLng = lng,
                    lastLat = lat,
                    lastLng = lng,
                    maxBars = alert.signalBars,
                    minBars = alert.signalBars,
                    samples = 1,
                    firstSeenMs = nowMs,
                    lastSeenMs = nowMs
                )
            } else {
                null
            }
            return BsmEvaluation(
                isLikelyBsm = false,
                shouldSuppressAudio = false,
                effectiveThreshold = effectiveThreshold
            )
        }

        existing.lastSeenMs = nowMs
        existing.samples++
        existing.maxBars = maxOf(existing.maxBars, alert.signalBars)
        existing.minBars = minOf(existing.minBars, alert.signalBars)

        val travelMeters = if (lat != null && lng != null) {
            existing.lastLat = lat
            existing.lastLng = lng
            AheadFilter.haversineMeters(
                LatLngPoint(existing.startLat, existing.startLng),
                LatLngPoint(lat, lng)
            )
        } else {
            0.0
        }

        val barSpread = existing.maxBars - existing.minBars
        val movingFollowBsm = speedMph >= 15.0 &&
            travelMeters >= 250.0 &&
            existing.maxBars <= effectiveThreshold &&
            barSpread <= 2 &&
            alert.direction != RadarDirection.UNKNOWN

        val weakBriefSideBsm = speedMph >= 25.0 &&
            existing.samples >= 3 &&
            existing.maxBars <= effectiveThreshold &&
            alert.direction == RadarDirection.SIDE &&
            (nowMs - existing.firstSeenMs) >= 3_500L

        if (movingFollowBsm || weakBriefSideBsm) {
            val reason = "BSM Filtered (K-Band • Lvl ${alert.signalBars}/$effectiveThreshold)"
            if (lastBsmReasonText != reason || existing.samples % 5 == 0) {
                bsmFilteredTotal++
            }
            lastBsmReasonText = reason
            return BsmEvaluation(
                isLikelyBsm = true,
                shouldSuppressAudio = true,
                reason = reason,
                effectiveThreshold = effectiveThreshold
            )
        }

        return BsmEvaluation(
            isLikelyBsm = false,
            shouldSuppressAudio = false,
            effectiveThreshold = effectiveThreshold
        )
    }

    private fun recordFilteredHit(key: String, reason: String, nowMs: Long) {
        val isNewEncounter = lastSuppressedKey != key || (nowMs - lastSuppressedAtMs) > 6_000L
        if (isNewEncounter) {
            bsmFilteredTotal++
        }
        lastSuppressedKey = key
        lastSuppressedAtMs = nowMs
        lastBsmReasonText = reason
    }

    /**
     * Evaluates speed-based Uniden R8 sensitivity mode switching with a clean deadband hysteresis
     * between [RadarHudSettings.cityMaxMph] (default 40 mph) and [RadarHudSettings.highwayMinMph]
     * (default 55 mph):
     * - speed <= cityMaxMph  -> CITY
     * - speed >= highwayMinMph -> HIGHWAY
     * - cityMaxMph < speed < highwayMinMph (41–54 mph) -> retain previously active mode
     */
    fun evaluateAutoModeSwitch(
        speedMph: Double,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis(),
        driverMode: DriverMode = RadarAppState.driverMode.value
    ): UnidenSensitivityMode? {
        if (!settings.autoR8ModeEnabled) return null
        if (lastModeSwitchMs > 0L && (nowMs - lastModeSwitchMs) < MODE_SWITCH_COOLDOWN_MS) {
            return null
        }

        val cityMax = DriverModeSilo.effectiveCityMaxMph(driverMode, settings).toDouble()
        val highwayMin = DriverModeSilo.effectiveHighwayMinMph(driverMode, settings).toDouble()

        val target = when {
            speedMph <= cityMax -> UnidenSensitivityMode.CITY
            speedMph >= highwayMin -> UnidenSensitivityMode.HIGHWAY
            else -> currentMode // Hysteresis interim zone: hold previous mode
        }

        if (target != currentMode) {
            currentMode = target
            lastModeSwitchMs = nowMs
            return target
        }
        return null
    }

    /**
     * Switches Uniden R8 sensitivity mode using location-based road environment
     * (Highway -> HIGHWAY mode, City -> CITY mode) with dwell cooldown protection.
     */
    fun evaluateLocationAwareModeSwitch(
        environmentMode: DrivingEnvironmentMode,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis(),
        speedMph: Double? = null,
        driverMode: DriverMode = RadarAppState.driverMode.value
    ): UnidenSensitivityMode? {
        if (!settings.autoR8ModeEnabled) return null
        if (lastModeSwitchMs > 0L && (nowMs - lastModeSwitchMs) < MODE_SWITCH_COOLDOWN_MS) {
            return null
        }
        val cityMax = DriverModeSilo.effectiveCityMaxMph(driverMode, settings).toDouble()
        val highwayMin = DriverModeSilo.effectiveHighwayMinMph(driverMode, settings).toDouble()
        val target = when {
            speedMph != null && speedMph.isFinite() && speedMph <= cityMax ->
                UnidenSensitivityMode.CITY
            speedMph != null && speedMph.isFinite() && speedMph >= highwayMin ->
                UnidenSensitivityMode.HIGHWAY
            environmentMode == DrivingEnvironmentMode.HIGHWAY ->
                UnidenSensitivityMode.HIGHWAY
            else ->
                UnidenSensitivityMode.CITY
        }
        if (target != currentMode) {
            currentMode = target
            lastModeSwitchMs = nowMs
            return target
        }
        return null
    }

    fun forceSetMode(mode: UnidenSensitivityMode, nowMs: Long = System.currentTimeMillis()) {
        currentMode = mode
        lastModeSwitchMs = nowMs
    }

    fun reset() {
        activeKTracker = null
        lastSuppressedKey = null
        lastSuppressedAtMs = 0L
        bsmFilteredTotal = 0
        lastBsmReasonText = null
        currentMode = UnidenSensitivityMode.AUTO
        lastModeSwitchMs = 0L
    }

    private fun hasNearbySabrePolice(location: Location?, alerts: List<RoadAlert>): Boolean {
        if (location == null || alerts.isEmpty()) return false
        val car = LatLngPoint(location.latitude, location.longitude)
        return alerts.any { a ->
            (a.type == SabreAlertType.POLICE || a.type == SabreAlertType.SPEED_TRAP || a.type == SabreAlertType.CAMERA) &&
                AheadFilter.haversineMeters(car, LatLngPoint(a.lat, a.lng)) <= 850.0
        }
    }

    companion object {
        const val MIN_BSM_THRESHOLD: Int = 1
        const val MAX_BSM_THRESHOLD: Int = 8
        const val DEFAULT_BSM_THRESHOLD: Int = 3
        const val CRAWL_BOOST_SPEED_MPH: Double = 5.0
        const val CRAWL_BOOST_BARS: Int = 3
        const val BSM_WINDOW_MIN_GHZ: Double = 24.050
        const val BSM_WINDOW_MAX_GHZ: Double = 24.250
        const val BSM_WINDOW_MIN_MHZ: Int = 24_050
        const val BSM_WINDOW_MAX_MHZ: Int = 24_250
        const val POLICE_K_SAFEGUARD_TOLERANCE_GHZ: Double = 0.002
        const val POLICE_K_SAFEGUARD_TOLERANCE_MHZ: Int = 2
        val POLICE_K_SAFEGUARD_FREQS_GHZ: DoubleArray = doubleArrayOf(24.125, 24.150)
        val POLICE_K_SAFEGUARD_FREQS_MHZ: IntArray = intArrayOf(24_125, 24_150)

        internal const val SPEED_HYSTERESIS_MPH = 4.0
        internal const val MODE_SWITCH_COOLDOWN_MS = 15_000L

        fun isCrawlBoostActive(speedMph: Double): Boolean =
            speedMph.isFinite() && speedMph < CRAWL_BOOST_SPEED_MPH

        fun effectiveSuppressionThreshold(baseThreshold: Int, speedMph: Double): Int {
            val clampedBase = baseThreshold.coerceIn(MIN_BSM_THRESHOLD, MAX_BSM_THRESHOLD)
            return if (isCrawlBoostActive(speedMph)) {
                (clampedBase + CRAWL_BOOST_BARS).coerceAtMost(MAX_BSM_THRESHOLD)
            } else {
                clampedBase
            }
        }

        fun isPoliceSafeguardedKFrequencyMhz(frequencyMhz: Int?): Boolean {
            val freqMhz = frequencyMhz ?: return false
            return POLICE_K_SAFEGUARD_FREQS_MHZ.any { targetMhz ->
                abs(freqMhz - targetMhz) <= POLICE_K_SAFEGUARD_TOLERANCE_MHZ
            }
        }

        fun isPoliceSafeguardedKFrequency(frequencyGhz: Double?): Boolean {
            val freq = frequencyGhz ?: return false
            if (!freq.isFinite()) return false
            return POLICE_K_SAFEGUARD_FREQS_GHZ.any { target ->
                abs(freq - target) <= POLICE_K_SAFEGUARD_TOLERANCE_GHZ + 1e-9
            }
        }

        fun matchingEnabledManufacturerMhz(
            frequencyMhz: Int?,
            enabledManufacturers: Set<BsmManufacturer>
        ): BsmManufacturer? {
            val freqMhz = frequencyMhz ?: return null
            if (enabledManufacturers.isEmpty()) return null
            return BsmManufacturer.entries.firstOrNull { mfr ->
                mfr in enabledManufacturers && mfr.containsFrequency(freqMhz / 1_000.0)
            }
        }

        fun matchingEnabledManufacturer(
            frequencyGhz: Double?,
            enabledManufacturers: Set<BsmManufacturer>
        ): BsmManufacturer? {
            val freq = frequencyGhz ?: return null
            if (!freq.isFinite() || enabledManufacturers.isEmpty()) return null
            return BsmManufacturer.entries.firstOrNull { mfr ->
                mfr in enabledManufacturers && mfr.containsFrequency(freq)
            }
        }
    }
}
