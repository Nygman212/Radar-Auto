package com.example.service

import com.example.audio.AlertAudioManager
import com.example.state.ActiveThreatResolver
import com.example.state.LowLevelAlertPolicy
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.ThreatDistanceFormatter
import kotlin.math.roundToInt

/**
 * Coordinates persistent WzSabre HUD banners (both silent hazards and non-silent police/speed-trap
 * alerts) with live comma-formatted feet countdowns, tap-to-mute/dismiss queue promotion, and
 * automatic clearing once the vehicle passes the alert (`bearing delta > 100°` and `distance > 150 ft`,
 * or out of forward alert range).
 */
object WzSabreBannerManager {

    const val PASS_BEARING_DELTA_DEG: Double = 100.0
    const val PASS_DISTANCE_FEET: Double = 150.0
    const val FEET_PER_METER: Double = 3.2808399
    const val METERS_PER_MILE: Double = 1_609.344

    data class ActiveQueueEvaluation(
        val activeBanner: ThreatBanner?,
        val queuedBanners: List<ThreatBanner>,
        val passedAlertIds: Set<String>
    )

    /**
     * Standardized distance formatting: feet strictly below 1,000 ft ("850 ft"),
     * miles at 0.1 mi precision at or above 1,000 ft ("0.2 mi", "1.4 mi").
     */
    fun formatDistanceFeet(distanceMeters: Double): String =
        ThreatDistanceFormatter.formatDistanceMeters(distanceMeters)

    fun formatDistanceFeetFromInt(distanceFeet: Int): String =
        ThreatDistanceFormatter.formatDistanceFeet(distanceFeet)

    fun isPoliceOrSpeedTrap(type: SabreAlertType): Boolean =
        type == SabreAlertType.POLICE || type == SabreAlertType.SPEED_TRAP

    /**
     * Returns true once the alert lies behind the vehicle's heading (`bearing delta > 100°`)
     * AND at least `> 150 ft` away so banners and pinned map markers clear cleanly after passing.
     */
    fun hasVehiclePassedAlert(
        carLat: Double,
        carLng: Double,
        carHeadingDeg: Double?,
        alertLat: Double,
        alertLng: Double
    ): Boolean {
        if (carHeadingDeg == null || !carHeadingDeg.isFinite()) return false
        val distMeters = VoiceAlertPolicy.haversineMeters(carLat, carLng, alertLat, alertLng)
        val distFeet = distMeters * FEET_PER_METER
        if (distFeet <= PASS_DISTANCE_FEET) return false
        val bearingToAlert = VoiceAlertPolicy.initialBearingDegrees(carLat, carLng, alertLat, alertLng)
        val bearingDelta = VoiceAlertPolicy.angularDeltaDegrees(carHeadingDeg, bearingToAlert)
        return bearingDelta > PASS_BEARING_DELTA_DEG
    }

    /**
     * Evaluates the ordered queue of approaching WzSabre banners (both silent hazards and
     * police/speed traps) within [alertThresholdMiles], excluding dismissed and passed alerts.
     */
    fun evaluateQueue(
        carLat: Double,
        carLng: Double,
        carHeadingDeg: Double?,
        aheadAlerts: List<RoadAlert>,
        dismissedIds: Set<String>,
        alertThresholdMiles: Double,
        speedMph: Double,
        speedLimitMph: Int?,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis()
    ): ActiveQueueEvaluation {
        val passedIds = mutableSetOf<String>()
        val candidates = mutableListOf<Pair<RoadAlert, Double>>()

        for (alert in aheadAlerts) {
            if (alert.id in dismissedIds) continue
            val distMeters = VoiceAlertPolicy.haversineMeters(carLat, carLng, alert.lat, alert.lng)
            if (hasVehiclePassedAlert(carLat, carLng, carHeadingDeg, alert.lat, alert.lng)) {
                passedIds.add(alert.id)
                continue
            }
            val distMiles = distMeters / METERS_PER_MILE
            if (distMiles > alertThresholdMiles) continue
            candidates.add(alert to distMeters)
        }

        // Prioritize nearest approaching threats, breaking ties with Police/Speed Trap ahead of hazards
        val ordered = candidates.sortedWith(
            compareBy<Pair<RoadAlert, Double>> { it.second }
                .thenByDescending { if (isPoliceOrSpeedTrap(it.first.type)) 1 else 0 }
        )

        val banners = ordered.mapIndexed { _, (alert, distMeters) ->
            buildBannerForAlert(
                alert = alert,
                distanceMeters = distMeters,
                speedMph = speedMph,
                speedLimitMph = speedLimitMph,
                settings = settings,
                queuedCount = (ordered.size - 1).coerceAtLeast(0),
                nowMs = nowMs
            )
        }

        return ActiveQueueEvaluation(
            activeBanner = banners.firstOrNull(),
            queuedBanners = banners,
            passedAlertIds = passedIds
        )
    }

    private val DEBUG_OR_FONT_LABEL_REGEX = Regex(
        """(?:\[?\b(?:DEBUG|FONT|SIZE|TEXT_SIZE|SP|DP)\b[:=]?[^\])] *\]?|\b\d+(?:\.\d+)?\s*(?:sp|dp|px)\b)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Strips any debug or font-size diagnostic tokens (`16sp`, `12dp`, `DEBUG`, etc.) and
     * normalizes Tri-State road designations so the dedicated Waze Hazard Banner below `THEN`
     * renders clean production copy.
     */
    fun sanitizeHazardText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val stripped = DEBUG_OR_FONT_LABEL_REGEX.replace(raw, "").trim()
        return AddressDisplayFormatter.normalizeTriStateRoadName(stripped)
    }

    /**
     * Canonical category label for the dedicated Waze Hazard Banner slot below `THEN`:
     * `Police`, `Heavy Traffic`, or `Road Hazard` (plus specialized enforcement subtypes).
     */
    fun resolveHazardCategoryTitle(alert: RoadAlert, isTrafficJam: Boolean = LowLevelAlertPolicy.isTrafficJamAlert(alert)): String {
        val base = ActiveThreatResolver.resolveCleanPrimaryTitleBase(alert, isTrafficJam)
        return sanitizeHazardText(base).ifBlank {
            when {
                isTrafficJam -> "Heavy Traffic"
                isPoliceOrSpeedTrap(alert.type) -> "Police"
                else -> "Road Hazard"
            }
        }
    }

    fun buildBannerForAlert(
        alert: RoadAlert,
        distanceMeters: Double,
        speedMph: Double,
        speedLimitMph: Int?,
        settings: RadarHudSettings,
        queuedCount: Int = 0,
        nowMs: Long = System.currentTimeMillis()
    ): ThreatBanner {
        val distFeet = ThreatDistanceFormatter.metersToFeet(distanceMeters)
        val distLabel = formatDistanceFeet(distanceMeters)
        val isJam = LowLevelAlertPolicy.isTrafficJamAlert(alert)
        val lowLevelSilentReason = LowLevelAlertPolicy.silentReasonForSabre(alert, settings)
        val speedQuiet = VoiceAlertPolicy.shouldSuppressVoiceForSpeed(speedMph, speedLimitMph, settings)
        val underLimitMuted = AlertAudioManager.shouldMuteAllAudioForSpeedLimit(settings, speedMph, speedLimitMph)
        val suppressReason = when {
            isJam -> "Silent Hazard"
            underLimitMuted -> "Muted (<= ${speedLimitMph ?: 0} mph)"
            lowLevelSilentReason != null -> lowLevelSilentReason
            speedQuiet -> VoiceAlertPolicy.formatSpeedSuppressionReason(
                speedLimitMph,
                settings.speedThresholdMarginPercent
            )
            else -> null
        }
        val isSilent = suppressReason != null
        val source = ActiveThreatResolver.resolveSourceForAlert(alert)
        val cleanTitleBase = resolveHazardCategoryTitle(alert, isJam)
        val rawSubtitle = ActiveThreatResolver.buildDirectionalSourceContext(
            alert = alert,
            source = source,
            carHeadingDeg = null,
            isJam = isJam
        )
        val contextSubtitle = sanitizeHazardText(rawSubtitle).ifBlank { rawSubtitle }

        return ThreatBanner(
            id = alert.id,
            title = "$cleanTitleBase • $distLabel",
            subtitle = contextSubtitle,
            isRadar = false,
            isCritical = !isSilent && (isPoliceOrSpeedTrap(alert.type) || distFeet < ThreatDistanceFormatter.FEET_TO_MILES_THRESHOLD_FEET),
            isSilent = isSilent,
            createdAtMs = nowMs,
            isSabreAlert = true,
            sabreAlertType = alert.type,
            distanceFeet = distFeet,
            queuedAlertsCount = queuedCount
        )
    }
}
