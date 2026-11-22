package com.example.uniden

import com.example.state.RadarBand
import com.example.state.UnidenAlert
import kotlin.math.abs

/**
 * Pure RF signal intelligence utilities:
 * - Ka-band police radar gun family hints
 * - Instant-On (I/O) spike classification
 * - Multi-bogey distinct frequency tracking
 */
object RadarSignalIntelligence {

    fun identifyGunFamilyHint(band: RadarBand, frequencyGhz: Double?): String? {
        if (frequencyGhz == null || frequencyGhz <= 0.0) return null
        return when (band) {
            RadarBand.KA -> when (frequencyGhz) {
                in 33.700..33.900 -> "MPH Bee III"
                in 34.200..34.480 -> "Stalker / Multa"
                in 34.600..34.820 -> "Stalker DSR"
                in 35.400..35.620 -> "Kustom Eagle"
                else -> "Ka Wide"
            }
            RadarBand.K -> when (frequencyGhz) {
                in 24.050..24.250 -> "K / BSM Band"
                else -> "K-Band"
            }
            RadarBand.MRCD -> "MRCD Photo"
            RadarBand.LASER -> "LIDAR Gun"
            RadarBand.POP -> "POP Burst"
            else -> null
        }
    }

    /**
     * Returns a natural Text-to-Speech phrase identifying the likely police radar system
     * from its band and frequency (spoken once on initial encounter acquisition).
     */
    fun spokenGunFamilyName(band: RadarBand, frequencyGhz: Double?): String? {
        return when (band) {
            RadarBand.KA -> {
                val freq = frequencyGhz?.takeIf { it > 0.0 } ?: return null
                when (freq) {
                    in 33.700..33.900 -> "M P H Bee 3"
                    in 34.200..34.480 -> "Stalker or MultaRadar"
                    in 34.600..34.820 -> "Stalker D S R"
                    in 35.400..35.620 -> "Kustom or Decatur"
                    else -> null
                }
            }
            RadarBand.MRCD -> "photo radar"
            RadarBand.POP -> "instant on"
            RadarBand.LASER -> "lidar"
            else -> null
        }
    }

    fun isInstantOnJump(previousBars: Int, newBars: Int, elapsedMs: Long): Boolean {
        if (elapsedMs > 2_500L) return false
        return (previousBars <= 1 && newBars >= 5) || (newBars - previousBars >= 4)
    }

    fun frequencyKey(band: RadarBand, frequencyGhz: Double?): String {
        val bucket = frequencyGhz?.takeIf { it > 0.0 }?.let {
            String.format(java.util.Locale.US, "%.2f", it)
        } ?: "any"
        return "${band.name}_$bucket"
    }

    fun frequenciesMatch(a: Double?, b: Double?, toleranceGhz: Double = 0.008): Boolean {
        if (a == null || b == null) return a == null && b == null
        return abs(a - b) <= toleranceGhz
    }

    fun countActiveBogeys(
        recentAlerts: List<UnidenAlert>,
        nowMs: Long = System.currentTimeMillis(),
        windowMs: Long = 6_000L
    ): Int {
        return recentAlerts
            .filter { (nowMs - it.timestampMs) <= windowMs }
            .map { frequencyKey(it.band, it.frequencyGhz) }
            .distinct()
            .size
    }
}
