package com.example.lockout

import android.location.Location
import com.example.db.AlertSource
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.sabre.AheadFilter
import com.example.service.VoiceAlertPolicy
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.GeoLockoutRule
import com.example.state.HeatmapRoadControlPin
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadControlType
import com.example.state.StandaloneLockoutCue
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UnidenAlert
import com.example.uniden.RadarSignalIntelligence
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Highway Radar-style GPS + Frequency Auto-Lockout and Speed-Based Quiet Ride evaluator.
 * - Never auto-locks Ka, Laser, MRCD, or POP alerts (safety invariant).
 * - Automatically learns stationary K / X false-alert rules after 3 consistent passes
 *   within ~120 m & +-5 MHz (+-0.005 GHz).
 * - When `DetectorCapabilities.supportsArrows == false` (`R4/R4w`) or `bogey.direction == UNKNOWN`,
 *   falls back cleanly to omnidirectional radius matching (`360°` azimuth) instead of requiring a
 *   directional heading cone match.
 * - Evaluates whether an alert should be audio-suppressed by a lockout or low-speed threshold.
 */
object LockoutEngine {

    const val MIN_AUTO_LEARN_PASSES = 2
    const val DEFAULT_AUTO_LEARN_PASSES = 3
    const val MAX_AUTO_LEARN_PASSES = 8
    const val DEFAULT_FREQ_TOLERANCE_MHZ: Int = 5
    const val DEFAULT_FREQ_TOLERANCE_GHZ: Double = 0.005
    const val LOW_SPEED_HEADING_GUARD_MPH: Double = 5.0
    const val CAMERA_LOCKOUT_MIN_RADIUS_METERS: Double = 100.0
    const val MRCD_CAMERA_CONFIRM_RADIUS_METERS: Double = 100.0
    const val TRAFFIC_LIGHT_RLC_LINK_RADIUS_METERS: Double = 75.0
    const val CAMERA_DIRECTION_TOLERANCE_DEG: Double = 55.0
    const val CANDIDATE_RADIUS_METERS: Double = 120.0
    private const val MPS_TO_MPH: Double = 2.23693629
    private const val PASSED_CENTER_DEADZONE_METERS = 35.0
    private const val PASSED_BEARING_CUTOFF_DEG = 110.0

    @Volatile
    private var lastMovingValidHeadingDeg: Double? = null

    enum class CameraHeadingMatchMode {
        DIRECTIONAL,
        BIDIRECTIONAL,
        OMNIDIRECTIONAL
    }

    data class LockoutCandidate(
        val lat: Double,
        val lng: Double,
        val band: RadarBand,
        val frequencyGhz: Double?,
        val bearingDeg: Double?,
        val roadName: String,
        var passCount: Int,
        var lastPassMs: Long,
        val frequencyMhz: Int? = Bogey.normalizeGhzToMhz(frequencyGhz),
        var linkedCameraId: String? = null,
        var mrcdConfirmed: Boolean = false
    )

    data class AudioSuppressionDecision(
        val shouldMuteAudio: Boolean,
        val matchedLockout: GeoLockoutRule? = null,
        val reason: String? = null
    )

    fun isEligibleForAutoLockout(band: RadarBand): Boolean {
        return band == RadarBand.K || band == RadarBand.X
    }

    fun isEligibleForGeofenceMute(band: RadarBand): Boolean {
        return band == RadarBand.K || band == RadarBand.X || band == RadarBand.MRCD || band == RadarBand.GATSO
    }

    fun isMrcdOrGatsoBand(band: RadarBand): Boolean {
        return band == RadarBand.MRCD || band == RadarBand.GATSO
    }

    /**
     * Hard safety guard for imported Share Intel Mode lockouts:
     * returns `true` only when [band] is not protected (`KA`, `LASER`, `POP` strictly return `false`).
     * Imported Intel Packs MUST NEVER create active or suggested lockouts for Ka, Laser, or POP.
     */
    fun isIntelPackLockoutBandAllowed(band: RadarBand): Boolean {
        return !AutoMuteIntelligenceEngine.isRadarBandProtected(band)
    }

    /**
     * Sanitizes a collection of radar bands from an imported Intel Pack lockout layer.
     * Drops any protected band (`KA`, `LASER`, `POP`) and returns `Pair(allowedCount, blockedCount)`.
     */
    fun sanitizeImportedIntelLockoutBands(bands: Collection<RadarBand>): Pair<Int, Int> {
        var allowed = 0
        var blocked = 0
        for (band in bands) {
            if (isIntelPackLockoutBandAllowed(band)) {
                allowed++
            } else {
                blocked++
            }
        }
        return allowed to blocked
    }

    /**
     * Filters imported Intel Pack lockout entries through the Ka / Laser / POP hard block,
     * returning `Pair(allowedEntries, blockedCount)` so repository import and preview UI can
     * surface blocked protected entries cleanly.
     */
    fun <T> filterAllowedIntelPackLockouts(
        entries: List<T>,
        bandSelector: (T) -> RadarBand
    ): Pair<List<T>, Int> {
        if (entries.isEmpty()) return emptyList<T>() to 0
        val allowed = ArrayList<T>(entries.size)
        var blocked = 0
        for (i in entries.indices) {
            val entry = entries[i]
            if (isIntelPackLockoutBandAllowed(bandSelector(entry))) {
                allowed.add(entry)
            } else {
                blocked++
            }
        }
        return allowed to blocked
    }

    /**
     * Applies the `< 5 mph` last-valid-heading guard so GPS bearing drift while stopped or creeping
     * through an intersection does not corrupt directional camera/lockout heading checks.
     */
    fun resolveEffectiveHeadingDeg(
        speedMph: Double?,
        currentHeadingDeg: Double?,
        lastValidHeadingDeg: Double?
    ): Double? {
        val cleanCurrent = currentHeadingDeg?.takeIf { it.isFinite() }
        val cleanLastValid = lastValidHeadingDeg?.takeIf { it.isFinite() }
        return if (speedMph != null && speedMph.isFinite() && speedMph < LOW_SPEED_HEADING_GUARD_MPH) {
            cleanLastValid ?: cleanCurrent
        } else {
            cleanCurrent ?: cleanLastValid
        }
    }

    /**
     * Resets the cached moving GNSS heading fallback for deterministic JVM unit tests.
     */
    fun resetLastMovingValidHeadingForTest() {
        lastMovingValidHeadingDeg = null
    }

    /**
     * Resolves the vehicle's effective heading from a [Location] using the `< 5 mph` red-light
     * heading guard, updating [lastMovingValidHeadingDeg] whenever a finite GNSS bearing is
     * observed at or above [LOW_SPEED_HEADING_GUARD_MPH].
     */
    fun resolveHeadingFromLocation(
        location: Location,
        speedMph: Double? = null,
        lastValidHeadingDeg: Double? = null
    ): Double? {
        val resolvedSpeedMph = speedMph?.takeIf { it.isFinite() }
            ?: if (location.hasSpeed() && location.speed.isFinite()) {
                location.speed.toDouble() * MPS_TO_MPH
            } else {
                null
            }
        val rawBearing = if (location.hasBearing() && location.bearing.isFinite()) {
            location.bearing.toDouble()
        } else {
            null
        }
        if (rawBearing != null &&
            resolvedSpeedMph != null &&
            resolvedSpeedMph >= LOW_SPEED_HEADING_GUARD_MPH
        ) {
            lastMovingValidHeadingDeg = rawBearing
        }
        return resolveEffectiveHeadingDeg(
            speedMph = resolvedSpeedMph,
            currentHeadingDeg = rawBearing,
            lastValidHeadingDeg = lastValidHeadingDeg ?: lastMovingValidHeadingDeg
        )
    }

    /**
     * Circular heading-cone check supporting DIRECTIONAL, BIDIRECTIONAL, and OMNIDIRECTIONAL modes.
     */
    fun isHeadingAlignedForCameraLockout(
        vehicleHeadingDeg: Double?,
        targetBearingDeg: Double?,
        toleranceDeg: Double = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG,
        mode: CameraHeadingMatchMode = CameraHeadingMatchMode.DIRECTIONAL
    ): Boolean {
        if (mode == CameraHeadingMatchMode.OMNIDIRECTIONAL) return true
        val cleanTarget = targetBearingDeg?.takeIf { it.isFinite() } ?: return true
        val cleanVehicle = vehicleHeadingDeg?.takeIf { it.isFinite() } ?: return false
        val cleanTol = if (toleranceDeg.isFinite()) toleranceDeg else AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
        val safeTol = cleanTol.coerceIn(15.0, 90.0)
        val forwardDelta = AutoMuteIntelligenceEngine.circularHeadingDeltaDeg(cleanVehicle, cleanTarget)
        if (forwardDelta <= safeTol) return true
        if (mode == CameraHeadingMatchMode.BIDIRECTIONAL) {
            val reverseTarget = (cleanTarget + 180.0) % 360.0
            val reverseDelta = AutoMuteIntelligenceEngine.circularHeadingDeltaDeg(cleanVehicle, reverseTarget)
            return reverseDelta <= safeTol
        }
        return false
    }

    /**
     * Matches a cached SC/RLC [TrafficCamera] pin against active [GeoLockoutRule] entries
     * where `enabled == true` and `suppressCameraCallout == true`.
     *
     * Strategy:
     * - Step A (Direct Link): If an enabled rule has `linkedCameraId == camera.id` and aligns with
     *   the directional heading cone (guarded by [lastValidHeadingDeg] when `speedMph < 5 mph`),
     *   return the closest direct match immediately.
     * - Step B (Spatial + Heading Fallback): Otherwise match via Haversine distance within
     *   `max(rule.radiusMeters, 100.0)` meters plus circular heading-cone alignment honoring the
     *   camera's direction tag (`camera.bearingDeg`) when present. Return the closest match.
     *
     * Does not require a radar band match for suppressing a camera callout.
     * Ka, Laser, and POP radar bands remain strictly protected from geofence/camera muting.
     */
    fun findMatchingCameraLockout(
        camera: TrafficCamera,
        lockouts: List<GeoLockoutRule>,
        vehicleHeadingDeg: Double? = null,
        speedMph: Double? = null,
        lastValidHeadingDeg: Double? = null,
        headingMode: CameraHeadingMatchMode = CameraHeadingMatchMode.DIRECTIONAL
    ): GeoLockoutRule? {
        if (lockouts.isEmpty() || !camera.lat.isFinite() || !camera.lng.isFinite()) return null
        val camPt = LatLngPoint(camera.lat, camera.lng)
        val effectiveHeading = resolveEffectiveHeadingDeg(
            speedMph = speedMph,
            currentHeadingDeg = vehicleHeadingDeg,
            lastValidHeadingDeg = lastValidHeadingDeg
        )

        fun matchesHeadingForRule(rule: GeoLockoutRule): Boolean {
            if (headingMode == CameraHeadingMatchMode.OMNIDIRECTIONAL) return true
            val camDir = camera.bearingDeg?.takeIf { it.isFinite() }
            if (camDir != null &&
                !isHeadingAlignedForCameraLockout(
                    vehicleHeadingDeg = effectiveHeading,
                    targetBearingDeg = camDir,
                    toleranceDeg = CAMERA_DIRECTION_TOLERANCE_DEG,
                    mode = headingMode
                )
            ) {
                return false
            }
            val ruleBearing = if (rule.matchHeading) rule.bearingDeg?.takeIf { it.isFinite() } else null
            if (ruleBearing != null) {
                val rawTol = rule.headingToleranceDeg
                val ruleTol = (if (rawTol.isFinite()) rawTol else AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG)
                    .coerceIn(15.0, 90.0)
                if (!isHeadingAlignedForCameraLockout(
                        vehicleHeadingDeg = effectiveHeading,
                        targetBearingDeg = ruleBearing,
                        toleranceDeg = ruleTol,
                        mode = headingMode
                    )
                ) {
                    return false
                }
            }
            return true
        }

        // Step A: Direct linkedCameraId match
        var bestDirect: GeoLockoutRule? = null
        var bestDirectDist = Double.POSITIVE_INFINITY
        for (i in lockouts.indices) {
            val rule = lockouts[i]
            if (!rule.enabled || !rule.suppressCameraCallout) continue
            if (rule.linkedCameraId != camera.id) continue
            if (!matchesHeadingForRule(rule)) continue
            val dist = if (rule.lat.isFinite() && rule.lng.isFinite()) {
                AheadFilter.haversineMeters(camPt, LatLngPoint(rule.lat, rule.lng))
            } else {
                0.0
            }
            if (dist < bestDirectDist) {
                bestDirectDist = dist
                bestDirect = rule
            }
        }
        if (bestDirect != null) return bestDirect

        // Step B: Spatial Haversine fallback within max(rule.radiusMeters, 100 m) + heading cone
        var bestSpatial: GeoLockoutRule? = null
        var bestSpatialDist = Double.POSITIVE_INFINITY
        for (i in lockouts.indices) {
            val rule = lockouts[i]
            if (!rule.enabled || !rule.suppressCameraCallout) continue
            if (!rule.lat.isFinite() || !rule.lng.isFinite()) continue
            val cleanRadius = if (rule.radiusMeters.isFinite()) rule.radiusMeters else CAMERA_LOCKOUT_MIN_RADIUS_METERS
            val maxDist = maxOf(cleanRadius.coerceIn(40.0, 600.0), CAMERA_LOCKOUT_MIN_RADIUS_METERS)
            val dist = AheadFilter.haversineMeters(camPt, LatLngPoint(rule.lat, rule.lng))
            if (!dist.isFinite() || dist > maxDist) continue
            if (!matchesHeadingForRule(rule)) continue
            if (dist < bestSpatialDist) {
                bestSpatialDist = dist
                bestSpatial = rule
            }
        }
        return bestSpatial
    }

    fun findMatchingCameraLockout(
        camera: TrafficCamera,
        lockouts: List<GeoLockoutRule>,
        location: Location,
        lastValidHeadingDeg: Double? = null,
        headingMode: CameraHeadingMatchMode = CameraHeadingMatchMode.DIRECTIONAL
    ): GeoLockoutRule? {
        val rawBearing = if (location.hasBearing() && location.bearing.isFinite()) location.bearing.toDouble() else null
        val speedMph = if (location.hasSpeed() && location.speed.isFinite()) {
            location.speed.toDouble() * MPS_TO_MPH
        } else {
            null
        }
        if (rawBearing != null && speedMph != null && speedMph >= LOW_SPEED_HEADING_GUARD_MPH) {
            lastMovingValidHeadingDeg = rawBearing
        }
        return findMatchingCameraLockout(
            camera = camera,
            lockouts = lockouts,
            vehicleHeadingDeg = rawBearing,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg ?: lastMovingValidHeadingDeg,
            headingMode = headingMode
        )
    }

    /**
     * Finds an existing enabled [GeoLockoutRule] at a cached camera intersection to update with
     * `mrcdConfirmed = true` when an MRCD/GATSO encounter confirms the fixed camera.
     * Strictly refuses to match protected radar bands (Ka, Laser, POP).
     */
    fun findExistingLockoutForMrcdCamera(
        camera: TrafficCamera,
        lockouts: List<GeoLockoutRule>,
        vehicleHeadingDeg: Double? = null,
        speedMph: Double? = null,
        lastValidHeadingDeg: Double? = null,
        headingMode: CameraHeadingMatchMode = CameraHeadingMatchMode.DIRECTIONAL
    ): GeoLockoutRule? {
        if (lockouts.isEmpty() || !camera.lat.isFinite() || !camera.lng.isFinite()) return null
        val eligible = lockouts.filter { rule ->
            rule.enabled && !AutoMuteIntelligenceEngine.isRadarBandProtected(rule.band)
        }
        if (eligible.isEmpty()) return null
        val camPt = LatLngPoint(camera.lat, camera.lng)
        val effectiveHeading = resolveEffectiveHeadingDeg(
            speedMph = speedMph,
            currentHeadingDeg = vehicleHeadingDeg,
            lastValidHeadingDeg = lastValidHeadingDeg
        )

        fun matchesHeading(rule: GeoLockoutRule): Boolean {
            if (headingMode == CameraHeadingMatchMode.OMNIDIRECTIONAL) return true
            val camDir = camera.bearingDeg?.takeIf { it.isFinite() }
            if (camDir != null &&
                !isHeadingAlignedForCameraLockout(
                    vehicleHeadingDeg = effectiveHeading,
                    targetBearingDeg = camDir,
                    toleranceDeg = CAMERA_DIRECTION_TOLERANCE_DEG,
                    mode = headingMode
                )
            ) {
                return false
            }
            val ruleBearing = if (rule.matchHeading) rule.bearingDeg?.takeIf { it.isFinite() } else null
            if (ruleBearing != null) {
                if (!isHeadingAlignedForCameraLockout(
                        vehicleHeadingDeg = effectiveHeading,
                        targetBearingDeg = ruleBearing,
                        toleranceDeg = rule.headingToleranceDeg,
                        mode = headingMode
                    )
                ) {
                    return false
                }
            }
            return true
        }

        // Direct link check first (even if user disabled camera callout suppression on this lockout)
        val direct = eligible
            .filter { it.linkedCameraId == camera.id && matchesHeading(it) }
            .minByOrNull { rule ->
                if (rule.lat.isFinite() && rule.lng.isFinite()) {
                    AheadFilter.haversineMeters(camPt, LatLngPoint(rule.lat, rule.lng))
                } else {
                    0.0
                }
            }
        if (direct != null) return direct

        // Spatial fallback within max(rule.radiusMeters, 100 m)
        var best: GeoLockoutRule? = null
        var bestDist = Double.POSITIVE_INFINITY
        for (i in eligible.indices) {
            val rule = eligible[i]
            if (!rule.lat.isFinite() || !rule.lng.isFinite()) continue
            val cleanRadius = if (rule.radiusMeters.isFinite()) rule.radiusMeters else MRCD_CAMERA_CONFIRM_RADIUS_METERS
            val maxDist = maxOf(cleanRadius.coerceIn(40.0, 600.0), MRCD_CAMERA_CONFIRM_RADIUS_METERS)
            val dist = AheadFilter.haversineMeters(camPt, LatLngPoint(rule.lat, rule.lng))
            if (!dist.isFinite() || dist > maxDist) continue
            if (!matchesHeading(rule)) continue
            if (dist < bestDist) {
                bestDist = dist
                best = rule
            }
        }
        return best
    }

    /**
     * Marks an existing intersection lockout rule as MRCD-confirmed, attaches [camera].id if unset,
     * and increments its hit/pass count.
     */
    fun confirmLockoutWithMrcdCamera(
        rule: GeoLockoutRule,
        camera: TrafficCamera
    ): GeoLockoutRule {
        return rule.copy(
            mrcdConfirmed = true,
            linkedCameraId = rule.linkedCameraId ?: camera.id,
            passCount = rule.passCount.coerceAtLeast(1) + 1
        )
    }

    /**
     * Creates a camera-linked SC/RLC [GeoLockoutRule] defaulting `suppressCameraCallout = true`.
     * Returns null if [band] is strictly protected (Ka, Laser, POP).
     */
    fun createCameraLinkedLockoutRule(
        camera: TrafficCamera,
        band: RadarBand = RadarBand.MRCD,
        frequencyGhz: Double? = null,
        radiusMeters: Double = CAMERA_LOCKOUT_MIN_RADIUS_METERS,
        bearingDeg: Double? = camera.bearingDeg,
        headingToleranceDeg: Double = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG,
        suppressCameraCallout: Boolean = true,
        mrcdConfirmed: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): GeoLockoutRule? {
        if (AutoMuteIntelligenceEngine.isRadarBandProtected(band)) return null
        if (!camera.lat.isFinite() || !camera.lng.isFinite()) return null
        val cleanBearing = bearingDeg?.takeIf { it.isFinite() }
        val cleanRadius = (if (radiusMeters.isFinite()) radiusMeters else CAMERA_LOCKOUT_MIN_RADIUS_METERS)
            .coerceIn(CAMERA_LOCKOUT_MIN_RADIUS_METERS, 600.0)
        val cleanTolerance = (if (headingToleranceDeg.isFinite()) {
            headingToleranceDeg
        } else {
            AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
        }).coerceIn(15.0, 90.0)
        val freqTol = if (isMrcdOrGatsoBand(band)) {
            AutoMuteIntelligenceEngine.MRCD_FREQ_TOLERANCE_GHZ
        } else {
            DEFAULT_FREQ_TOLERANCE_GHZ
        }
        return GeoLockoutRule(
            id = UUID.randomUUID().toString(),
            lat = camera.lat,
            lng = camera.lng,
            radiusMeters = cleanRadius,
            band = band,
            frequencyGhz = frequencyGhz,
            frequencyToleranceGhz = freqTol,
            bearingDeg = cleanBearing,
            headingToleranceDeg = cleanTolerance,
            matchHeading = cleanBearing != null,
            roadName = camera.roadName.ifBlank { camera.type.label },
            isAutoLearned = false,
            passCount = 1,
            enabled = true,
            createdAtMs = nowMs,
            frequencyMhz = Bogey.normalizeGhzToMhz(frequencyGhz),
            suppressCameraCallout = suppressCameraCallout,
            linkedCameraId = camera.id,
            mrcdConfirmed = mrcdConfirmed
        )
    }

    fun isRedLightOrCombinedCamera(camera: TrafficCamera): Boolean {
        return camera.type == TrafficCameraType.RED_LIGHT_CAMERA ||
            camera.type == TrafficCameraType.COMBINED
    }

    /**
     * Locates the nearest co-located `RED_LIGHT_CAMERA` or `COMBINED` camera within
     * [maxRadiusMeters] (default `75 m`) of a Traffic Light coordinate.
     */
    fun findCoLocatedRlcCamera(
        lat: Double,
        lng: Double,
        cameras: List<TrafficCamera>,
        maxRadiusMeters: Double = TRAFFIC_LIGHT_RLC_LINK_RADIUS_METERS
    ): TrafficCamera? {
        if (cameras.isEmpty() || !lat.isFinite() || !lng.isFinite()) return null
        val pinPt = LatLngPoint(lat, lng)
        val safeRadius = (if (maxRadiusMeters.isFinite()) maxRadiusMeters else TRAFFIC_LIGHT_RLC_LINK_RADIUS_METERS)
            .coerceIn(10.0, 250.0)
        var bestCam: TrafficCamera? = null
        var bestDist = Double.POSITIVE_INFINITY
        for (i in cameras.indices) {
            val cam = cameras[i]
            if (!isRedLightOrCombinedCamera(cam)) continue
            if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
            val dist = AheadFilter.haversineMeters(pinPt, LatLngPoint(cam.lat, cam.lng))
            if (dist.isFinite() && dist <= safeRadius && dist < bestDist) {
                bestDist = dist
                bestCam = cam
            }
        }
        return bestCam
    }

    /**
     * Locates a co-located `RED_LIGHT_CAMERA` or `COMBINED` camera within `75 m` of a
     * [RoadControlType.TRAFFIC_LIGHT] pin. Returns `null` for `STOP_SIGN` pins.
     */
    fun findCoLocatedRlcCameraForPin(
        pin: HeatmapRoadControlPin,
        cameras: List<TrafficCamera>,
        maxRadiusMeters: Double = TRAFFIC_LIGHT_RLC_LINK_RADIUS_METERS
    ): TrafficCamera? {
        if (pin.controlType != RoadControlType.TRAFFIC_LIGHT) return null
        return findCoLocatedRlcCamera(
            lat = pin.latitude,
            lng = pin.longitude,
            cameras = cameras,
            maxRadiusMeters = maxRadiusMeters
        )
    }

    /**
     * Checks whether an active linked [GeoLockoutRule] (`enabled == true`,
     * `linkedCameraId == camera.id`, `suppressCameraCallout == true`) exists for [camera].
     * Protected radar bands (`Ka`, `Laser`, `POP`) are never matched.
     */
    fun findActiveLinkedRlcMrcdLockout(
        camera: TrafficCamera,
        lockouts: List<GeoLockoutRule>
    ): GeoLockoutRule? {
        if (lockouts.isEmpty() || camera.id.isBlank()) return null
        return lockouts.firstOrNull { rule ->
            rule.enabled &&
                rule.suppressCameraCallout &&
                rule.linkedCameraId == camera.id &&
                !AutoMuteIntelligenceEngine.isRadarBandProtected(rule.band)
        }
    }

    /**
     * Builds (or updates) a Traffic Light co-located RLC + MRCD [GeoLockoutRule]:
     * - `linkedCameraId = camera.id`
     * - `suppressCameraCallout = true`
     * - `band = RadarBand.MRCD` (Ka/Laser/POP strictly protected)
     * - `mrcdConfirmed = true`
     * - Directional heading aligned to the camera's valid `direction` tag (`camera.bearingDeg`)
     *   or [approachHeadingDeg] / `pin.headingDeg`, falling back to omnidirectional only if both
     *   are null.
     */
    fun buildTrafficLightRlcMrcdLockoutRule(
        pin: HeatmapRoadControlPin,
        camera: TrafficCamera,
        approachHeadingDeg: Double? = pin.headingDeg,
        existingRule: GeoLockoutRule? = null,
        nowMs: Long = System.currentTimeMillis()
    ): GeoLockoutRule? {
        if (pin.controlType != RoadControlType.TRAFFIC_LIGHT) return null
        if (!isRedLightOrCombinedCamera(camera)) return null
        if (!camera.lat.isFinite() || !camera.lng.isFinite()) return null
        if (AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.MRCD)) return null

        val resolvedHeading = camera.bearingDeg?.takeIf { it.isFinite() }
            ?: approachHeadingDeg?.takeIf { it.isFinite() }
            ?: pin.headingDeg?.takeIf { it.isFinite() }
        val resolvedRadius = (existingRule?.radiusMeters ?: CAMERA_LOCKOUT_MIN_RADIUS_METERS)
            .takeIf { it.isFinite() }
            ?.coerceIn(CAMERA_LOCKOUT_MIN_RADIUS_METERS, 600.0)
            ?: CAMERA_LOCKOUT_MIN_RADIUS_METERS
        val resolvedTolerance = (existingRule?.headingToleranceDeg
            ?: AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG)
            .takeIf { it.isFinite() }
            ?.coerceIn(15.0, 90.0)
            ?: AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
        val resolvedRoadName = pin.roadName
            .ifBlank { camera.roadName }
            .ifBlank { existingRule?.roadName.orEmpty() }
            .ifBlank { camera.type.label }

        return GeoLockoutRule(
            id = existingRule?.id ?: UUID.randomUUID().toString(),
            lat = camera.lat,
            lng = camera.lng,
            radiusMeters = resolvedRadius,
            band = RadarBand.MRCD,
            frequencyGhz = existingRule?.frequencyGhz,
            frequencyToleranceGhz = AutoMuteIntelligenceEngine.MRCD_FREQ_TOLERANCE_GHZ,
            bearingDeg = resolvedHeading,
            headingToleranceDeg = resolvedTolerance,
            matchHeading = resolvedHeading != null,
            roadName = resolvedRoadName,
            isAutoLearned = false,
            passCount = existingRule?.passCount?.coerceAtLeast(1) ?: 1,
            enabled = true,
            createdAtMs = existingRule?.createdAtMs ?: nowMs,
            frequencyMhz = existingRule?.frequencyMhz ?: Bogey.normalizeGhzToMhz(existingRule?.frequencyGhz),
            suppressCameraCallout = true,
            linkedCameraId = camera.id,
            mrcdConfirmed = true
        )
    }

    /**
     * Evaluates whether a saved GPS lockout zone/rule at ([zoneLat], [zoneLng]) with [radiusMeters]
     * is currently active for the vehicle's position ([carLat], [carLng]) and directional
     * [vehicleHeadingDeg].
     *
     * When [omnidirectionalFallback] is true (e.g., `DetectorCapabilities.supportsArrows == false`
     * on Uniden R4/R4w or `bogey.direction == UNKNOWN`), directional heading cone and passed-bearing
     * checks are bypassed in favor of `360°` omnidirectional radius matching (`dist <= safeRadius`).
     *
     * Otherwise strictly rejects:
     * 1. Positions outside [radiusMeters].
     * 2. Opposite-direction or cross-street approaches outside the directional heading cone when
     *    the lockout has a recorded [zoneBearingDeg].
     * 3. Already-passed lockouts once the vehicle is > 35 m past the zone center and moving away
     *    (`circularHeadingDeltaDeg(vehicleHeadingDeg, bearingToZone) > 110°`).
     */
    fun isLockoutActiveForVehiclePositionAndHeading(
        carLat: Double,
        carLng: Double,
        vehicleHeadingDeg: Double?,
        zoneLat: Double,
        zoneLng: Double,
        radiusMeters: Double,
        zoneBearingDeg: Double?,
        headingToleranceDeg: Double = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG,
        omnidirectionalFallback: Boolean = false
    ): Boolean {
        if (!carLat.isFinite() || !carLng.isFinite() || !zoneLat.isFinite() || !zoneLng.isFinite()) {
            return false
        }
        val safeRadius = (if (radiusMeters.isFinite()) radiusMeters else CANDIDATE_RADIUS_METERS)
            .coerceIn(40.0, 600.0)
        val carPt = LatLngPoint(carLat, carLng)
        val zonePt = LatLngPoint(zoneLat, zoneLng)
        val dist = AheadFilter.haversineMeters(carPt, zonePt)
        if (!dist.isFinite() || dist > safeRadius) return false

        if (omnidirectionalFallback) {
            return true
        }

        val cleanVehicleHeading = vehicleHeadingDeg?.takeIf { it.isFinite() }
        val cleanZoneBearing = zoneBearingDeg?.takeIf { it.isFinite() }
        if (cleanZoneBearing != null) {
            if (cleanVehicleHeading == null) {
                return false
            }
            val cleanTol = if (headingToleranceDeg.isFinite()) {
                headingToleranceDeg
            } else {
                AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
            }
            val tol = cleanTol.coerceIn(15.0, 90.0)
            if (AutoMuteIntelligenceEngine.circularHeadingDeltaDeg(cleanVehicleHeading, cleanZoneBearing) > tol) {
                return false
            }
        }

        if (cleanVehicleHeading != null && dist > PASSED_CENTER_DEADZONE_METERS) {
            val bearingToZone = AheadFilter.bearingDegrees(carPt, zonePt)
            if (AutoMuteIntelligenceEngine.circularHeadingDeltaDeg(cleanVehicleHeading, bearingToZone) > PASSED_BEARING_CUTOFF_DEG) {
                return false
            }
        }
        return true
    }

    /**
     * Evaluates whether the vehicle is currently inside a valid, heading-matched GPS lockout zone
     * while operating in `STANDALONE_GPS` mode (no BLE detector connected, e.g. driving with a
     * standalone Uniden R7).
     *
     * Returns a [StandaloneLockoutCue] when inside a matching zone/rule, or `null` immediately
     * upon exiting the radius, turning outside the heading cone, or connecting a BLE detector.
     */
    fun evaluateStandaloneGpsLockoutCue(
        location: Location?,
        vehicleHeadingDeg: Double? = null,
        settings: RadarHudSettings,
        isBleDetectorConnected: Boolean,
        autoMuteZones: List<AutoMuteZoneEntity>,
        lockoutRules: List<GeoLockoutRule>,
        lastValidHeadingDeg: Double? = null,
        speedMph: Double? = null
    ): StandaloneLockoutCue? {
        if (isBleDetectorConnected || !settings.autoLockoutsEnabled || location == null) {
            return null
        }
        val carLat = location.latitude
        val carLng = location.longitude
        if (!carLat.isFinite() || !carLng.isFinite()) return null

        val resolvedSpeedMph = speedMph?.takeIf { it.isFinite() }
            ?: if (location.hasSpeed() && location.speed.isFinite()) {
                location.speed.toDouble() * MPS_TO_MPH
            } else {
                null
            }
        val locationBearing = if (location.hasBearing() && location.bearing.isFinite()) {
            location.bearing.toDouble()
        } else {
            null
        }
        if (locationBearing != null &&
            resolvedSpeedMph != null &&
            resolvedSpeedMph >= LOW_SPEED_HEADING_GUARD_MPH
        ) {
            lastMovingValidHeadingDeg = locationBearing
        }
        val rawBearing = vehicleHeadingDeg?.takeIf { it.isFinite() } ?: locationBearing
        val effectiveHeading = resolveEffectiveHeadingDeg(
            speedMph = resolvedSpeedMph,
            currentHeadingDeg = rawBearing,
            lastValidHeadingDeg = lastValidHeadingDeg ?: lastMovingValidHeadingDeg
        )
        val carPt = LatLngPoint(carLat, carLng)

        var bestCue: StandaloneLockoutCue? = null
        var bestDist = Double.POSITIVE_INFINITY

        val radarSourceName = AlertSource.RADAR.name
        for (i in autoMuteZones.indices) {
            val zone = autoMuteZones[i]
            if (!zone.enabled || zone.source != radarSourceName) continue
            val band = zone.resolvedRadarBand() ?: continue
            if (!isEligibleForGeofenceMute(band)) continue

            val active = isLockoutActiveForVehiclePositionAndHeading(
                carLat = carLat,
                carLng = carLng,
                vehicleHeadingDeg = effectiveHeading,
                zoneLat = zone.lat,
                zoneLng = zone.lng,
                radiusMeters = zone.radiusMeters,
                zoneBearingDeg = if (zone.matchHeading) zone.bearingDeg else null,
                headingToleranceDeg = zone.headingToleranceDeg
            )
            if (!active) continue

            val dist = AheadFilter.haversineMeters(carPt, LatLngPoint(zone.lat, zone.lng))
            if (dist < bestDist) {
                bestDist = dist
                bestCue = StandaloneLockoutCue(
                    zoneId = zone.id,
                    band = band,
                    frequencyGhz = zone.frequencyGhz,
                    roadName = zone.roadName,
                    radiusMeters = zone.radiusMeters,
                    distanceMeters = dist,
                    bearingDeg = zone.bearingDeg
                )
            }
        }

        for (i in lockoutRules.indices) {
            val rule = lockoutRules[i]
            if (!rule.enabled || !isEligibleForGeofenceMute(rule.band)) continue
            val active = isLockoutActiveForVehiclePositionAndHeading(
                carLat = carLat,
                carLng = carLng,
                vehicleHeadingDeg = effectiveHeading,
                zoneLat = rule.lat,
                zoneLng = rule.lng,
                radiusMeters = rule.radiusMeters,
                zoneBearingDeg = if (rule.matchHeading) rule.bearingDeg else null,
                headingToleranceDeg = rule.headingToleranceDeg
            )
            if (!active) continue

            val dist = AheadFilter.haversineMeters(carPt, LatLngPoint(rule.lat, rule.lng))
            if (dist < bestDist) {
                bestDist = dist
                bestCue = StandaloneLockoutCue(
                    zoneId = rule.id,
                    band = rule.band,
                    frequencyGhz = rule.frequencyGhz,
                    roadName = rule.roadName,
                    radiusMeters = rule.radiusMeters,
                    distanceMeters = dist,
                    bearingDeg = rule.bearingDeg
                )
            }
        }

        return bestCue
    }

    fun evaluateSuppression(
        bogey: Bogey,
        location: Location?,
        speedMph: Double,
        speedLimitMph: Int?,
        settings: RadarHudSettings,
        lockouts: List<GeoLockoutRule>,
        capabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
        lastValidHeadingDeg: Double? = null
    ): AudioSuppressionDecision {
        if (bogey.isJunked) {
            return AudioSuppressionDecision(shouldMuteAudio = false)
        }
        return evaluateSuppression(
            alert = bogey.toUnidenAlert(),
            location = location,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            settings = settings,
            lockouts = lockouts,
            capabilities = capabilities,
            lastValidHeadingDeg = lastValidHeadingDeg
        )
    }

    fun evaluateSuppression(
        alert: UnidenAlert,
        location: Location?,
        speedMph: Double,
        speedLimitMph: Int?,
        settings: RadarHudSettings,
        lockouts: List<GeoLockoutRule>,
        capabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
        lastValidHeadingDeg: Double? = null
    ): AudioSuppressionDecision {
        // Junked bogeys and Ka/Laser/POP alerts are never suppressed by lockouts or low-speed quiet ride
        if (alert.isJunked || !isEligibleForGeofenceMute(alert.band)) {
            return AudioSuppressionDecision(shouldMuteAudio = false)
        }

        val matched = if (settings.autoLockoutsEnabled && location != null) {
            findMatchingLockout(
                alert = alert,
                location = location,
                lockouts = lockouts,
                capabilities = capabilities,
                lastValidHeadingDeg = lastValidHeadingDeg,
                speedMph = speedMph
            )
        } else {
            null
        }
        if (matched != null) {
            val omniFallback = !capabilities.supportsArrows || alert.direction == RadarDirection.UNKNOWN
            val dirSuffix = when {
                omniFallback -> " • 360° Omni"
                matched.matchHeading && matched.bearingDeg != null -> " • Directional"
                else -> ""
            }
            return AudioSuppressionDecision(
                shouldMuteAudio = true,
                matchedLockout = matched,
                reason = "GPS Lockout (${matched.roadName.ifBlank { alert.band.displayName }}$dirSuffix)"
            )
        }

        // Low-speed quiet ride applies ONLY to K/X (never globally mutes MRCD/Gatso)
        if (!isEligibleForAutoLockout(alert.band)) {
            return AudioSuppressionDecision(shouldMuteAudio = false)
        }

        // Strict Speed-Limit Override: when exceeding (postedSpeedLimit + margin) with Quiet Over/Below
        // Speed Limit active, NEVER silence radar audio via Low-Speed Quiet Ride (e.g. 38 in a 25 zone).
        if (VoiceAlertPolicy.isOverSpeedLimitThreshold(speedMph, speedLimitMph, settings)) {
            return AudioSuppressionDecision(shouldMuteAudio = false)
        }

        if (settings.lowSpeedQuietMph > 0 && speedMph < settings.lowSpeedQuietMph) {
            return AudioSuppressionDecision(
                shouldMuteAudio = true,
                reason = "Low-Speed Quiet (<${settings.lowSpeedQuietMph} mph)"
            )
        }

        if (settings.quietBelowSpeedLimit &&
            speedLimitMph != null &&
            speedLimitMph > 0 &&
            !com.example.state.SpeedLimitEvaluator.isOverPostedLimit(speedMph, speedLimitMph)
        ) {
            return AudioSuppressionDecision(
                shouldMuteAudio = true,
                reason = "Quiet <= Speed Limit ($speedLimitMph mph)"
            )
        }

        return AudioSuppressionDecision(shouldMuteAudio = false)
    }

    fun findMatchingLockout(
        bogey: Bogey,
        location: Location,
        lockouts: List<GeoLockoutRule>,
        capabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
        lastValidHeadingDeg: Double? = null,
        speedMph: Double? = null
    ): GeoLockoutRule? {
        if (bogey.isJunked || !isEligibleForGeofenceMute(bogey.band)) return null
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return null
        val bearing = resolveHeadingFromLocation(
            location = location,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg
        )
        val omniFallback = !capabilities.supportsArrows || bogey.direction == RadarDirection.UNKNOWN

        return lockouts.firstOrNull { rule ->
            if (!rule.enabled || rule.band != bogey.band) return@firstOrNull false
            if (!isLockoutActiveForVehiclePositionAndHeading(
                    carLat = location.latitude,
                    carLng = location.longitude,
                    vehicleHeadingDeg = bearing,
                    zoneLat = rule.lat,
                    zoneLng = rule.lng,
                    radiusMeters = rule.radiusMeters,
                    zoneBearingDeg = if (rule.matchHeading) rule.bearingDeg else null,
                    headingToleranceDeg = rule.headingToleranceDeg,
                    omnidirectionalFallback = omniFallback
                )
            ) {
                return@firstOrNull false
            }
            val ruleFreqMhz = rule.frequencyMhz ?: Bogey.normalizeGhzToMhz(rule.frequencyGhz)
            val bogeyFreqMhz = bogey.frequencyMhz
            val safeFreqTolGhz = if (rule.frequencyToleranceGhz.isFinite()) rule.frequencyToleranceGhz else DEFAULT_FREQ_TOLERANCE_GHZ
            if (ruleFreqMhz != null && bogeyFreqMhz != null) {
                val tolMhz = (safeFreqTolGhz * 1_000.0).roundToInt().coerceAtLeast(DEFAULT_FREQ_TOLERANCE_MHZ)
                if (!RadarSignalIntelligence.frequenciesMatchMhz(ruleFreqMhz, bogeyFreqMhz, tolMhz)) {
                    return@firstOrNull false
                }
            }
            true
        }
    }

    fun findMatchingLockout(
        alert: UnidenAlert,
        location: Location,
        lockouts: List<GeoLockoutRule>,
        capabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
        lastValidHeadingDeg: Double? = null,
        speedMph: Double? = null
    ): GeoLockoutRule? {
        if (alert.isJunked || !isEligibleForGeofenceMute(alert.band)) return null
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return null
        val bearing = resolveHeadingFromLocation(
            location = location,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg
        )
        val omniFallback = !capabilities.supportsArrows || alert.direction == RadarDirection.UNKNOWN
        val alertFreqMhz = alert.frequencyMhz ?: Bogey.normalizeGhzToMhz(alert.frequencyGhz)

        return lockouts.firstOrNull { rule ->
            if (!rule.enabled || rule.band != alert.band) return@firstOrNull false
            if (!isLockoutActiveForVehiclePositionAndHeading(
                    carLat = location.latitude,
                    carLng = location.longitude,
                    vehicleHeadingDeg = bearing,
                    zoneLat = rule.lat,
                    zoneLng = rule.lng,
                    radiusMeters = rule.radiusMeters,
                    zoneBearingDeg = if (rule.matchHeading) rule.bearingDeg else null,
                    headingToleranceDeg = rule.headingToleranceDeg,
                    omnidirectionalFallback = omniFallback
                )
            ) {
                return@firstOrNull false
            }
            val ruleFreqMhz = rule.frequencyMhz ?: Bogey.normalizeGhzToMhz(rule.frequencyGhz)
            val safeFreqTolGhz = if (rule.frequencyToleranceGhz.isFinite()) rule.frequencyToleranceGhz else DEFAULT_FREQ_TOLERANCE_GHZ
            if (ruleFreqMhz != null && alertFreqMhz != null) {
                val tolMhz = (safeFreqTolGhz * 1_000.0).roundToInt().coerceAtLeast(DEFAULT_FREQ_TOLERANCE_MHZ)
                if (!RadarSignalIntelligence.frequenciesMatchMhz(ruleFreqMhz, alertFreqMhz, tolMhz)) {
                    return@firstOrNull false
                }
            } else if (rule.frequencyGhz != null && alert.frequencyGhz != null &&
                !RadarSignalIntelligence.frequenciesMatch(rule.frequencyGhz, alert.frequencyGhz, safeFreqTolGhz)
            ) {
                return@firstOrNull false
            }
            true
        }
    }

    fun recordCandidatePass(
        candidates: MutableList<LockoutCandidate>,
        lat: Double,
        lng: Double,
        bogey: Bogey,
        bearingDeg: Double?,
        roadName: String,
        sabreCorroborated: Boolean,
        existingRules: List<GeoLockoutRule>,
        requiredPassCount: Int = DEFAULT_AUTO_LEARN_PASSES,
        capabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
        nowMs: Long = System.currentTimeMillis(),
        defaultRadiusMeters: Double = CANDIDATE_RADIUS_METERS,
        headingToleranceDeg: Double = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
    ): GeoLockoutRule? {
        if (bogey.isJunked) return null
        return recordCandidatePass(
            candidates = candidates,
            lat = lat,
            lng = lng,
            band = bogey.band,
            frequencyGhz = bogey.frequencyGhz,
            bearingDeg = if (!capabilities.supportsArrows || bogey.direction == RadarDirection.UNKNOWN) null else bearingDeg,
            roadName = roadName,
            sabreCorroborated = sabreCorroborated,
            existingRules = existingRules,
            requiredPassCount = requiredPassCount,
            nowMs = nowMs,
            frequencyMhz = bogey.frequencyMhz,
            isJunked = bogey.isJunked,
            capabilities = capabilities,
            defaultRadiusMeters = defaultRadiusMeters,
            headingToleranceDeg = headingToleranceDeg
        )
    }

    /**
     * Tracks a completed K/X pass and returns a newly auto-learned GeoLockoutRule once
     * the same stationary spot + frequency has been passed on [requiredPassCount] separate passes
     * (default 3, configurable range 2–8).
     */
    fun recordCandidatePass(
        candidates: MutableList<LockoutCandidate>,
        lat: Double,
        lng: Double,
        band: RadarBand,
        frequencyGhz: Double?,
        bearingDeg: Double?,
        roadName: String,
        sabreCorroborated: Boolean,
        existingRules: List<GeoLockoutRule>,
        requiredPassCount: Int = DEFAULT_AUTO_LEARN_PASSES,
        nowMs: Long = System.currentTimeMillis(),
        frequencyMhz: Int? = Bogey.normalizeGhzToMhz(frequencyGhz),
        isJunked: Boolean = false,
        capabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
        defaultRadiusMeters: Double = CANDIDATE_RADIUS_METERS,
        headingToleranceDeg: Double = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
    ): GeoLockoutRule? {
        if (isJunked || !isEligibleForAutoLockout(band) || sabreCorroborated) return null
        val safeRadiusMeters = defaultRadiusMeters
            .takeIf { it.isFinite() && it > 0.0 }
            ?.coerceIn(100.0, 300.0)
            ?: CANDIDATE_RADIUS_METERS
        val safeHeadingToleranceDeg = headingToleranceDeg
            .takeIf { it.isFinite() && it > 0.0 }
            ?.coerceIn(20.0, 60.0)
            ?: AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
        val pt = LatLngPoint(lat, lng)
        val omniFallback = !capabilities.supportsArrows
        val effectiveFreqMhz = frequencyMhz ?: Bogey.normalizeGhzToMhz(frequencyGhz)
        val effectiveFreqGhz = frequencyGhz ?: Bogey.mhzToGhz(effectiveFreqMhz)

        // Skip if already covered by an existing rule in the same direction (or omnidirectionally on arrowless detectors)
        val alreadyExists = existingRules.any { r ->
            val rFreqMhz = r.frequencyMhz ?: Bogey.normalizeGhzToMhz(r.frequencyGhz)
            val rTolMhz = (r.frequencyToleranceGhz * 1_000.0).roundToInt().coerceAtLeast(DEFAULT_FREQ_TOLERANCE_MHZ)
            r.band == band &&
                AheadFilter.haversineMeters(pt, LatLngPoint(r.lat, r.lng)) <= r.radiusMeters &&
                (rFreqMhz == null || effectiveFreqMhz == null ||
                    RadarSignalIntelligence.frequenciesMatchMhz(rFreqMhz, effectiveFreqMhz, rTolMhz)) &&
                (omniFallback || !r.matchHeading || r.bearingDeg == null || bearingDeg == null ||
                    AutoMuteIntelligenceEngine.circularHeadingDeltaDeg(r.bearingDeg, bearingDeg) <= r.headingToleranceDeg.coerceIn(15.0, 90.0))
        }
        if (alreadyExists) return null

        val match = candidates.firstOrNull { c ->
            val cFreqMhz = c.frequencyMhz ?: Bogey.normalizeGhzToMhz(c.frequencyGhz)
            c.band == band &&
                AheadFilter.haversineMeters(pt, LatLngPoint(c.lat, c.lng)) <= safeRadiusMeters &&
                (cFreqMhz == null || effectiveFreqMhz == null ||
                    RadarSignalIntelligence.frequenciesMatchMhz(cFreqMhz, effectiveFreqMhz, DEFAULT_FREQ_TOLERANCE_MHZ)) &&
                (omniFallback || c.bearingDeg == null || bearingDeg == null ||
                    AutoMuteIntelligenceEngine.circularHeadingDeltaDeg(c.bearingDeg, bearingDeg) <= safeHeadingToleranceDeg)
        }

        if (match == null) {
            candidates.add(
                LockoutCandidate(
                    lat = lat,
                    lng = lng,
                    band = band,
                    frequencyGhz = effectiveFreqGhz,
                    bearingDeg = if (omniFallback) null else bearingDeg,
                    roadName = roadName,
                    passCount = 1,
                    lastPassMs = nowMs,
                    frequencyMhz = effectiveFreqMhz
                )
            )
            return null
        }

        // Require at least 2 minutes between distinct passes so sitting at a stoplight doesn't count as 3 passes
        if (nowMs - match.lastPassMs >= 120_000L) {
            match.passCount += 1
            match.lastPassMs = nowMs
        }

        val targetPasses = requiredPassCount.coerceIn(MIN_AUTO_LEARN_PASSES, MAX_AUTO_LEARN_PASSES)
        val resolvedBearing = if (omniFallback) null else (bearingDeg ?: match.bearingDeg)
        if (match.passCount >= targetPasses) {
            candidates.remove(match)
            return GeoLockoutRule(
                id = UUID.randomUUID().toString(),
                lat = match.lat,
                lng = match.lng,
                radiusMeters = safeRadiusMeters,
                band = band,
                frequencyGhz = effectiveFreqGhz,
                frequencyToleranceGhz = DEFAULT_FREQ_TOLERANCE_GHZ,
                bearingDeg = resolvedBearing,
                headingToleranceDeg = safeHeadingToleranceDeg,
                matchHeading = !omniFallback && resolvedBearing != null,
                roadName = roadName,
                isAutoLearned = true,
                passCount = match.passCount,
                enabled = true,
                createdAtMs = nowMs,
                frequencyMhz = effectiveFreqMhz
            )
        }
        return null
    }
}
