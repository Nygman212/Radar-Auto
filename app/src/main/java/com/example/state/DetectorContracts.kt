package com.example.state

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

const val X_BAND_MIN_MHZ: Int = 10_450
const val X_BAND_MAX_MHZ: Int = 10_600
const val K_BAND_MIN_MHZ: Int = 23_800
const val K_BAND_MAX_MHZ: Int = 24_350
const val KA_BAND_MIN_MHZ: Int = 33_350
const val KA_BAND_MAX_MHZ: Int = 36_100

/**
 * Validates whether an integer RF frequency in MHz falls inside the real police radar window
 * for [band]:
 * - X: 10,450..10,600 MHz
 * - K / MRCD / Gatso: 23,800..24,350 MHz (supports valid sub-24 GHz K-band such as 23.936 GHz)
 * - Ka: 33,350..36,100 MHz
 * - POP: K or Ka police radar windows
 * - Laser / UNKNOWN: no valid numeric RF frequency
 */
fun isValidFrequencyForBand(band: RadarBand, freqMhz: Int?): Boolean {
    if (freqMhz == null || freqMhz <= 0) return false
    return when (band) {
        RadarBand.X -> freqMhz in X_BAND_MIN_MHZ..X_BAND_MAX_MHZ
        RadarBand.K, RadarBand.MRCD, RadarBand.GATSO -> freqMhz in K_BAND_MIN_MHZ..K_BAND_MAX_MHZ
        RadarBand.KA -> freqMhz in KA_BAND_MIN_MHZ..KA_BAND_MAX_MHZ
        RadarBand.POP -> (freqMhz in K_BAND_MIN_MHZ..K_BAND_MAX_MHZ) ||
            (freqMhz in KA_BAND_MIN_MHZ..KA_BAND_MAX_MHZ)
        RadarBand.LASER, RadarBand.UNKNOWN -> false
    }
}

fun isValidFrequencyGhzForBand(band: RadarBand, freqGhz: Double?): Boolean {
    if (freqGhz == null || !freqGhz.isFinite() || freqGhz <= 0.0) return false
    val mhz = (freqGhz * 1_000.0).roundToInt()
    return isValidFrequencyForBand(band, mhz)
}

fun sanitizeFrequencyMhzForBand(band: RadarBand, freqMhz: Int?): Int? {
    return freqMhz?.takeIf { isValidFrequencyForBand(band, it) }
}

fun sanitizeFrequencyGhzForBand(band: RadarBand, freqGhz: Double?): Double? {
    return freqGhz?.takeIf { isValidFrequencyGhzForBand(band, it) }
}

/**
 * Reconciles a bogey's reported [RadarBand] against its non-overlapping physical RF frequency
 * window (`X: 10.45-10.60 GHz`, `K: 23.80-24.35 GHz`, `Ka: 33.35-36.10 GHz`) so a K-band signal
 * such as `24.151` / `24.153 GHz` can never inherit `Ka` from a priority alert or stale state.
 * Preserves `LASER`, `MRCD`, `GATSO`, and `POP` classifications as-is.
 */
fun resolveBandForFrequencyMhz(reportedBand: RadarBand, freqMhz: Int?): RadarBand {
    if (reportedBand == RadarBand.LASER ||
        reportedBand == RadarBand.MRCD ||
        reportedBand == RadarBand.GATSO ||
        reportedBand == RadarBand.POP
    ) {
        return reportedBand
    }
    if (freqMhz == null || freqMhz <= 0) return reportedBand
    return when (freqMhz) {
        in K_BAND_MIN_MHZ..K_BAND_MAX_MHZ -> RadarBand.K
        in KA_BAND_MIN_MHZ..KA_BAND_MAX_MHZ -> RadarBand.KA
        in X_BAND_MIN_MHZ..X_BAND_MAX_MHZ -> RadarBand.X
        else -> reportedBand
    }
}

fun resolveBandForFrequencyGhz(reportedBand: RadarBand, freqGhz: Double?): RadarBand {
    if (freqGhz == null || !freqGhz.isFinite() || freqGhz <= 0.0) return reportedBand
    return resolveBandForFrequencyMhz(reportedBand, (freqGhz * 1_000.0).roundToInt())
}

/**
 * Hardware-agnostic normalized radar bogey emitted at the [com.example.uniden.RadarDetectorAdapter]
 * boundary.
 *
 * - [frequencyMhz] is strictly normalized to integer MHz (e.g., `34712` for `34.712 GHz`) so
 *   downstream UI formats uniformly to `34.712 GHz` and `LockoutEngine` matches `±5 MHz` windows
 *   without floating-point drift across Uniden (R4/R8/R9) and Valentine One Gen2 ESP adapters.
 * - [signalStrength] is normalized to `1..8`.
 * - [direction] is normalized to [RadarDirection.UNKNOWN] whenever the active detector's
 *   [DetectorCapabilities.supportsArrows] is `false` (such as Uniden R4 / R4w).
 */
/**
 * Native laser jammer operational state reported by Uniden R9W BLE alert slots (`field[1]`)
 * and `5987B4EF` command confirmations (`4=1` Receive-Only).
 */
enum class LaserJammerState {
    NONE,
    JAMMING,
    DISARMED,
    RECEIVE_ONLY
}

data class Bogey(
    val id: String,
    val band: RadarBand,
    val frequencyMhz: Int?,
    val signalStrength: Int,
    val direction: RadarDirection,
    val isPriority: Boolean = false,
    val isMuted: Boolean = false,
    val isJunked: Boolean = false,
    val hardwareMuteCode: Int? = null,
    val laserJammerConnected: Boolean = false,
    val laserJammerState: LaserJammerState = LaserJammerState.NONE,
    val laserGunIdCode: Int? = null,
    val laserGunName: String? = null
) {
    init {
        require(signalStrength in 1..8) {
            "Bogey.signalStrength must be normalized to 1..8 (was $signalStrength)"
        }
    }

    /** Convenience GHz projection derived directly from [frequencyMhz] (`34712 -> 34.712`). */
    val frequencyGhz: Double?
        get() = frequencyMhz?.takeIf { it > 0 }?.let { it / 1_000.0 }

    /**
     * Formats [frequencyMhz] as a 3-decimal GHz string (e.g., `"34.712 GHz"`), `"LASER"` for
     * Laser alerts, or falls back to the band's display name when frequency is absent.
     */
    fun formattedFrequency(): String {
        return when {
            band == RadarBand.LASER -> "LASER"
            frequencyMhz != null && isValidFrequencyForBand(band, frequencyMhz) ->
                String.format(Locale.US, "%.3f GHz", frequencyMhz / 1_000.0)
            else -> band.displayName
        }
    }

    /**
     * Integer MHz proximity check (default `±5 MHz`) for hardware-agnostic lockout matching.
     */
    fun matchesFrequencyMhz(
        targetFrequencyMhz: Int?,
        toleranceMhz: Int = DEFAULT_LOCKOUT_TOLERANCE_MHZ
    ): Boolean {
        val own = frequencyMhz ?: return targetFrequencyMhz == null
        val other = targetFrequencyMhz ?: return false
        return abs(own - other) <= toleranceMhz.coerceAtLeast(0)
    }

    /**
     * Bridges a normalized [Bogey] to a legacy [UnidenAlert] for existing telemetry consumers.
     */
    fun toUnidenAlert(
        timestampMs: Long = System.currentTimeMillis(),
        isCorrelatedThreat: Boolean = false
    ): UnidenAlert {
        return UnidenAlert(
            id = id,
            band = band,
            frequencyGhz = frequencyGhz,
            signalBars = signalStrength.coerceIn(1, 8),
            maxBars = 8,
            direction = direction,
            isMuted = isMuted,
            timestampMs = timestampMs,
            isCorrelatedThreat = isCorrelatedThreat,
            frequencyMhz = frequencyMhz,
            isJunked = isJunked
        )
    }

    companion object {
        const val DEFAULT_LOCKOUT_TOLERANCE_MHZ: Int = 5
        const val MIN_VALID_RADAR_FREQ_MHZ: Int = 9_000
        const val MAX_VALID_RADAR_FREQ_MHZ: Int = 40_000

        /**
         * Normalizes a floating-point GHz frequency (e.g., `34.712`) to integer MHz (`34712`).
         */
        fun normalizeGhzToMhz(frequencyGhz: Double?): Int? {
            if (frequencyGhz == null || !frequencyGhz.isFinite() || frequencyGhz <= 0.0) return null
            val mhz = (frequencyGhz * 1_000.0).roundToInt()
            return mhz.takeIf { it in MIN_VALID_RADAR_FREQ_MHZ..MAX_VALID_RADAR_FREQ_MHZ }
        }

        fun isValidFrequencyForBand(band: RadarBand, freqMhz: Int?): Boolean =
            com.example.state.isValidFrequencyForBand(band, freqMhz)

        /**
         * Converts an integer MHz frequency (e.g., `34712`) to floating-point GHz (`34.712`).
         */
        fun mhzToGhz(frequencyMhz: Int?): Double? =
            frequencyMhz?.takeIf { it > 0 }?.let { it / 1_000.0 }

        /**
         * Normalizes a raw signal strength reading into the canonical `1..8` scale.
         */
        fun normalizeSignalStrength(rawBars: Int, maxBars: Int = 8): Int {
            if (maxBars <= 0 || maxBars == 8) return rawBars.coerceIn(1, 8)
            return ((rawBars.coerceIn(1, maxBars) * 8.0) / maxBars.toDouble())
                .roundToInt()
                .coerceIn(1, 8)
        }

        /**
         * Converts a [UnidenAlert] into a capability-normalized [Bogey].
         * When [capabilities.supportsArrows] is `false`, [Bogey.direction] is forced to
         * [RadarDirection.UNKNOWN].
         */
        fun fromUnidenAlert(
            alert: UnidenAlert,
            capabilities: DetectorCapabilities = DetectorCapabilities.UNIDEN_R8,
            isPriority: Boolean = true,
            isJunked: Boolean = alert.isJunked
        ): Bogey {
            val normalizedDirection = if (capabilities.supportsArrows) {
                alert.direction
            } else {
                RadarDirection.UNKNOWN
            }
            val normalizedFreqMhz = if (capabilities.supportsFrequency && alert.band != RadarBand.LASER) {
                sanitizeFrequencyMhzForBand(
                    alert.band,
                    alert.frequencyMhz ?: normalizeGhzToMhz(alert.frequencyGhz)
                )
            } else {
                null
            }
            val normalizedStrength = if (alert.band == RadarBand.LASER) {
                8
            } else {
                normalizeSignalStrength(alert.signalBars, alert.maxBars)
            }
            return Bogey(
                id = alert.id,
                band = alert.band,
                frequencyMhz = normalizedFreqMhz,
                signalStrength = normalizedStrength,
                direction = normalizedDirection,
                isPriority = isPriority,
                isMuted = alert.isMuted,
                isJunked = isJunked
            )
        }
    }
}

/**
 * Describes the hardware capabilities of the connected radar detector so the pipeline and HUD
 * adapt automatically without hardcoded model checks.
 */
data class DetectorCapabilities(
    val modelName: String,
    val shortName: String,
    val supportsFrequency: Boolean,
    val supportsArrows: Boolean,
    val supportsRemoteMute: Boolean,
    val supportsDetectorGps: Boolean,
    val supportsUserMark: Boolean,
    val adapterType: AdapterType = AdapterType.UNIDEN
) {
    companion object {
        val UNIDEN_R4 = DetectorCapabilities(
            modelName = "Uniden R4",
            shortName = "R4",
            supportsFrequency = true,
            supportsArrows = false,
            supportsRemoteMute = true,
            supportsDetectorGps = true,
            supportsUserMark = true,
            adapterType = AdapterType.UNIDEN
        )

        val UNIDEN_R8 = DetectorCapabilities(
            modelName = "Uniden R8",
            shortName = "R8",
            supportsFrequency = true,
            supportsArrows = true,
            supportsRemoteMute = true,
            supportsDetectorGps = true,
            supportsUserMark = true,
            adapterType = AdapterType.UNIDEN
        )

        val UNIDEN_R9 = DetectorCapabilities(
            modelName = "Uniden R9",
            shortName = "R9",
            supportsFrequency = true,
            supportsArrows = true,
            supportsRemoteMute = true,
            supportsDetectorGps = true,
            supportsUserMark = true,
            adapterType = AdapterType.UNIDEN
        )

        val VALENTINE_V1_GEN2 = DetectorCapabilities(
            modelName = "Valentine One V1 Gen2",
            shortName = "V1",
            supportsFrequency = true,
            supportsArrows = true,
            supportsRemoteMute = true,
            supportsDetectorGps = false,
            supportsUserMark = false,
            adapterType = AdapterType.V1_GEN2
        )

        val GENERIC_DETECTOR = DetectorCapabilities(
            modelName = "Radar Detector",
            shortName = "DET",
            supportsFrequency = true,
            supportsArrows = false,
            supportsRemoteMute = false,
            supportsDetectorGps = false,
            supportsUserMark = false,
            adapterType = AdapterType.AUTO
        )
    }
}

enum class V1AnalyzerModeOption(val label: String) {
    ALL_BOGEYS("All Bogeys"),
    LOGIC("Logic"),
    ADVANCED_LOGIC("Advanced Logic")
}

/**
 * Typed hardware command dispatched to a [com.example.uniden.RadarDetectorAdapter].
 * Adapters execute supported commands and cleanly no-op unsupported ones.
 */
sealed interface DetectorCommand {
    data object Mute : DetectorCommand
    data object Unmute : DetectorCommand
    data class AddMuteMemory(
        val frequencyGhz: Double,
        val band: RadarBand = RadarBand.K
    ) : DetectorCommand
    data class RemoveMuteMemory(
        val frequencyGhz: Double,
        val band: RadarBand = RadarBand.K
    ) : DetectorCommand
    data object DisarmLaserJammer : DetectorCommand
    data object UserMark : DetectorCommand
    data class SetSensitivityMode(val mode: UnidenSensitivityMode) : DetectorCommand
    data class V1AnalyzerMode(val mode: V1AnalyzerModeOption) : DetectorCommand

    companion object {
        /**
         * Canonical factory alias for dispatching V1 Analyzer Mode changes without adding
         * a duplicate sealed subtype across exhaustive adapter `when` blocks.
         */
        @Suppress("FunctionName")
        fun SetV1AnalyzerMode(mode: V1AnalyzerModeOption): DetectorCommand = V1AnalyzerMode(mode)
    }
}

/**
 * Persisted detector adapter family selection (extensible for Phase 9 Valentine One Gen2 ESP).
 */
enum class AdapterType(val storageKey: String, val displayName: String) {
    AUTO("AUTO", "Auto-Detect"),
    UNIDEN("UNIDEN", "Uniden (R4 / R8 / R9)"),
    V1_GEN2("V1_GEN2", "Valentine One Gen2");

    companion object {
        fun fromStorageName(raw: String?): AdapterType {
            if (raw.isNullOrBlank()) return AUTO
            return entries.firstOrNull {
                it.name.equals(raw.trim(), ignoreCase = true) ||
                    it.storageKey.equals(raw.trim(), ignoreCase = true)
            } ?: AUTO
        }
    }
}

/**
 * Deterministic connection & watchdog lifecycle states for [com.example.uniden.RadarDetectorAdapter].
 */
enum class DetectorAdapterState {
    DISCONNECTED,
    STALE,
    RECONNECTING,
    CONNECTED
}

/**
 * Supported Uniden BLE detector models and their automatic capability profiles.
 */
enum class UnidenDetectorModel(
    val displayName: String,
    val shortCode: String,
    val capabilities: DetectorCapabilities
) {
    R4("Uniden R4", "R4", DetectorCapabilities.UNIDEN_R4),
    R8("Uniden R8", "R8", DetectorCapabilities.UNIDEN_R8),
    R9("Uniden R9", "R9", DetectorCapabilities.UNIDEN_R9);

    companion object {
        fun fromStorageName(raw: String?): UnidenDetectorModel {
            if (raw.isNullOrBlank()) return R8
            val normalized = raw.trim().uppercase(Locale.US)
            return when {
                normalized.contains("R4") -> R4
                normalized.contains("R9") -> R9
                normalized.contains("R8") -> R8
                else -> entries.firstOrNull { it.name.equals(normalized, ignoreCase = true) } ?: R8
            }
        }

        private val WIRELESS_MODEL_NAME_REGEX =
            Regex("""\bR[489]W\b|^R[489]W[@_\-\s]|UNIDEN[\s_\-]*R[489]W""")

        /**
         * Auto-detects the connected Uniden model from a BLE advertised peripheral name
         * (e.g. `R4@0123`, `Uniden R4w`, `R8@9A1F`, `R8w`, `R8W@71`, `R9@0042`, `R9w`), falling
         * back to [persistedModel] when the BLE name is blank or generic.
         */
        fun detectFromAdvertisedName(
            advertisedName: String?,
            persistedModel: UnidenDetectorModel = R8
        ): UnidenDetectorModel {
            val clean = advertisedName?.trim().orEmpty()
            if (clean.isEmpty()) return persistedModel
            val upper = clean.uppercase(Locale.US)
            return when {
                Regex("""\bR4W?\b|^R4W?[@_\-\s]|UNIDEN\s*R4W?""").containsMatchIn(upper) -> R4
                Regex("""\bR9W?\b|^R9W?[@_\-\s]|UNIDEN\s*R9W?""").containsMatchIn(upper) -> R9
                Regex("""\bR8W?\b|^R8W?[@_\-\s]|UNIDEN\s*R8W?""").containsMatchIn(upper) -> R8
                else -> persistedModel
            }
        }

        /**
         * Returns true when an advertised or connected Uniden name carries the wireless `W` model
         * designation (`R4W`, `R8W`, `R9W`). Strictly visual-only: does not change persisted
         * preference/IPC keys or hardware capabilities.
         */
        fun hasWirelessSuffix(advertisedName: String?): Boolean {
            val clean = advertisedName?.trim().orEmpty()
            if (clean.isEmpty()) return false
            return WIRELESS_MODEL_NAME_REGEX.containsMatchIn(clean.uppercase(Locale.US))
        }

        /**
         * Preserves the visual-only `W` suffix (`Uniden R4W`, `Uniden R8W`, `Uniden R9W`) on a
         * base model name when [advertisedName] identifies a `W` model.
         */
        fun displayModelName(baseModelName: String, advertisedName: String?): String {
            val trimmed = baseModelName.trim()
            if (trimmed.isEmpty() || !hasWirelessSuffix(advertisedName)) return trimmed
            return if (Regex("""R[489]$""", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) {
                "${trimmed}W"
            } else {
                trimmed
            }
        }

        /**
         * Preserves the visual-only `W` suffix (`R4W`, `R8W`, `R9W`) on short badges and mute
         * button labels when [advertisedName] identifies a `W` model.
         */
        fun displayShortCode(baseShortCode: String, advertisedName: String?): String {
            val trimmed = baseShortCode.trim()
            if (trimmed.isEmpty() || !hasWirelessSuffix(advertisedName)) return trimmed
            return if (Regex("""^R[489]$""", RegexOption.IGNORE_CASE).matches(trimmed)) {
                "${trimmed.uppercase(Locale.US)}W"
            } else {
                trimmed
            }
        }
    }
}

typealias RadarDetectorAdapter = com.example.uniden.RadarDetectorAdapter
typealias UnidenAdapter = com.example.uniden.UnidenAdapter
typealias DetectorAdapterPrefs = com.example.uniden.DetectorAdapterPrefs
