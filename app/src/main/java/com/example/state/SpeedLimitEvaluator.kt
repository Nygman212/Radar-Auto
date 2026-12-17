package com.example.state

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

enum class SpeedZone {
    NORMAL,
    WARNING_ORANGE,
    DANGER_RED
}

data class HudGaugeSnapshot(
    val actualSpeedMph: Int,
    val speedLimitMph: Int?,
    val speedZone: SpeedZone,
    val orangeMinMph: Int?,
    val orangeMaxMph: Int?,
    val maxGaugeSpeedMph: Int,
    val speedGaugeProgress: Float,
    val speedLimitGaugeProgress: Float?,
    val radarIntensity: Float,
    val radarBars: Int,
    val radarMaxBars: Int,
    val radarTitle: String,
    val radarSubtitle: String,
    val isRadarAlertActive: Boolean,
    val isLaserAlert: Boolean,
    val isR8Connected: Boolean,
    val isR8Muted: Boolean
)

/**
 * Pure threshold, gauge-normalization, and OSM speed-limit parsing logic
 * shared by Phone Compose HUD overlays, Android Auto HUD overlays, and tests.
 *
 * Color-coding rule:
 * - Normal: speedLimitMph unavailable OR actualSpeed <= speedLimitMph
 * - Orange: actualSpeed in (speedLimitMph + 1)..ceil(speedLimitMph * 1.08)
 * - Red: actualSpeed > ceil(speedLimitMph * 1.08)
 */
object SpeedLimitEvaluator {

    private const val OVER_LIMIT_PERCENT = 1.08

    fun orangeMinMph(speedLimitMph: Int): Int = speedLimitMph + 1

    fun orangeMaxMph(speedLimitMph: Int): Int = ceil(speedLimitMph * OVER_LIMIT_PERCENT).toInt()

    fun evaluateSpeedZone(speedMph: Double, speedLimitMph: Int?): SpeedZone {
        val actualMph = speedMph.roundToInt().coerceAtLeast(0)
        if (speedLimitMph == null || speedLimitMph <= 0) {
            return SpeedZone.NORMAL
        }
        val minOrange = orangeMinMph(speedLimitMph)
        val maxOrange = orangeMaxMph(speedLimitMph)
        return when {
            actualMph < minOrange -> SpeedZone.NORMAL
            actualMph <= maxOrange -> SpeedZone.WARNING_ORANGE
            else -> SpeedZone.DANGER_RED
        }
    }

    /**
     * Returns true when [speedMph] meets or exceeds the speedometer's over-limit threshold
     * (`speedLimitMph + 1`, matching [SpeedZone.WARNING_ORANGE] / [SpeedZone.DANGER_RED]).
     */
    fun isOverPostedLimit(speedMph: Double, speedLimitMph: Int?): Boolean {
        if (!speedMph.isFinite()) return false
        return evaluateSpeedZone(speedMph = speedMph, speedLimitMph = speedLimitMph) != SpeedZone.NORMAL
    }

    /**
     * Single source of truth for disconnected detector status labels across the HUD gauge,
     * cockpit standalone banner, and Devices screen.
     */
    fun formatDisconnectedDetectorStatus(
        adapterType: AdapterType,
        capabilities: DetectorCapabilities,
        preferredAddress: String,
        selectedUnidenModel: UnidenDetectorModel
    ): String {
        return when (adapterType) {
            AdapterType.V1_GEN2 -> "NO V1"
            AdapterType.UNIDEN -> {
                val shortLabel = resolveUnidenShortLabel(
                    capabilities = capabilities,
                    selectedUnidenModel = selectedUnidenModel,
                    preferSelectedModel = true
                )
                "NO $shortLabel"
            }
            AdapterType.AUTO -> {
                val hasPreferredAddress = preferredAddress.isNotBlank()
                val capShort = capabilities.shortName.trim()
                val isV1Capabilities = capabilities.adapterType == AdapterType.V1_GEN2 ||
                    capShort.startsWith("V1", ignoreCase = true)
                when {
                    isV1Capabilities -> "NO V1"
                    hasPreferredAddress -> {
                        val shortLabel = resolveUnidenShortLabel(
                            capabilities = capabilities,
                            selectedUnidenModel = selectedUnidenModel,
                            preferSelectedModel = false
                        )
                        if (shortLabel.isNotBlank()) "NO $shortLabel" else "NO DETECTOR"
                    }
                    else -> "NO DETECTOR"
                }
            }
        }
    }

    /**
     * Single source of truth for connected detector live status labels (e.g., `"V1 LIVE"`,
     * `"R8W LIVE"`, `"R8 LIVE"`, `"R4W LIVE"`, `"R9W LIVE"`) matching
     * [formatDisconnectedDetectorStatus].
     */
    fun formatConnectedDetectorStatus(
        adapterType: AdapterType,
        capabilities: DetectorCapabilities,
        selectedUnidenModel: UnidenDetectorModel
    ): String {
        val capShort = capabilities.shortName.trim()
        val isV1Capabilities = capabilities.adapterType == AdapterType.V1_GEN2 ||
            capShort.startsWith("V1", ignoreCase = true) ||
            capabilities.modelName.contains("Valentine", ignoreCase = true)

        val shortLabel = when {
            isV1Capabilities || adapterType == AdapterType.V1_GEN2 -> "V1"
            else -> {
                val resolved = resolveUnidenShortLabel(
                    capabilities = capabilities,
                    selectedUnidenModel = selectedUnidenModel,
                    preferSelectedModel = false
                )
                resolved.ifBlank {
                    UnidenDetectorModel.displayShortCode(
                        selectedUnidenModel.shortCode,
                        capabilities.modelName
                    ).uppercase(Locale.US)
                }
            }
        }
        return "$shortLabel LIVE"
    }

    private fun resolveUnidenShortLabel(
        capabilities: DetectorCapabilities,
        selectedUnidenModel: UnidenDetectorModel,
        preferSelectedModel: Boolean
    ): String {
        val baseSelected = selectedUnidenModel.shortCode.uppercase(Locale.US)
        val capShort = capabilities.shortName.trim().uppercase(Locale.US)
        val isUnidenCap = capabilities.adapterType == AdapterType.UNIDEN
        val capMatchesSelected = isUnidenCap && (
            capShort == baseSelected ||
                capShort == "${baseSelected}W" ||
                UnidenDetectorModel.detectFromAdvertisedName(
                    capabilities.modelName,
                    selectedUnidenModel
                ) == selectedUnidenModel
            )

        if (preferSelectedModel) {
            val withWireless = if (capMatchesSelected) {
                when {
                    capShort == "${baseSelected}W" -> capShort
                    UnidenDetectorModel.hasWirelessSuffix(capabilities.modelName) -> "${baseSelected}W"
                    else -> baseSelected
                }
            } else {
                baseSelected
            }
            return withWireless
        }

        if (isUnidenCap && capShort.isNotBlank() && !capShort.equals("DET", ignoreCase = true)) {
            return UnidenDetectorModel.displayShortCode(capShort, capabilities.modelName)
                .uppercase(Locale.US)
        }
        return UnidenDetectorModel.displayShortCode(baseSelected, capabilities.modelName)
            .uppercase(Locale.US)
    }

    fun computeGaugeSnapshot(
        speedMph: Double,
        speedLimitMph: Int?,
        activeRadar: UnidenAlert?,
        unidenState: UnidenConnectionState,
        isMuted: Boolean,
        adapterType: AdapterType = RadarAppState.settings.value.adapterType,
        capabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
        preferredAddress: String = RadarAppState.settings.value.preferredR8Address,
        selectedUnidenModel: UnidenDetectorModel = RadarAppState.settings.value.unidenDetectorModel
    ): HudGaugeSnapshot {
        val actualMph = speedMph.roundToInt().coerceAtLeast(0)
        val validLimit = speedLimitMph?.takeIf { it > 0 }
        val zone = evaluateSpeedZone(speedMph = speedMph, speedLimitMph = validLimit)

        val maxScale = if (actualMph > 115 || (validLimit ?: 0) > 100) 160 else 120
        val speedProgress = (actualMph.toFloat() / maxScale.toFloat()).coerceIn(0f, 1f)
        val limitProgress = validLimit?.let { (it.toFloat() / maxScale.toFloat()).coerceIn(0f, 1f) }

        val maxBars = (activeRadar?.maxBars ?: 8).coerceAtLeast(1)
        val bars = activeRadar?.signalBars?.coerceIn(0, maxBars) ?: 0
        val isLaser = activeRadar?.band == RadarBand.LASER
        val radarIntensity = when {
            activeRadar == null -> 0f
            isLaser -> 1f
            else -> (bars.toFloat() / maxBars.toFloat()).coerceIn(0f, 1f)
        }

        val connected = unidenState is UnidenConnectionState.Connected
        val radarTitle = when {
            activeRadar != null -> activeRadar.band.displayName.uppercase()
            connected && isMuted -> "MUTED"
            connected -> "ARMED"
            unidenState is UnidenConnectionState.Connecting -> "LINK..."
            unidenState is UnidenConnectionState.Scanning -> "SCAN..."
            else -> "STBY"
        }
        val radarSubtitle = when {
            activeRadar != null -> "${activeRadar.direction.shortLabel} $bars/$maxBars"
            connected -> formatConnectedDetectorStatus(
                adapterType = adapterType,
                capabilities = capabilities,
                selectedUnidenModel = selectedUnidenModel
            )
            else -> formatDisconnectedDetectorStatus(
                adapterType = adapterType,
                capabilities = capabilities,
                preferredAddress = preferredAddress,
                selectedUnidenModel = selectedUnidenModel
            )
        }

        return HudGaugeSnapshot(
            actualSpeedMph = actualMph,
            speedLimitMph = validLimit,
            speedZone = zone,
            orangeMinMph = validLimit?.let { orangeMinMph(it) },
            orangeMaxMph = validLimit?.let { orangeMaxMph(it) },
            maxGaugeSpeedMph = maxScale,
            speedGaugeProgress = speedProgress,
            speedLimitGaugeProgress = limitProgress,
            radarIntensity = radarIntensity,
            radarBars = bars,
            radarMaxBars = maxBars,
            radarTitle = radarTitle,
            radarSubtitle = radarSubtitle,
            isRadarAlertActive = activeRadar != null,
            isLaserAlert = isLaser,
            isR8Connected = connected,
            isR8Muted = isMuted
        )
    }

    /**
     * Parses OpenStreetMap `maxspeed` tag values such as "65 mph", "55mph",
     * "100", "80 km/h", or compound tags like "55 mph; 45 mph" into integer MPH.
     * Returns null for non-numeric tokens such as "signals", "none", or zone strings
     * like "US:urban" (use [parseImplicitZoneMph] / [inferDefaultMphFromHighwayClass]).
     */
    fun parseOsmMaxspeedToMph(rawTag: String?): Int? {
        val raw = rawTag?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        if (raw == "none" || raw == "signals" || raw == "variable") return null

        val parts = raw.split(';', '|', ',')
        for (part in parts) {
            val token = part.trim()
            if (token.isEmpty()) continue
            val match = Regex("""^(\d+(?:\.\d+)?)\s*(mph|km/h|kph|kmh)?$""").find(token) ?: continue
            val numeric = match.groupValues[1].toDoubleOrNull()?.takeIf { it > 0.0 } ?: continue
            val unit = match.groupValues[2]
            val mph = when (unit) {
                "mph" -> numeric.roundToInt()
                "km/h", "kph", "kmh", "" -> (numeric * 0.621371).roundToInt()
                else -> continue
            }
            if (mph in 5..100) return mph
        }
        return null
    }

    /**
     * Resolves country/state implicit OSM maxspeed tokens (e.g., "US:urban", "US:rural",
     * "US:motorway", "DE:urban", "GB:motorway") to MPH when explicit numeric tags are absent.
     */
    fun parseImplicitZoneMph(rawTag: String?): Int? {
        val token = rawTag?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            token.endsWith(":motorway") -> when {
                token.startsWith("gb:") || token.startsWith("uk:") -> 70
                token.startsWith("ca:") -> 62
                else -> 65
            }
            token.endsWith(":nsl_dual") -> 70
            token.endsWith(":nsl_single") -> 60
            token.endsWith(":rural") || token.endsWith(":trunk") -> when {
                token.startsWith("ca:") -> 50
                else -> 55
            }
            token.endsWith(":urban") || token.endsWith(":residential") -> when {
                token.startsWith("us:") || token.startsWith("gb:") || token.startsWith("uk:") -> 25
                else -> 31 // 50 km/h urban standard outside US/UK
            }
            token.endsWith(":living_street") -> 15
            else -> null
        }
    }

    /**
     * Infers standard posted US speed limit MPH from an OSM `highway=*` classification
     * when the road way omits `maxspeed` in OpenStreetMap. Returns null for non-vehicular ways.
     */
    fun inferDefaultMphFromHighwayClass(highwayTag: String?): Int? {
        return when (highwayTag?.trim()?.lowercase()) {
            "motorway" -> 65
            "motorway_link" -> 45
            "trunk" -> 55
            "trunk_link" -> 40
            "primary" -> 45
            "primary_link" -> 35
            "secondary" -> 35
            "secondary_link" -> 30
            "tertiary" -> 30
            "tertiary_link" -> 25
            "unclassified" -> 30
            "residential", "service" -> 25
            "living_street" -> 15
            else -> null
        }
    }

    /**
     * Infers posted speed limit when Google Navigation SDK's SpeedingListener reports
     * percentageAboveLimit > 0 during active turn-by-turn guidance.
     */
    fun inferSpeedLimitFromNavSdkPercentage(
        currentSpeedMph: Double,
        percentageAboveLimit: Float
    ): Int? {
        if (currentSpeedMph < 8.0 || percentageAboveLimit <= 0f) return null
        val estimated = currentSpeedMph / (1.0 + percentageAboveLimit.toDouble() / 100.0)
        val rounded = estimated.roundToInt()
        if (rounded !in 5..95) return null
        val nearestFive = ((estimated / 5.0).roundToInt() * 5)
        return if (kotlin.math.abs(estimated - nearestFive) <= 2.1 && nearestFive >= 15) {
            nearestFive
        } else {
            rounded
        }
    }

    const val SPEED_LIMIT_JUMP_DEBOUNCE_THRESHOLD_MPH: Int = 10
    const val SPEED_LIMIT_JUMP_CONFIRM_LOOKUPS: Int = 2
    const val SPEED_LIMIT_JUMP_CONFIRM_MS: Long = 2_500L

    fun isSignificantLimitJump(previousLimitMph: Int?, candidateLimitMph: Int?): Boolean {
        if (previousLimitMph == null || candidateLimitMph == null) return false
        return kotlin.math.abs(candidateLimitMph - previousLimitMph) >= SPEED_LIMIT_JUMP_DEBOUNCE_THRESHOLD_MPH
    }
}

data class DebouncedSpeedLimitResult(
    val effectiveLimitMph: Int?,
    val wasDebounced: Boolean,
    val pendingLimitMph: Int? = null
)

/**
 * Debounces >= 10 mph speed-limit jumps on the same continuous road by requiring
 * 2 consecutive agreeing lookups OR >= 2.5 s confirmation before updating the displayed limit
 * (eliminating brief 55 -> 65 -> 55 highway blips), while applying updates immediately whenever
 * the normalized road name changes.
 */
class SpeedLimitJumpDebouncer(
    private val jumpThresholdMph: Int = SpeedLimitEvaluator.SPEED_LIMIT_JUMP_DEBOUNCE_THRESHOLD_MPH,
    private val requiredConsecutiveLookups: Int = SpeedLimitEvaluator.SPEED_LIMIT_JUMP_CONFIRM_LOOKUPS,
    private val confirmationWindowMs: Long = SpeedLimitEvaluator.SPEED_LIMIT_JUMP_CONFIRM_MS
) {
    private var confirmedLimitMph: Int? = null
    private var confirmedRoadKey: String = ""
    private var pendingLimitMph: Int? = null
    private var pendingFirstSeenMs: Long = 0L
    private var pendingAgreeCount: Int = 0

    fun reset() {
        confirmedLimitMph = null
        confirmedRoadKey = ""
        clearPending()
    }

    private fun clearPending() {
        pendingLimitMph = null
        pendingFirstSeenMs = 0L
        pendingAgreeCount = 0
    }

    fun evaluate(
        candidateLimitMph: Int?,
        normalizedRoadKey: String,
        nowMs: Long = System.currentTimeMillis()
    ): DebouncedSpeedLimitResult {
        val cleanRoadKey = normalizedRoadKey.trim().lowercase()
        if (candidateLimitMph == null) {
            return DebouncedSpeedLimitResult(
                effectiveLimitMph = null,
                wasDebounced = false,
                pendingLimitMph = pendingLimitMph
            )
        }

        val prevLimit = confirmedLimitMph
        val roadChanged = confirmedRoadKey.isNotEmpty() &&
            cleanRoadKey.isNotEmpty() &&
            confirmedRoadKey != cleanRoadKey

        if (prevLimit == null || roadChanged || kotlin.math.abs(candidateLimitMph - prevLimit) < jumpThresholdMph) {
            confirmedLimitMph = candidateLimitMph
            if (cleanRoadKey.isNotEmpty()) {
                confirmedRoadKey = cleanRoadKey
            }
            clearPending()
            return DebouncedSpeedLimitResult(
                effectiveLimitMph = candidateLimitMph,
                wasDebounced = false
            )
        }

        if (pendingLimitMph == candidateLimitMph) {
            pendingAgreeCount++
            val heldMs = (nowMs - pendingFirstSeenMs).coerceAtLeast(0L)
            if (pendingAgreeCount >= requiredConsecutiveLookups || heldMs >= confirmationWindowMs) {
                confirmedLimitMph = candidateLimitMph
                if (cleanRoadKey.isNotEmpty()) {
                    confirmedRoadKey = cleanRoadKey
                }
                clearPending()
                return DebouncedSpeedLimitResult(
                    effectiveLimitMph = candidateLimitMph,
                    wasDebounced = false
                )
            }
        } else {
            pendingLimitMph = candidateLimitMph
            pendingFirstSeenMs = nowMs
            pendingAgreeCount = 1
        }

        return DebouncedSpeedLimitResult(
            effectiveLimitMph = prevLimit,
            wasDebounced = true,
            pendingLimitMph = pendingLimitMph
        )
    }
}
