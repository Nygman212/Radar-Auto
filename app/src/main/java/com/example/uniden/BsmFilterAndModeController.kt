package com.example.uniden

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.service.DrivingEnvironmentMode
import com.example.state.LatLngPoint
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
    val reason: String? = null
)

/**
 * Provides two R8 intelligence capabilities:
 * 1) Moving K-band Blind Spot Monitor (BSM) false-alert classifier (frequency 24.05-24.25 GHz,
 *    persistent co-movement > 250 m without pass-by peak, never suppresses Ka/Laser/MRCD/POP).
 * 2) Automatic speed-based Uniden R8 sensitivity mode switching (City / Auto / Highway) with
 *    +/-4 mph hysteresis and 15-second dwell cooldown.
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
    private var bsmFilteredTotal: Int = 0
    private var lastBsmReasonText: String? = null

    private var currentMode: UnidenSensitivityMode = UnidenSensitivityMode.AUTO
    private var lastModeSwitchMs: Long = 0L

    val totalBsmFilteredCount: Int get() = bsmFilteredTotal
    val lastBsmReason: String? get() = lastBsmReasonText
    val activeSensitivityMode: UnidenSensitivityMode get() = currentMode
    val lastSwitchTimestampMs: Long get() = lastModeSwitchMs

    /**
     * Evaluates whether an incoming Uniden alert is likely a moving-vehicle K-band BSM false positive.
     * Protected bands (Ka, Laser, MRCD, POP) are NEVER filtered.
     */
    fun evaluateBsm(
        alert: UnidenAlert,
        location: Location?,
        speedMph: Double,
        settings: RadarHudSettings,
        sabreAlerts: List<RoadAlert>,
        nowMs: Long = System.currentTimeMillis()
    ): BsmEvaluation {
        if (!settings.bsmFilterEnabled) {
            return BsmEvaluation(isLikelyBsm = false, shouldSuppressAudio = false)
        }
        if (alert.band != RadarBand.K) {
            return BsmEvaluation(isLikelyBsm = false, shouldSuppressAudio = false)
        }
        // High bars >= 6 or known corroborated SABRE police/speed trap nearby -> preserve full threat alert
        if (alert.signalBars >= 6 || hasNearbySabrePolice(location, sabreAlerts)) {
            return BsmEvaluation(isLikelyBsm = false, shouldSuppressAudio = false)
        }

        val freqInBsmWindow = alert.frequencyGhz == null || alert.frequencyGhz in 24.050..24.250
        if (!freqInBsmWindow) {
            return BsmEvaluation(isLikelyBsm = false, shouldSuppressAudio = false)
        }

        val key = RadarSignalIntelligence.frequencyKey(alert.band, alert.frequencyGhz)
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
            return BsmEvaluation(isLikelyBsm = false, shouldSuppressAudio = false)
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
            existing.maxBars <= 5 &&
            barSpread <= 2 &&
            alert.direction != RadarDirection.UNKNOWN

        val weakBriefSideBsm = speedMph >= 25.0 &&
            existing.samples >= 3 &&
            existing.maxBars <= 3 &&
            alert.direction == RadarDirection.SIDE &&
            (nowMs - existing.firstSeenMs) >= 3_500L

        if (movingFollowBsm || weakBriefSideBsm) {
            val freqLabel = alert.frequencyGhz?.let { String.format(Locale.US, "%.2f", it) } ?: "K"
            val reason = "BSM Filtered ($freqLabel)"
            if (lastBsmReasonText != reason || existing.samples % 5 == 0) {
                bsmFilteredTotal++
            }
            lastBsmReasonText = reason
            return BsmEvaluation(
                isLikelyBsm = true,
                shouldSuppressAudio = true,
                reason = reason
            )
        }

        return BsmEvaluation(isLikelyBsm = false, shouldSuppressAudio = false)
    }

    /**
     * Computes whether speed + hysteresis + debounce justify switching Uniden R8 sensitivity mode.
     * Returns the new [UnidenSensitivityMode] if a switch should happen now, else null.
     */
    fun evaluateAutoModeSwitch(
        speedMph: Double,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis()
    ): UnidenSensitivityMode? {
        if (!settings.autoR8ModeEnabled) return null
        if (lastModeSwitchMs > 0L && (nowMs - lastModeSwitchMs) < MODE_SWITCH_COOLDOWN_MS) {
            return null
        }

        val cityMax = settings.cityMaxMph.coerceIn(15, 50).toDouble()
        val highwayMin = settings.highwayMinMph.coerceIn(cityMax.toInt() + 10, 80).toDouble()
        val hys = SPEED_HYSTERESIS_MPH

        val target = when (currentMode) {
            UnidenSensitivityMode.CITY -> when {
                speedMph >= highwayMin + hys -> UnidenSensitivityMode.HIGHWAY
                speedMph >= cityMax + hys -> UnidenSensitivityMode.AUTO
                else -> UnidenSensitivityMode.CITY
            }
            UnidenSensitivityMode.AUTO -> when {
                speedMph < cityMax - hys -> UnidenSensitivityMode.CITY
                speedMph >= highwayMin + hys -> UnidenSensitivityMode.HIGHWAY
                else -> UnidenSensitivityMode.AUTO
            }
            UnidenSensitivityMode.HIGHWAY -> when {
                speedMph < cityMax - hys -> UnidenSensitivityMode.CITY
                speedMph < highwayMin - hys -> UnidenSensitivityMode.AUTO
                else -> UnidenSensitivityMode.HIGHWAY
            }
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
        nowMs: Long = System.currentTimeMillis()
    ): UnidenSensitivityMode? {
        if (!settings.autoR8ModeEnabled) return null
        if (lastModeSwitchMs > 0L && (nowMs - lastModeSwitchMs) < MODE_SWITCH_COOLDOWN_MS) {
            return null
        }
        val target = when (environmentMode) {
            DrivingEnvironmentMode.HIGHWAY -> UnidenSensitivityMode.HIGHWAY
            DrivingEnvironmentMode.CITY -> UnidenSensitivityMode.CITY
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
        internal const val SPEED_HYSTERESIS_MPH = 4.0
        internal const val MODE_SWITCH_COOLDOWN_MS = 15_000L
    }
}
