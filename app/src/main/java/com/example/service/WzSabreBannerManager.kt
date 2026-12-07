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
    const val PASS_DISTANCE_METERS: Double = PASS_DISTANCE_FEET / 3.2808399
    const val DIVERGE_INCREASE_FEET: Double = 150.0
    const val DIVERGE_INCREASE_METERS: Double = DIVERGE_INCREASE_FEET / 3.2808399
    const val FEED_CACHE_EXPIRY_MS: Long = 180_000L
    const val FEET_PER_METER: Double = 3.2808399
    const val METERS_PER_MILE: Double = 1_609.344

    enum class WazeBannerDismissReason {
        PASSED_ALERT,
        OFF_CORRIDOR_DIVERGING,
        CLEARED_OR_EXPIRED_FEED
    }

    data class DisplayedWazeCandidate(
        val id: String,
        val isSabreAlert: Boolean,
        val createdAtMs: Long,
        val type: SabreAlertType? = null,
        val lat: Double? = null,
        val lng: Double? = null
    )

    data class LifecycleEvaluationResult(
        val staleOrDismissedIds: Set<String>,
        val reasonsById: Map<String, WazeBannerDismissReason>
    )

    data class ActiveQueueEvaluation(
        val activeBanner: ThreatBanner?,
        val queuedBanners: List<ThreatBanner>,
        val passedAlertIds: Set<String>
    )

    /**
     * Stateful per-session tracker that re-evaluates displayed Waze/SABRE banners on every GPS
     * location tick and on every WzSabre `FETCH` completion for:
     * 1. Passed alert (`> 150 ft` behind heading / route progress).
     * 2. Turned off-corridor / diverging (no longer in active route corridor or forward cruise cone
     *    AND distance increased by `> 150 ft` from recorded minimum).
     * 3. Cleared / expired feed (absent from latest WzSabre `FETCH` response, or local cache age
     *    exceeding `180s` without fresh confirmation).
     */
    class BannerLifecycleTracker {
        private data class TrackedAlertState(
            val id: String,
            var lat: Double,
            var lng: Double,
            var type: SabreAlertType?,
            var minDistanceMeters: Double,
            var lastConfirmedAtMs: Long,
            var presentInLatestFetch: Boolean
        )

        private val tracked = LinkedHashMap<String, TrackedAlertState>()
        private var lastProcessedFetchAtMs: Long? = null
        private var hasReceivedFetchSnapshot: Boolean = false

        @Synchronized
        fun onAlertsObserved(
            alerts: List<RoadAlert>,
            confirmedAtMs: Long,
            carLat: Double?,
            carLng: Double?,
            isFetchResponse: Boolean,
            nowMs: Long = System.currentTimeMillis()
        ) {
            val carPt = if (carLat != null && carLng != null && carLat.isFinite() && carLng.isFinite()) {
                com.example.state.LatLngPoint(carLat, carLng)
            } else {
                null
            }
            if (isFetchResponse) {
                hasReceivedFetchSnapshot = true
                lastProcessedFetchAtMs = confirmedAtMs
                val incomingIds = HashSet<String>(alerts.size)
                alerts.forEach { incomingIds.add(it.id) }
                tracked.values.forEach { entry ->
                    entry.presentInLatestFetch = entry.id in incomingIds
                }
            }
            alerts.forEach { alert ->
                if (!alert.lat.isFinite() || !alert.lng.isFinite()) return@forEach
                val distMeters = if (carPt != null) {
                    com.example.sabre.AheadFilter.haversineMeters(
                        carPt,
                        com.example.state.LatLngPoint(alert.lat, alert.lng)
                    )
                } else {
                    alert.distanceMiles.coerceAtLeast(0.0) * METERS_PER_MILE
                }
                val existing = tracked[alert.id]
                if (existing == null) {
                    tracked[alert.id] = TrackedAlertState(
                        id = alert.id,
                        lat = alert.lat,
                        lng = alert.lng,
                        type = alert.type,
                        minDistanceMeters = distMeters,
                        lastConfirmedAtMs = confirmedAtMs.coerceAtMost(nowMs),
                        presentInLatestFetch = true
                    )
                } else {
                    existing.lat = alert.lat
                    existing.lng = alert.lng
                    existing.type = alert.type
                    if (distMeters < existing.minDistanceMeters) {
                        existing.minDistanceMeters = distMeters
                    }
                    if (isFetchResponse) {
                        existing.lastConfirmedAtMs = confirmedAtMs.coerceAtMost(nowMs)
                        existing.presentInLatestFetch = true
                    }
                }
            }
        }

        @Synchronized
        fun markFetchSnapshotCompleted(
            rawAlerts: List<RoadAlert>,
            fetchAtMs: Long,
            carLat: Double? = null,
            carLng: Double? = null,
            nowMs: Long = System.currentTimeMillis()
        ) {
            onAlertsObserved(
                alerts = rawAlerts,
                confirmedAtMs = fetchAtMs,
                carLat = carLat,
                carLng = carLng,
                isFetchResponse = true,
                nowMs = nowMs
            )
        }

        @Synchronized
        fun evaluateDisplayedBanners(
            displayedCandidates: List<DisplayedWazeCandidate>,
            carLat: Double?,
            carLng: Double?,
            carHeadingDeg: Double?,
            speedMps: Double,
            routePoints: List<com.example.state.LatLngPoint>,
            corridorWidthMeters: Double,
            lookaheadMiles: Double,
            rawFeedAlerts: List<RoadAlert>,
            latestFetchCompletedAtMs: Long?,
            nowMs: Long = System.currentTimeMillis()
        ): LifecycleEvaluationResult {
            if (displayedCandidates.isEmpty()) {
                return LifecycleEvaluationResult(emptySet(), emptyMap())
            }

            if (latestFetchCompletedAtMs != null && latestFetchCompletedAtMs != lastProcessedFetchAtMs) {
                markFetchSnapshotCompleted(
                    rawAlerts = rawFeedAlerts,
                    fetchAtMs = latestFetchCompletedAtMs,
                    carLat = carLat,
                    carLng = carLng,
                    nowMs = nowMs
                )
            } else if (rawFeedAlerts.isNotEmpty()) {
                onAlertsObserved(
                    alerts = rawFeedAlerts,
                    confirmedAtMs = latestFetchCompletedAtMs ?: nowMs,
                    carLat = carLat,
                    carLng = carLng,
                    isFetchResponse = false,
                    nowMs = nowMs
                )
            }

            val rawById = rawFeedAlerts.associateBy { it.id }
            val hasValidCarPos = carLat != null && carLng != null && carLat.isFinite() && carLng.isFinite()
            val carPt = if (hasValidCarPos) com.example.state.LatLngPoint(carLat!!, carLng!!) else null
            val staleIds = LinkedHashSet<String>()
            val reasons = LinkedHashMap<String, WazeBannerDismissReason>()

            for (candidate in displayedCandidates) {
                if (!candidate.isSabreAlert) continue
                val feedAlert = rawById[candidate.id]
                val entry = tracked[candidate.id]
                val isUserReport = candidate.id.startsWith("user_")

                // 3. Cleared / Expired Feed: absent from latest FETCH response OR cache age > 180s
                val confirmedAtMs = entry?.lastConfirmedAtMs ?: latestFetchCompletedAtMs ?: candidate.createdAtMs
                val cacheAgeMs = (nowMs - confirmedAtMs).coerceAtLeast(0L)
                val absentFromFetch = !isUserReport && (
                    (hasReceivedFetchSnapshot && feedAlert == null) ||
                        (rawFeedAlerts.isNotEmpty() && feedAlert == null) ||
                        (entry != null && !entry.presentInLatestFetch)
                    )
                if (absentFromFetch || cacheAgeMs > FEED_CACHE_EXPIRY_MS) {
                    staleIds.add(candidate.id)
                    reasons[candidate.id] = WazeBannerDismissReason.CLEARED_OR_EXPIRED_FEED
                    continue
                }

                if (!hasValidCarPos || carPt == null) continue
                val alertLat = candidate.lat ?: feedAlert?.lat ?: entry?.lat ?: continue
                val alertLng = candidate.lng ?: feedAlert?.lng ?: entry?.lng ?: continue
                if (!alertLat.isFinite() || !alertLng.isFinite()) continue
                val alertPt = com.example.state.LatLngPoint(alertLat, alertLng)
                val distMeters = com.example.sabre.AheadFilter.haversineMeters(carPt, alertPt)

                val trackedEntry = entry ?: TrackedAlertState(
                    id = candidate.id,
                    lat = alertLat,
                    lng = alertLng,
                    type = candidate.type ?: feedAlert?.type,
                    minDistanceMeters = distMeters,
                    lastConfirmedAtMs = confirmedAtMs,
                    presentInLatestFetch = feedAlert != null
                ).also { tracked[candidate.id] = it }

                if (distMeters < trackedEntry.minDistanceMeters) {
                    trackedEntry.minDistanceMeters = distMeters
                }

                // 1. Passed Alert: > 150 ft behind current heading / route progress
                if (hasVehiclePassedAlertWithRoute(
                        carLat = carPt.lat,
                        carLng = carPt.lng,
                        carHeadingDeg = carHeadingDeg,
                        alertLat = alertLat,
                        alertLng = alertLng,
                        routePoints = routePoints,
                        corridorWidthMeters = corridorWidthMeters
                    )
                ) {
                    staleIds.add(candidate.id)
                    reasons[candidate.id] = WazeBannerDismissReason.PASSED_ALERT
                    continue
                }

                // 2. Turned Off-Corridor / Diverging: outside corridor/cone AND distance increased > 150 ft from min
                val increaseMeters = distMeters - trackedEntry.minDistanceMeters
                if (increaseMeters > DIVERGE_INCREASE_METERS) {
                    val stillInCorridorOrCone = com.example.sabre.AheadFilter.isAlertWithinActiveCorridorOrCone(
                        alertPoint = alertPt,
                        carPoint = carPt,
                        bearingDeg = carHeadingDeg,
                        speedMps = speedMps,
                        routePoints = routePoints,
                        corridorWidthMeters = corridorWidthMeters,
                        lookaheadMiles = lookaheadMiles
                    )
                    if (!stillInCorridorOrCone) {
                        staleIds.add(candidate.id)
                        reasons[candidate.id] = WazeBannerDismissReason.OFF_CORRIDOR_DIVERGING
                        continue
                    }
                }
            }

            return LifecycleEvaluationResult(staleIds, reasons)
        }

        @Synchronized
        fun getTrackedCoordinate(alertId: String): Pair<Double, Double>? {
            val entry = tracked[alertId] ?: return null
            return entry.lat to entry.lng
        }

        @Synchronized
        fun clear() {
            tracked.clear()
            lastProcessedFetchAtMs = null
            hasReceivedFetchSnapshot = false
        }
    }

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
     * Returns true once the alert lies behind the vehicle's heading (`bearing delta > 100°` and
     * `distance > 150 ft`, or forward dot-product places the alert `> 150 ft` behind heading) so
     * banners and pinned map markers clear cleanly after passing.
     */
    fun hasVehiclePassedAlert(
        carLat: Double,
        carLng: Double,
        carHeadingDeg: Double?,
        alertLat: Double,
        alertLng: Double
    ): Boolean {
        if (carHeadingDeg == null || !carHeadingDeg.isFinite()) return false
        val carPt = com.example.state.LatLngPoint(carLat, carLng)
        val alertPt = com.example.state.LatLngPoint(alertLat, alertLng)
        val forwardDotMeters = com.example.sabre.AheadFilter.forwardDotProductMeters(carPt, carHeadingDeg, alertPt)
        if (forwardDotMeters < -PASS_DISTANCE_METERS) return true
        val distMeters = VoiceAlertPolicy.haversineMeters(carLat, carLng, alertLat, alertLng)
        val distFeet = distMeters * FEET_PER_METER
        if (distFeet <= PASS_DISTANCE_FEET) return false
        val bearingToAlert = VoiceAlertPolicy.initialBearingDegrees(carLat, carLng, alertLat, alertLng)
        val bearingDelta = VoiceAlertPolicy.angularDeltaDegrees(carHeadingDeg, bearingToAlert)
        return bearingDelta > PASS_BEARING_DELTA_DEG
    }

    /**
     * Route-aware passed check: returns true when the alert is `> 150 ft` behind the vehicle along
     * the active route corridor OR [hasVehiclePassedAlert] places it behind current heading.
     */
    fun hasVehiclePassedAlertWithRoute(
        carLat: Double,
        carLng: Double,
        carHeadingDeg: Double?,
        alertLat: Double,
        alertLng: Double,
        routePoints: List<com.example.state.LatLngPoint> = emptyList(),
        corridorWidthMeters: Double = 45.0
    ): Boolean {
        if (routePoints.size >= 2) {
            val signed = com.example.sabre.AheadFilter.signedRouteAheadMeters(
                com.example.state.LatLngPoint(carLat, carLng),
                com.example.state.LatLngPoint(alertLat, alertLng),
                routePoints
            )
            if (signed != null && signed.second <= corridorWidthMeters && signed.first < -PASS_DISTANCE_METERS) {
                return true
            }
        }
        return hasVehiclePassedAlert(
            carLat = carLat,
            carLng = carLng,
            carHeadingDeg = carHeadingDeg,
            alertLat = alertLat,
            alertLng = alertLng
        )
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
        val contextSubtitle = ActiveThreatResolver.sanitizeWazeAlertDescriptorSubtitle(
            rawText = sanitizeHazardText(rawSubtitle),
            primaryHeaderOrLabel = cleanTitleBase
        )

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
