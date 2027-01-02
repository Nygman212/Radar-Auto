package com.example.service

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Address
import android.location.Geocoder
import android.location.GnssStatus
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.car.app.connection.CarConnection
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import com.example.ai.RadarAiRepository
import com.example.audio.AlertAudioManager
import com.example.db.AlertDatabaseRepository
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.GpsLossMuteZoneEntity
import com.example.db.LearnedRoadControlEntity
import com.example.db.PerformanceRunEntity
import com.example.db.RadarAlertDatabase
import com.example.db.RejectedSuggestionEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.EnforcementRiskEngine
import com.example.heatmap.HeatmapClusterEngine
import com.example.lockout.LockoutEngine
import com.example.overlays.MachEHeadlightController
import com.example.sabre.AheadFilter
import com.example.sabre.RouteProjectionCache
import com.example.sabre.SabreClient
import com.example.state.ActiveCameraAlert
import com.example.state.AlertEncounter
import com.example.state.BogeyTelemetryStatus
import com.example.state.CarHardwareSpeedSample
import com.example.state.DemotedRlcPromotionEntry
import com.example.state.DetectorGpsPoi
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.EnforcementRiskState
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.FreeDriveLocationInfo
import com.example.state.GeoLockoutRule
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.LowLevelAlertPolicy
import com.example.state.ParkedVehiclePin
import com.example.state.PollingModeState
import com.example.state.RadarAppState
import com.example.state.RadarAppState.R8CommandFeedback
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarHudSettings
import com.example.state.RecentDestinationsStore
import com.example.state.RoadAlert
import com.example.state.RoadControlCacheSyncState
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.SabreStatus
import com.example.state.SettingsStore
import com.example.state.TelemetryGaugeBucket
import com.example.state.ThreatBanner
import com.example.state.TrackedBogey
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UnidenAlert
import com.example.state.UpcomingRoadControl
import com.example.state.buildRoadControlSyncStateFromResult
import com.example.state.shouldRunWeeklyRoadControlRefresh
import com.example.state.UnidenConnectionState
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.trip.AverageSpeedZoneTracker
import com.example.trip.TripSessionTracker
import com.example.trip.TripSummaryStore
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenR8BleManager
import com.example.voice.VoiceCommandCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Long-lived ForegroundService keeping Uniden R8 BLE GATT, SABRE polling,
 * road-snapped / fused GPS tracking, and Navigation TTS alerts alive while
 * the Galaxy Fold is folded or connected to Android Auto.
 */
class RadarForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "radar_hud_telemetry"
        const val NOTIFICATION_ID = 4208
        const val ACTION_START = "com.example.service.ACTION_START"
        const val ACTION_STOP = "com.example.service.ACTION_STOP"
        const val ACTION_MUTE_R8 = "com.example.service.ACTION_MUTE_R8"

        fun hasAnyForegroundPermission(context: Context): Boolean {
            val hasLoc = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val hasBt = UnidenR8BleManager.hasBluetoothPermissions(context)
            return hasLoc || hasBt
        }

        private const val IMU_IDLE_UNREGISTER_GRACE_MS = 5_000L
        internal const val ALTITUDE_LOCK_ACCURACY_METERS = 15.0f
        internal const val URBAN_NAV_MAX_ACCURACY_METERS = 85.0f
        internal const val BREADCRUMB_MAX_ACCURACY_METERS = RouteBreadcrumbRepository.MAX_VALID_ACCURACY_METERS
        internal const val PARKED_PIN_STEADY_SPEED_MIN_MPH: Double = 5.0
        internal const val PARKED_PIN_SOLID_GPS_MAX_ACCURACY_METERS: Float = 25.0f
        internal const val PARKED_PIN_INDOOR_POSE_MAX_DISTANCE_METERS: Double = 400.0
        internal const val HOME_GARAGE_PROXIMITY_METERS: Double = 120.0
        internal const val FAVORITE_ENTRANCE_MATCH_RADIUS_METERS: Double = 200.0
        const val FAVORITE_STREET_LOCK_RADIUS_METERS: Double = 60.0
        const val FAVORITE_STREET_LOCK_RELEASE_SPEED_MPH: Double = 8.0
        const val FAVORITE_STREET_LOCK_CROSS_STREET_DWELL_MS: Long = 2_500L
        internal const val ACTIVE_NAV_FAVORITE_GUARD_MIN_REMAINING_METERS: Int = 60
        internal const val ACTIVE_NAV_FAVORITE_CREEP_PIN_RADIUS_METERS: Double = 35.0
        const val COLD_START_PIN_HOLD_CREEP_MAX_SPEED_MPH: Double = 5.0
        const val COLD_START_PIN_HOLD_RADIUS_METERS: Double = 65.0
        const val GARAGE_MUTE_BLE_TX_COOLDOWN_MS: Long = 8_000L
        private const val GARAGE_MUTE_HOLDOFF_LOG_INTERVAL_MS: Long = 15_000L
        internal const val MAX_GARAGE_MUTE_DIAGNOSTIC_KEYS: Int = 32
        internal const val IDEA01_RECOMPUTE_MIN_INTERVAL_MS: Long = 2_000L
        internal const val ROAD_CONTROL_CRUISE_EVAL_INTERVAL_MS: Long = 1_000L
        internal const val STATIC_CAMERA_ANNOUNCE_COOLDOWN_MS: Long = 35_000L
        internal const val HOTSPOT_ANNOUNCE_COOLDOWN_MS: Long = 300_000L
        internal const val DEFAULT_BOUNDED_COOLDOWN_MAX_ENTRIES: Int = 64
        internal const val MRCD_CONFIRM_PERSIST_COOLDOWN_MS: Long = 30_000L
        internal const val MRCD_SUGGESTION_LOG_COOLDOWN_MS: Long = 60_000L
        internal const val MAX_AUTO_LOCKOUT_MOVEMENT_SIGNATURES: Int = 128
        internal const val ARRIVAL_NUMBERED_STREET_HOLD_MAX_SPEED_MPH: Double = 25.0
        internal const val ARRIVAL_NUMBERED_STREET_HOLD_RADIUS_METERS: Double = 75.0
        internal const val FAVORITE_DRIVEWAY_CORRIDOR_MAX_METERS: Double = 250.0
        private const val GARAGE_ZONE_STREET_LOCK_ID: String = "__garage_mute_zone__"
        private const val FAVORITE_STREET_LOCK_BEARING_TOLERANCE_DEG: Double = 45.0
        private val GARAGE_ZONE_LABEL_SUFFIX_REGEX = Regex(
            """(?:\s+garage\s*/\s*dead\s+zone|\s*/\s*dead\s+zone|\s+garage\s+mute|\s+dead\s+zone|\s+mute\s+zone|\s+garage)$""",
            RegexOption.IGNORE_CASE
        )
        private val STREET_KEYWORD_REGEX = Regex(
            """(?:\b(?:street|st|avenue|ave|road|rd|drive|dr|lane|ln|court|ct|place|pl|boulevard|blvd|parkway|pkwy|terrace|ter|circle|cir|way|trail|trl|highway|hwy|turnpike|tpke|expressway|expy|loop|plaza|plz|alley|aly|crescent|cres|run|pass|crossing|xing|pike|thruway|freeway|fwy|route|rte|broadway|causeway|cswy)\b\.?)""",
            RegexOption.IGNORE_CASE
        )
        private val ROUTE_SHIELD_TOKEN_REGEX = Regex(
            """(?:^|\b)(?:I|US|SR|CR|NY|NJ|CT|PA|MA|VT|NH|ME|MD|DE|VA|CA|TX|FL|OH|IL|MI|GA|NC|SC|WA|OR|CO|AZ)-\d{1,4}[A-Za-z]?(?:\b|$)""",
            RegexOption.IGNORE_CASE
        )
        private val GENERIC_PLACE_OR_ZONE_LABELS = setOf(
            "home",
            "work",
            "garage",
            "parking",
            "parking garage",
            "dead zone",
            "saved dead zone",
            "parking garage dead zone",
            "garage mute",
            "home garage",
            "work garage",
            "home garage mute",
            "work garage mute",
            "saved"
        )
        private const val PARKED_PIN_SAVE_DEBOUNCE_MS: Long = 3_000L
        private const val MAX_PENDING_BREADCRUMB_FIXES = 24
        private const val COALESCE_DUPLICATE_FIX_METERS = 3.0
        internal const val RESIDENTIAL_REFRESH_SPEED_THRESHOLD_MPH = 25.0
        internal const val RESIDENTIAL_TOMTOM_FALLBACK_MAX_SPEED_MPH = 35.0
        internal const val RESIDENTIAL_GEOCODE_MIN_INTERVAL_MS = 6_000L
        internal const val RESIDENTIAL_GEOCODE_MIN_DISPLACEMENT_METERS = 40.0f
        internal const val RESIDENTIAL_GEOCODE_STATIONARY_MOVE_METERS = 18.0f
        internal const val RESIDENTIAL_STREET_CHANGE_MIN_INTERVAL_MS = 1_500L
        private const val ANDROID_GEOCODER_TIMEOUT_MS = 2_500L
        internal const val AUTO_LOCKOUT_MIN_MOVEMENT_SPEED_MPH: Double = 5.0
        internal const val AUTO_LOCKOUT_MIN_DISPLACEMENT_METERS: Double = 50.0
        private const val AUTO_LOCKOUT_ODOMETER_MIN_STEP_METERS: Double = 3.0
        private const val AUTO_LOCKOUT_ODOMETER_MAX_STEP_METERS: Double = 500.0

        data class FavoriteStreetLockState(
            val lockedFavoriteId: String? = null,
            val lockedStreet: String? = null,
            val crossStreetKey: String? = null,
            val crossStreetDwellStartMs: Long? = null,
            val crossStreetAnchorBearingDeg: Double? = null,
            val releasedFavoriteId: String? = null
        )

        data class FavoriteStreetLockResolution(
            val resolvedStreet: String?,
            val isLocked: Boolean,
            val lockedFavoriteId: String? = null,
            val lockedFavoriteStreet: String? = null,
            val nextState: FavoriteStreetLockState = FavoriteStreetLockState()
        )

        private fun angularDeltaDeg(aDeg: Double, bDeg: Double): Double {
            val raw = abs((aDeg - bDeg) % 360.0)
            return if (raw > 180.0) 360.0 - raw else raw
        }

        /**
         * Pure, JVM-testable per-episode BLE mute TX cooldown guard preventing rapid edge
         * transitions from spamming `BTreqMUTE:1` for the same garage/dead zone within [cooldownMs].
         */
        fun shouldEmitGarageMuteBleTx(
            lastTxMs: Long,
            lastZoneId: String?,
            nextZoneId: String?,
            nowMs: Long,
            cooldownMs: Long = GARAGE_MUTE_BLE_TX_COOLDOWN_MS
        ): Boolean {
            if (lastTxMs <= 0L || cooldownMs <= 0L) return true
            val elapsedMs = nowMs - lastTxMs
            if (elapsedMs < 0L || elapsedMs >= cooldownMs) return true
            if (!lastZoneId.isNullOrBlank() && !nextZoneId.isNullOrBlank() && lastZoneId != nextZoneId) {
                return true
            }
            return false
        }

        /**
         * Pure-JVM GPS-loss-only gate for Garage Mute BLE `BTreqMUTE:1` TX:
         * - Crisp outdoor GPS (`!state.isGpsLost` or `!state.isMutedForGpsLoss`) NEVER emits
         *   `BTreqMUTE:1`.
         * - Actual indoor/garage GPS loss honors `GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand`
         *   for any active radar band and enforces the per-episode cooldown via
         *   [shouldEmitGarageMuteBleTx].
         */
        fun shouldAllowGarageMuteBleTxForState(
            state: com.example.state.GpsLossMuteState,
            activeBand: com.example.state.RadarBand?,
            settings: RadarHudSettings,
            lastTxMs: Long,
            lastZoneId: String?,
            nextZoneId: String?,
            nowMs: Long,
            cooldownMs: Long = GARAGE_MUTE_BLE_TX_COOLDOWN_MS,
            isDetectorGpsLost: Boolean = false
        ): Boolean {
            if (!state.isMutedForGpsLoss || (!state.isGpsLost && !isDetectorGpsLost)) return false
            val policyState = if (state.matchedZoneId.isNullOrBlank() && !nextZoneId.isNullOrBlank()) {
                state.copy(matchedZoneId = nextZoneId)
            } else {
                state
            }
            val shouldMuteActiveAlert = activeBand == null ||
                GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                    state = policyState,
                    band = activeBand,
                    settings = settings
                )
            if (!shouldMuteActiveAlert) return false
            return shouldEmitGarageMuteBleTx(
                lastTxMs = lastTxMs,
                lastZoneId = lastZoneId,
                nextZoneId = nextZoneId,
                nowMs = nowMs,
                cooldownMs = cooldownMs
            )
        }

        /**
         * Pure-JVM guard (`AUD-06`) ensuring an async cold-start parked-pin IO hydration only
         * applies when the session is still open, has not yet acquired a solid GPS lock, and the
         * currently active vehicle profile ID still matches [requestedVehicleId].
         */
        fun shouldApplyHydratedColdStartPin(
            requestedVehicleId: String,
            activeVehicleId: String,
            activeVehicleSessionOpen: Boolean,
            sessionHadSolidGpsLock: Boolean
        ): Boolean {
            val reqId = requestedVehicleId.trim()
            val activeId = activeVehicleId.trim()
            return activeVehicleSessionOpen &&
                !sessionHadSolidGpsLock &&
                reqId.isNotEmpty() &&
                reqId == activeId
        }

        internal fun looksLikeStreetOrAddress(text: String): Boolean {
            val cleaned = text.trim()
            if (cleaned.isEmpty()) return false
            if (cleaned.lowercase(Locale.US) in GENERIC_PLACE_OR_ZONE_LABELS) return false
            return AddressDisplayFormatter.hasLeadingHouseNumber(cleaned) ||
                AddressDisplayFormatter.isHighwayOrRoutePrefix(cleaned.substringBefore(" ")) ||
                ROUTE_SHIELD_TOKEN_REGEX.containsMatchIn(cleaned) ||
                STREET_KEYWORD_REGEX.containsMatchIn(cleaned)
        }

        /**
         * Pure-JVM helper returning true when [candidate] is a bare city/locality label (e.g.,
         * `"White Plains"` or `"White Plains, NY 10606"`) lacking a street suffix, route prefix,
         * or house number, or directly matching [knownCity].
         */
        internal fun isBareLocalityOrCityName(
            candidate: String?,
            knownCity: String? = null
        ): Boolean {
            val raw = candidate?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val strippedState = AddressDisplayFormatter.stripLeadingBareStatePrefix(raw)
            val firstSegment = AddressDisplayFormatter.stripLeadingBareStatePrefix(
                strippedState.substringBefore(",").trim()
            )
            if (firstSegment.isBlank()) return true
            if (looksLikeStreetOrAddress(firstSegment)) return false
            if (!knownCity.isNullOrBlank()) {
                val cityClean = knownCity.trim()
                if (firstSegment.equals(cityClean, ignoreCase = true) ||
                    raw.equals(cityClean, ignoreCase = true)
                ) {
                    return true
                }
            }
            return true
        }

        /**
         * Pure-JVM guard ensuring a bare city/locality candidate (e.g. `"White Plains"` or
         * `"White Plains, NY 10606"`) never overrides an active Favorite/Garage street lock or
         * substitutes into `lastKnownStreet`, `currentRoadName`, or `freeDriveLocationInfo.streetName`.
         */
        internal fun sanitizeStreetCandidateAgainstBareLocality(
            candidateStreet: String?,
            knownCity: String?,
            lockedOrGarageStreet: String?
        ): String? {
            val cleaned = candidateStreet?.trim()?.takeIf { it.isNotEmpty() }
            val fallbackLock = lockedOrGarageStreet?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) return fallbackLock
            if (isBareLocalityOrCityName(cleaned, knownCity)) {
                return fallbackLock
            }
            return cleaned
        }

        /**
         * Computes the shortest distance (in meters) from [point] to a Favorite's destination pin,
         * its optional Entrance Pin, and — when an Entrance Pin sits within a realistic long
         * driveway (`<= FAVORITE_DRIVEWAY_CORRIDOR_MAX_METERS`) — the connecting driveway segment.
         */
        internal fun distanceToFavoriteOrDrivewayMeters(
            point: LatLngPoint,
            fav: FavoriteDestination
        ): Double {
            val hasDest = fav.destination.lat.isFinite() && fav.destination.lng.isFinite()
            val entLat = fav.entranceLat
            val entLon = fav.entranceLon
            val hasEntrance = entLat != null && entLon != null && entLat.isFinite() && entLon.isFinite()
            var bestDist = Double.POSITIVE_INFINITY
            val destPt = if (hasDest) LatLngPoint(fav.destination.lat, fav.destination.lng) else null
            val entPt = if (hasEntrance) LatLngPoint(entLat!!, entLon!!) else null
            if (destPt != null) {
                bestDist = minOf(bestDist, AheadFilter.haversineMeters(point, destPt))
            }
            if (entPt != null) {
                bestDist = minOf(bestDist, AheadFilter.haversineMeters(point, entPt))
            }
            if (destPt != null && entPt != null) {
                val drivewayLen = AheadFilter.haversineMeters(destPt, entPt)
                if (drivewayLen > 1.0 && drivewayLen <= FAVORITE_DRIVEWAY_CORRIDOR_MAX_METERS) {
                    val refLatRad = Math.toRadians((destPt.lat + entPt.lat) * 0.5)
                    val metersPerDegLat = 111_132.92
                    val metersPerDegLon = 111_412.84 * kotlin.math.cos(refLatRad)
                    val ax = 0.0
                    val ay = 0.0
                    val bx = (entPt.lng - destPt.lng) * metersPerDegLon
                    val by = (entPt.lat - destPt.lat) * metersPerDegLat
                    val px = (point.lng - destPt.lng) * metersPerDegLon
                    val py = (point.lat - destPt.lat) * metersPerDegLat
                    val dx = bx - ax
                    val dy = by - ay
                    val lenSq = dx * dx + dy * dy
                    if (lenSq > 1e-6) {
                        val t = ((px * dx + py * dy) / lenSq).coerceIn(0.0, 1.0)
                        val projLat = destPt.lat + t * (entPt.lat - destPt.lat)
                        val projLng = destPt.lng + t * (entPt.lng - destPt.lng)
                        bestDist = minOf(bestDist, AheadFilter.haversineMeters(point, LatLngPoint(projLat, projLng)))
                    }
                }
            }
            return bestDist
        }

        /**
         * Dynamically parses an active Garage Mute Zone label into a clean street address when it
         * contains a real street/address (stripping suffixes like `" Garage / Dead Zone"` and
         * ignoring generic labels such as `"Parking Garage Dead Zone"` or `"Saved Dead Zone"`).
         */
        internal fun extractFormattedGarageZoneStreet(zoneLabel: String?): String? {
            val raw = zoneLabel?.trim()?.takeIf { it.isNotBlank() } ?: return null
            if (raw.lowercase(Locale.US) in GENERIC_PLACE_OR_ZONE_LABELS) return null
            var stripped = raw
            repeat(2) {
                stripped = GARAGE_ZONE_LABEL_SUFFIX_REGEX.replace(stripped, "").trim()
            }
            if (stripped.isBlank() || stripped.lowercase(Locale.US) in GENERIC_PLACE_OR_ZONE_LABELS) {
                return null
            }
            val strippedState = AddressDisplayFormatter.stripLeadingBareStatePrefix(stripped)
            if (strippedState.isBlank()) return null
            val firstSegment = strippedState.substringBefore(",").trim()
            val cleanedSegment = AddressDisplayFormatter.stripLeadingBareStatePrefix(firstSegment)
            if (cleanedSegment.isBlank() || cleanedSegment.lowercase(Locale.US) in GENERIC_PLACE_OR_ZONE_LABELS) {
                return null
            }
            val formatted = AddressDisplayFormatter.formatStreetSegmentPreservingHouseNumber(cleanedSegment)
                .ifBlank { cleanedSegment }
            val finalStreet = AddressDisplayFormatter.stripLeadingBareStatePrefix(formatted)
            if (finalStreet.isBlank() || !looksLikeStreetOrAddress(finalStreet)) return null
            return finalStreet
        }

        /**
         * Dynamically extracts and formats a saved [FavoriteDestination]'s street line through
         * [AddressDisplayFormatter] (with bare state-prefix stripping and house-number-first
         * preservation). Requires [looksLikeStreetOrAddress] so bare city/locality entries such as
         * `"White Plains, NY 10606"` return `null` instead of short-circuiting the Garage Mute Zone
         * street fallback. Falls back to `favorite.label` when address/name yield null and the label
         * contains a real street name/number (ignoring bare `"Home"` / `"Work"`).
         */
        internal fun extractFormattedFavoriteStreet(favorite: FavoriteDestination): String? {
            favorite.cleanPinZoneStreetOverride?.let { overrideRaw ->
                if (overrideRaw.equals(AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER, ignoreCase = true)) {
                    return AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER
                }
                val strippedState = AddressDisplayFormatter.stripLeadingBareStatePrefix(overrideRaw)
                val firstSegment = strippedState.substringBefore(",").trim()
                val cleanedSegment = AddressDisplayFormatter.stripLeadingBareStatePrefix(firstSegment)
                if (cleanedSegment.isNotBlank()) {
                    val formatted = AddressDisplayFormatter.formatStreetSegmentPreservingHouseNumber(cleanedSegment)
                        .ifBlank { cleanedSegment }
                    val finalStreet = AddressDisplayFormatter.stripLeadingBareStatePrefix(formatted)
                        .ifBlank { cleanedSegment }
                    if (finalStreet.isNotBlank()) {
                        return finalStreet
                    }
                }
            }
            for (candidateIdx in 0..1) {
                val raw = if (candidateIdx == 0) favorite.destination.address else favorite.destination.name
                val strippedState = AddressDisplayFormatter.stripLeadingBareStatePrefix(raw)
                if (strippedState.isBlank()) continue
                val firstSegment = strippedState.substringBefore(",").trim()
                val cleanedSegment = AddressDisplayFormatter.stripLeadingBareStatePrefix(firstSegment)
                if (cleanedSegment.isBlank() || cleanedSegment.lowercase(Locale.US) in GENERIC_PLACE_OR_ZONE_LABELS) {
                    continue
                }
                val formatted = AddressDisplayFormatter.formatStreetSegmentPreservingHouseNumber(cleanedSegment)
                    .ifBlank { cleanedSegment }
                val finalStreet = AddressDisplayFormatter.stripLeadingBareStatePrefix(formatted)
                if (candidateIdx == 1 &&
                    (finalStreet.equals(favorite.label, ignoreCase = true) ||
                        finalStreet.equals("Home", ignoreCase = true) ||
                        finalStreet.equals("Work", ignoreCase = true)) &&
                    !AddressDisplayFormatter.hasLeadingHouseNumber(finalStreet)
                ) {
                    continue
                }
                if (finalStreet.isNotBlank() && looksLikeStreetOrAddress(finalStreet)) {
                    return finalStreet
                }
            }
            val labelRaw = favorite.label.trim()
            if (labelRaw.isNotBlank() &&
                !labelRaw.equals("Home", ignoreCase = true) &&
                !labelRaw.equals("Work", ignoreCase = true)
            ) {
                val strippedState = AddressDisplayFormatter.stripLeadingBareStatePrefix(labelRaw)
                val firstSegment = strippedState.substringBefore(",").trim()
                val cleanedSegment = AddressDisplayFormatter.stripLeadingBareStatePrefix(firstSegment)
                if (cleanedSegment.isNotBlank()) {
                    val formatted = AddressDisplayFormatter.formatStreetSegmentPreservingHouseNumber(cleanedSegment)
                        .ifBlank { cleanedSegment }
                    val finalStreet = AddressDisplayFormatter.stripLeadingBareStatePrefix(formatted)
                    if (finalStreet.isNotBlank() &&
                        !finalStreet.equals("Home", ignoreCase = true) &&
                        !finalStreet.equals("Work", ignoreCase = true) &&
                        looksLikeStreetOrAddress(finalStreet)
                    ) {
                        return finalStreet
                    }
                }
            }
            return null
        }

        /**
         * Pure, JVM-testable Favorite & Garage Zone Street Lock resolver.
         *
         * Dynamically pins the nearest saved Favorite's formatted street name while within
         * [lockRadiusMeters] (`60.0 m`) to block nearby cross-street bleed while parked or pulling out.
         * When no Favorite matches within `60.0 m` and an active Garage Mute Zone label parses to a
         * real street address, locks that street while `speedMph <= GARAGE_GEOFENCE_MAX_SPEED_MPH`.
         *
         * Releases ONLY when:
         * 1. Vehicle clears [lockRadiusMeters] (`> 60.0 m`) from the favorite, OR
         * 2. Vehicle sustains speed `> [releaseSpeedMph]` (`> 8.0 mph`) on a confirmed different /
         *    cross-street bearing for `>= [crossStreetDwellMs]` (`2,500 ms`).
         *
         * Slowing back down to `<= [releaseSpeedMph]` (`<= 8.0 mph`) clears `releasedFavoriteId`
         * and re-engages the Favorite Street Lock immediately on arrival.
         */
        fun resolveFavoriteZoneStreetOverride(
            lat: Double,
            lng: Double,
            candidateStreet: String?,
            speedMph: Double,
            favorites: List<FavoriteDestination>,
            nowMs: Long,
            previousState: FavoriteStreetLockState = FavoriteStreetLockState(),
            bearingDeg: Double? = null,
            lockRadiusMeters: Double = FAVORITE_STREET_LOCK_RADIUS_METERS,
            releaseSpeedMph: Double = FAVORITE_STREET_LOCK_RELEASE_SPEED_MPH,
            crossStreetDwellMs: Long = FAVORITE_STREET_LOCK_CROSS_STREET_DWELL_MS,
            activeGarageMuteZoneLabel: String? = null,
            isGarageMuteActive: Boolean = false,
            isNoGpsParkingZone: Boolean = false,
            savedGarageZones: List<GpsLossZone> = emptyList(),
            isDetectorGpsLostInGarageZone: Boolean = false,
            activeNavStepStreet: String? = null,
            activeNavRemainingMeters: Int? = null
        ): FavoriteStreetLockResolution {
            val cleanedCandidate = AddressDisplayFormatter.stripLeadingBareStatePrefix(candidateStreet)
                .takeIf { it.isNotBlank() }
            if (!lat.isFinite() || !lng.isFinite()) {
                return FavoriteStreetLockResolution(
                    resolvedStreet = cleanedCandidate,
                    isLocked = false,
                    nextState = FavoriteStreetLockState()
                )
            }

            val currentPt = LatLngPoint(lat, lng)
            val isWithinGarageMuteSpeedCeiling = speedMph.isFinite() &&
                speedMph <= GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH
            val isActiveGarageOrNoGpsLoss = isGarageMuteActive ||
                isDetectorGpsLostInGarageZone ||
                isNoGpsParkingZone
            val matchedSavedGarageZone: GpsLossZone? = if (
                isActiveGarageOrNoGpsLoss &&
                isWithinGarageMuteSpeedCeiling &&
                savedGarageZones.isNotEmpty()
            ) {
                val hysteresisBuffer = if (isGarageMuteActive ||
                    isDetectorGpsLostInGarageZone ||
                    !previousState.lockedFavoriteId.isNullOrBlank()
                ) {
                    GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS
                } else {
                    0.0
                }
                var bestZone: GpsLossZone? = null
                var bestZoneDist = Double.POSITIVE_INFINITY
                for (i in savedGarageZones.indices) {
                    val zone = savedGarageZones[i]
                    if (!zone.enabled ||
                        !zone.entryLat.isFinite() ||
                        !zone.entryLng.isFinite() ||
                        !zone.radiusMeters.isFinite() ||
                        zone.radiusMeters <= 0.0
                    ) {
                        continue
                    }
                    val dist = AheadFilter.haversineMeters(
                        currentPt,
                        LatLngPoint(zone.entryLat, zone.entryLng)
                    )
                    if (dist <= zone.radiusMeters + hysteresisBuffer && dist < bestZoneDist) {
                        bestZoneDist = dist
                        bestZone = zone
                    }
                }
                bestZone
            } else {
                null
            }
            val inSavedGarageFootprint = isWithinGarageMuteSpeedCeiling && (
                matchedSavedGarageZone != null ||
                    isDetectorGpsLostInGarageZone ||
                    isNoGpsParkingZone
                )

            val cleanActiveNavStepStreet = AddressDisplayFormatter.stripLeadingBareStatePrefix(activeNavStepStreet)
                .takeIf { it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
            val enforceActiveNavStreetGuard = !isActiveGarageOrNoGpsLoss &&
                cleanActiveNavStepStreet != null &&
                activeNavRemainingMeters != null &&
                activeNavRemainingMeters > ACTIVE_NAV_FAVORITE_GUARD_MIN_REMAINING_METERS

            var nearestAnyFav: FavoriteDestination? = null
            var nearestAnyStreet: String? = null
            var nearestAnyDistMeters = Double.POSITIVE_INFINITY
            var nearestNamedFav: FavoriteDestination? = null
            var nearestNamedStreet: String? = null
            var nearestNamedDistMeters = Double.POSITIVE_INFINITY

            val matchedGarageCenterPt = matchedSavedGarageZone?.let {
                LatLngPoint(it.entryLat, it.entryLng)
            }

            for (i in favorites.indices) {
                val fav = favorites[i]
                val bestFavDist = distanceToFavoriteOrDrivewayMeters(currentPt, fav)
                val withinLockRadius = bestFavDist <= lockRadiusMeters
                if (!withinLockRadius && matchedSavedGarageZone == null) {
                    continue
                }
                val withinSavedGarageFootprint = if (!withinLockRadius &&
                    matchedSavedGarageZone != null &&
                    matchedGarageCenterPt != null &&
                    isWithinGarageMuteSpeedCeiling &&
                    bestFavDist < nearestNamedDistMeters
                ) {
                    val favDistFromZoneCenter = distanceToFavoriteOrDrivewayMeters(
                        matchedGarageCenterPt,
                        fav
                    )
                    favDistFromZoneCenter <= matchedSavedGarageZone.radiusMeters + lockRadiusMeters
                } else {
                    false
                }
                if (!withinLockRadius && !withinSavedGarageFootprint) {
                    continue
                }

                val formattedStreet = extractFormattedFavoriteStreet(fav)
                if (enforceActiveNavStreetGuard) {
                    val isParkedOrCreepingRightAtPin =
                        bestFavDist <= ACTIVE_NAV_FAVORITE_CREEP_PIN_RADIUS_METERS &&
                            speedMph.isFinite() &&
                            speedMph <= releaseSpeedMph
                    val matchesActiveNavStreet = formattedStreet != null &&
                        !AddressDisplayFormatter.isUncommittedPlaceholderStreet(formattedStreet) &&
                        AddressDisplayFormatter.doStreetNamesMatch(cleanActiveNavStepStreet, formattedStreet)
                    if (!matchesActiveNavStreet && !isParkedOrCreepingRightAtPin) {
                        continue
                    }
                }
                if (withinLockRadius) {
                    if (bestFavDist < nearestAnyDistMeters ||
                        (bestFavDist == nearestAnyDistMeters && nearestAnyStreet == null && formattedStreet != null)
                    ) {
                        nearestAnyDistMeters = bestFavDist
                        nearestAnyFav = fav
                        nearestAnyStreet = formattedStreet
                    }
                    if (formattedStreet != null && bestFavDist < nearestNamedDistMeters) {
                        nearestNamedDistMeters = bestFavDist
                        nearestNamedFav = fav
                        nearestNamedStreet = formattedStreet
                    }
                } else if (withinSavedGarageFootprint &&
                    formattedStreet != null &&
                    !AddressDisplayFormatter.isUncommittedPlaceholderStreet(formattedStreet)
                ) {
                    // Inside an active GPS-loss / muted saved garage zone (e.g., 150m multi-level
                    // garage), keep any named Favorite anchored to that garage zone eligible across
                    // the garage footprint so creeping > 60m from the pin never drops the latch.
                    nearestNamedDistMeters = bestFavDist
                    nearestNamedFav = fav
                    nearestNamedStreet = formattedStreet
                }
            }

            // Inside a no-GPS parking zone, honor the nearest Favorite's own street/override
            // (including null -> garage zone / "Unknown" fallback) rather than letting a farther
            // unrelated Favorite hijack the street name. Outdoors, fall back to the nearest named
            // Favorite within lockRadiusMeters (or matched saved garage footprint) as before.
            val selectedFav = if (isNoGpsParkingZone && nearestAnyFav != null) {
                nearestAnyFav
            } else {
                nearestNamedFav
            }
            val selectedStreet = if (isNoGpsParkingZone && nearestAnyFav != null) {
                nearestAnyStreet
            } else {
                nearestNamedStreet
            }

            val candidateIsConfirmedStreet = cleanedCandidate != null &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleanedCandidate) &&
                looksLikeStreetOrAddress(cleanedCandidate)
            val isMovingAboveReleaseSpeed = speedMph.isFinite() && speedMph > releaseSpeedMph

            // Explicit Favorite override to "Unknown": hold "Unknown" while inside the no-GPS zone
            // or while parked/creeping inside the pin zone, releasing immediately once outdoor GPS
            // confirms a real street above release speed (or outside lockRadiusMeters).
            if (selectedFav != null &&
                selectedStreet != null &&
                AddressDisplayFormatter.isUncommittedPlaceholderStreet(selectedStreet)
            ) {
                val favId = selectedFav.id
                if (isNoGpsParkingZone && isWithinGarageMuteSpeedCeiling) {
                    return FavoriteStreetLockResolution(
                        resolvedStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER,
                        isLocked = true,
                        lockedFavoriteId = favId,
                        lockedFavoriteStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER,
                        nextState = FavoriteStreetLockState(
                            lockedFavoriteId = favId,
                            lockedStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER
                        )
                    )
                }
                if (previousState.releasedFavoriteId == favId &&
                    isMovingAboveReleaseSpeed &&
                    (candidateIsConfirmedStreet || cleanedCandidate == null)
                ) {
                    return FavoriteStreetLockResolution(
                        resolvedStreet = cleanedCandidate,
                        isLocked = false,
                        nextState = previousState
                    )
                }
                if (!isNoGpsParkingZone && candidateIsConfirmedStreet && isMovingAboveReleaseSpeed) {
                    return FavoriteStreetLockResolution(
                        resolvedStreet = cleanedCandidate,
                        isLocked = false,
                        nextState = FavoriteStreetLockState(releasedFavoriteId = favId)
                    )
                }
                if (!isNoGpsParkingZone &&
                    cleanedCandidate == null &&
                    !isGarageMuteActive &&
                    speedMph.isFinite() &&
                    speedMph > GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_SPEED_MPH
                ) {
                    return FavoriteStreetLockResolution(
                        resolvedStreet = null,
                        isLocked = false,
                        nextState = FavoriteStreetLockState(releasedFavoriteId = favId)
                    )
                }
                return FavoriteStreetLockResolution(
                    resolvedStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER,
                    isLocked = true,
                    lockedFavoriteId = favId,
                    lockedFavoriteStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER,
                    nextState = FavoriteStreetLockState(
                        lockedFavoriteId = favId,
                        lockedStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER
                    )
                )
            }

            // No Favorite within 60 m resolved to a named street:
            // fall back to active Garage Mute Zone street while <= 12.0 mph; if in a no-GPS
            // parking zone and neither the nearest Favorite nor the active garage zone resolves
            // to a named street override, lock to "Unknown" until outdoor GPS confirms a street.
            if (selectedFav == null || selectedStreet.isNullOrBlank()) {
                if ((isGarageMuteActive || isNoGpsParkingZone || inSavedGarageFootprint) &&
                    isWithinGarageMuteSpeedCeiling
                ) {
                    val effectiveGarageLabel = activeGarageMuteZoneLabel?.takeIf { it.isNotBlank() }
                        ?: matchedSavedGarageZone?.label
                    val garageStreet = extractFormattedGarageZoneStreet(effectiveGarageLabel)
                    if (!garageStreet.isNullOrBlank()) {
                        val candidateKey = AddressDisplayFormatter.normalizeStreetNameForComparison(cleanedCandidate)
                        val garageKey = AddressDisplayFormatter.normalizeStreetNameForComparison(garageStreet)
                        val isDifferentFromGarage = candidateIsConfirmedStreet &&
                            candidateKey.isNotEmpty() &&
                            garageKey.isNotEmpty() &&
                            candidateKey != garageKey
                        val departedBySpeed = speedMph > releaseSpeedMph
                        if (!inSavedGarageFootprint && isDifferentFromGarage && departedBySpeed) {
                            return FavoriteStreetLockResolution(
                                resolvedStreet = cleanedCandidate,
                                isLocked = false,
                                nextState = FavoriteStreetLockState()
                            )
                        }
                        val pinnedStreet = resolveLatchedFavoritePinnedStreet(
                            favoriteStreet = garageStreet,
                            cleanedCandidate = cleanedCandidate.takeIf { candidateIsConfirmedStreet },
                            previousLockedStreet = previousState.lockedStreet.takeIf {
                                previousState.lockedFavoriteId == GARAGE_ZONE_STREET_LOCK_ID
                            },
                            inSavedGarageFootprint = inSavedGarageFootprint,
                            lockStillHeld = true
                        )
                        return FavoriteStreetLockResolution(
                            resolvedStreet = pinnedStreet,
                            isLocked = true,
                            lockedFavoriteId = GARAGE_ZONE_STREET_LOCK_ID,
                            lockedFavoriteStreet = garageStreet,
                            nextState = FavoriteStreetLockState(
                                lockedFavoriteId = GARAGE_ZONE_STREET_LOCK_ID,
                                lockedStreet = pinnedStreet
                            )
                        )
                    }
                    if (isNoGpsParkingZone) {
                        val lockId = nearestAnyFav?.id ?: GARAGE_ZONE_STREET_LOCK_ID
                        return FavoriteStreetLockResolution(
                            resolvedStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER,
                            isLocked = true,
                            lockedFavoriteId = lockId,
                            lockedFavoriteStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER,
                            nextState = FavoriteStreetLockState(
                                lockedFavoriteId = lockId,
                                lockedStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER
                            )
                        )
                    }
                }
                return FavoriteStreetLockResolution(
                    resolvedStreet = cleanedCandidate,
                    isLocked = false,
                    nextState = FavoriteStreetLockState()
                )
            }

            val favId = selectedFav.id
            val favoriteStreet = selectedStreet
            val candidateKey = AddressDisplayFormatter.normalizeStreetNameForComparison(cleanedCandidate)
            val favoriteKey = AddressDisplayFormatter.normalizeStreetNameForComparison(favoriteStreet)
            val isDifferentStreet = candidateIsConfirmedStreet &&
                candidateKey.isNotEmpty() &&
                favoriteKey.isNotEmpty() &&
                candidateKey != favoriteKey

            // Keep releasedFavoriteId active while speed remains > releaseSpeedMph during departure,
            // even if cleanedCandidate is temporarily null while awaiting fresh reverse-geocoding.
            // Slowing back down to <= releaseSpeedMph (<= 8.0 mph) clears releasedFavoriteId and
            // re-engages the Favorite Street Lock immediately on arrival.
            if (!inSavedGarageFootprint &&
                previousState.releasedFavoriteId == favId &&
                isMovingAboveReleaseSpeed &&
                (isDifferentStreet || cleanedCandidate == null)
            ) {
                return FavoriteStreetLockResolution(
                    resolvedStreet = cleanedCandidate,
                    isLocked = false,
                    nextState = previousState
                )
            }

            // HF-02: Once moving above garage geofence exit speed (> 17.0 mph) outside garage mute
            // with no candidate street yet, release the favorite lock instead of re-pinning it.
            if (cleanedCandidate == null &&
                !isGarageMuteActive &&
                !inSavedGarageFootprint &&
                speedMph.isFinite() &&
                speedMph > GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_SPEED_MPH
            ) {
                return FavoriteStreetLockResolution(
                    resolvedStreet = null,
                    isLocked = false,
                    nextState = FavoriteStreetLockState(releasedFavoriteId = favId)
                )
            }

            if (!isDifferentStreet) {
                val pinnedStreet = resolveLatchedFavoritePinnedStreet(
                    favoriteStreet = favoriteStreet,
                    cleanedCandidate = cleanedCandidate,
                    previousLockedStreet = previousState.lockedStreet.takeIf {
                        previousState.lockedFavoriteId == favId
                    },
                    inSavedGarageFootprint = inSavedGarageFootprint,
                    lockStillHeld = true
                )
                return FavoriteStreetLockResolution(
                    resolvedStreet = pinnedStreet,
                    isLocked = true,
                    lockedFavoriteId = favId,
                    lockedFavoriteStreet = favoriteStreet,
                    nextState = FavoriteStreetLockState(
                        lockedFavoriteId = favId,
                        lockedStreet = pinnedStreet
                    )
                )
            }

            // Inside an active saved garage zone (<= 15.0 mph) or while Garage Mode / R8w GPS:LOST
            // is active, latch strictly to the Favorite street and block perimeter cross-street flips
            // (e.g., 117 S State St / 707 Washington Blvd) until exiting the zone with outdoor lock.
            if (inSavedGarageFootprint || !isMovingAboveReleaseSpeed) {
                val pinnedStreet = resolveLatchedFavoritePinnedStreet(
                    favoriteStreet = favoriteStreet,
                    cleanedCandidate = cleanedCandidate,
                    previousLockedStreet = previousState.lockedStreet.takeIf {
                        previousState.lockedFavoriteId == favId
                    },
                    inSavedGarageFootprint = inSavedGarageFootprint,
                    lockStillHeld = true
                )
                return FavoriteStreetLockResolution(
                    resolvedStreet = pinnedStreet,
                    isLocked = true,
                    lockedFavoriteId = favId,
                    lockedFavoriteStreet = favoriteStreet,
                    nextState = FavoriteStreetLockState(
                        lockedFavoriteId = favId,
                        lockedStreet = pinnedStreet
                    )
                )
            }

            val validBearing = bearingDeg?.takeIf { it.isFinite() }
            val anchorBearing = previousState.crossStreetAnchorBearingDeg?.takeIf { it.isFinite() }
            val bearingConsistent = validBearing == null ||
                anchorBearing == null ||
                angularDeltaDeg(validBearing, anchorBearing) <= FAVORITE_STREET_LOCK_BEARING_TOLERANCE_DEG

            val continuingSameCrossStreetDwell = previousState.lockedFavoriteId == favId &&
                previousState.crossStreetKey == candidateKey &&
                previousState.crossStreetDwellStartMs != null &&
                bearingConsistent

            if (continuingSameCrossStreetDwell) {
                val dwellStartMs = previousState.crossStreetDwellStartMs!!
                val elapsedMs = (nowMs - dwellStartMs).coerceAtLeast(0L)
                if (elapsedMs >= crossStreetDwellMs.coerceAtLeast(0L)) {
                    return FavoriteStreetLockResolution(
                        resolvedStreet = cleanedCandidate,
                        isLocked = false,
                        nextState = FavoriteStreetLockState(releasedFavoriteId = favId)
                    )
                }
                return FavoriteStreetLockResolution(
                    resolvedStreet = favoriteStreet,
                    isLocked = true,
                    lockedFavoriteId = favId,
                    lockedFavoriteStreet = favoriteStreet,
                    nextState = FavoriteStreetLockState(
                        lockedFavoriteId = favId,
                        lockedStreet = favoriteStreet,
                        crossStreetKey = candidateKey,
                        crossStreetDwellStartMs = dwellStartMs,
                        crossStreetAnchorBearingDeg = anchorBearing ?: validBearing
                    )
                )
            }

            if (crossStreetDwellMs <= 0L) {
                return FavoriteStreetLockResolution(
                    resolvedStreet = cleanedCandidate,
                    isLocked = false,
                    nextState = FavoriteStreetLockState(releasedFavoriteId = favId)
                )
            }

            return FavoriteStreetLockResolution(
                resolvedStreet = favoriteStreet,
                isLocked = true,
                lockedFavoriteId = favId,
                lockedFavoriteStreet = favoriteStreet,
                nextState = FavoriteStreetLockState(
                    lockedFavoriteId = favId,
                    lockedStreet = favoriteStreet,
                    crossStreetKey = candidateKey,
                    crossStreetDwellStartMs = nowMs,
                    crossStreetAnchorBearingDeg = validBearing
                )
            )
        }

        /**
         * Pure-JVM arrival house-number latch helper (`[BUG-04]`):
         * When [lockStillHeld] && `![inSavedGarageFootprint]`, upgrades to [cleanedCandidate] if it
         * carries a leading house number on the same normalized street as [favoriteStreet]; otherwise
         * preserves [previousLockedStreet] (e.g., `"18 Vermont Ave"`) if it already carries a leading
         * house number on the same normalized street rather than downgrading to an unnumbered
         * [favoriteStreet] (e.g., `"Vermont Avenue"`).
         */
        internal fun resolveLatchedFavoritePinnedStreet(
            favoriteStreet: String,
            cleanedCandidate: String?,
            previousLockedStreet: String? = null,
            inSavedGarageFootprint: Boolean = false,
            lockStillHeld: Boolean = true
        ): String {
            val cleanFavorite = AddressDisplayFormatter.stripLeadingBareStatePrefix(favoriteStreet)
                .takeIf { it.isNotBlank() } ?: favoriteStreet.trim()
            if (!lockStillHeld || inSavedGarageFootprint || cleanFavorite.isEmpty()) {
                return cleanFavorite
            }
            val cleanCand = AddressDisplayFormatter.stripLeadingBareStatePrefix(cleanedCandidate)
                .takeIf { it.isNotBlank() }
            if (cleanCand != null &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleanCand) &&
                AddressDisplayFormatter.hasLeadingHouseNumber(cleanCand) &&
                AddressDisplayFormatter.doStreetNamesMatch(cleanCand, cleanFavorite)
            ) {
                return cleanCand
            }
            val cleanPrev = AddressDisplayFormatter.stripLeadingBareStatePrefix(previousLockedStreet)
                .takeIf { it.isNotBlank() }
            if (cleanPrev != null &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleanPrev) &&
                AddressDisplayFormatter.hasLeadingHouseNumber(cleanPrev) &&
                AddressDisplayFormatter.doStreetNamesMatch(cleanPrev, cleanFavorite)
            ) {
                return cleanPrev
            }
            return cleanFavorite
        }

        internal data class AutoLockoutPassMovementRecord(
            val lat: Double,
            val lng: Double,
            val odometerMeters: Double,
            val recordedAtMs: Long,
            val band: RadarBand = RadarBand.UNKNOWN,
            val frequencyMhz: Int? = null
        )

        internal fun autoLockoutMovementSignatureKey(
            band: RadarBand,
            frequencyMhz: Int?,
            frequencyGhz: Double?
        ): String {
            val effectiveMhz = frequencyMhz ?: com.example.state.Bogey.normalizeGhzToMhz(frequencyGhz)
            val freqBucket = effectiveMhz?.let { (it / 20) * 20 } ?: 0
            return "${band.name}:$freqBucket"
        }

        /**
         * Pure-JVM lookup matching a prior auto-lockout movement anchor by exact [band] and
         * `+-freqToleranceMhz` (default `+-5 MHz`) via [com.example.uniden.RadarSignalIntelligence.frequenciesMatchMhz],
         * avoiding fixed integer-bucket boundary splits (e.g. `24,144` vs. `24,145 MHz`).
         */
        internal fun findMatchingAutoLockoutMovementRecord(
            records: Map<String, AutoLockoutPassMovementRecord>,
            band: RadarBand,
            frequencyMhz: Int?,
            frequencyGhz: Double?,
            freqToleranceMhz: Int = LockoutEngine.DEFAULT_FREQ_TOLERANCE_MHZ
        ): Pair<String, AutoLockoutPassMovementRecord>? {
            val effectiveMhz = frequencyMhz ?: com.example.state.Bogey.normalizeGhzToMhz(frequencyGhz)
            val bandPrefix = "${band.name}:"
            var bestKey: String? = null
            var bestRecord: AutoLockoutPassMovementRecord? = null
            var bestFreqDelta = Int.MAX_VALUE
            var bestRecordedAtMs = Long.MIN_VALUE
            for ((key, record) in records) {
                val recordBandMatches = when {
                    record.band != RadarBand.UNKNOWN -> record.band == band
                    else -> key.startsWith(bandPrefix)
                }
                if (!recordBandMatches) continue
                val prevFreqMhz = record.frequencyMhz
                    ?: key.removePrefix(bandPrefix).toIntOrNull()?.takeIf { it > 0 }
                val freqMatches = when {
                    prevFreqMhz != null && effectiveMhz != null ->
                        com.example.uniden.RadarSignalIntelligence.frequenciesMatchMhz(
                            prevFreqMhz,
                            effectiveMhz,
                            freqToleranceMhz
                        )
                    prevFreqMhz == null && effectiveMhz == null -> true
                    else -> false
                }
                if (!freqMatches) continue
                val delta = if (prevFreqMhz != null && effectiveMhz != null) {
                    abs(prevFreqMhz - effectiveMhz)
                } else {
                    0
                }
                if (bestRecord == null ||
                    delta < bestFreqDelta ||
                    (delta == bestFreqDelta && record.recordedAtMs > bestRecordedAtMs)
                ) {
                    bestKey = key
                    bestRecord = record
                    bestFreqDelta = delta
                    bestRecordedAtMs = record.recordedAtMs
                }
            }
            return if (bestKey != null && bestRecord != null) bestKey to bestRecord else null
        }

        /**
         * Pure-JVM guard ensuring repeated mid-pass ticks within [minPassGapMs] (`120,000 ms`)
         * cannot overwrite the stored movement anchor unless a rule was just learned or no prior
         * anchor exists yet.
         */
        internal fun shouldUpdateAutoLockoutMovementAnchor(
            previousPass: AutoLockoutPassMovementRecord?,
            learnedRulePresent: Boolean,
            nowPassMs: Long,
            minPassGapMs: Long = 120_000L
        ): Boolean {
            if (previousPass == null) return true
            if (learnedRulePresent) return true
            return (nowPassMs - previousPass.recordedAtMs) >= minPassGapMs
        }

        /**
         * Pure-JVM odometer step guard unconditionally requiring `speedMph >= 5.0 mph` (`&&`,
         * never `||`) so stationary/sub-5 mph GPS wander can never accumulate odometer travel.
         */
        internal fun shouldAccumulateAutoLockoutOdometerStep(
            speedMph: Double,
            stepMeters: Double
        ): Boolean {
            return speedMph.isFinite() &&
                speedMph >= AUTO_LOCKOUT_MIN_MOVEMENT_SPEED_MPH &&
                stepMeters.isFinite() &&
                stepMeters >= AUTO_LOCKOUT_ODOMETER_MIN_STEP_METERS &&
                stepMeters <= AUTO_LOCKOUT_ODOMETER_MAX_STEP_METERS
        }

        /**
         * Requires genuine vehicle movement before recording an auto-lockout candidate pass:
         * - Unconditionally requires `>= 5 mph` (`&&`, never `||`) so stationary/sub-5 mph alerts
         *   never seed pass 1 or accumulate to 3 passes and trigger `BTreqMMEM`.
         * - Subsequent passes on the same signature also require `>= 50 m` of vehicle displacement
         *   or odometer travel since the previous candidate pass on that signature.
         */
        internal fun hasGenuineVehicleMovementForAutoLockout(
            encounterLat: Double,
            encounterLng: Double,
            encounterSpeedMph: Double,
            encounterTravelDistanceMeters: Double,
            currentSpeedMph: Double,
            currentOdometerMeters: Double,
            previousPass: AutoLockoutPassMovementRecord?
        ): Boolean {
            val peakSpeedMph = maxOf(
                encounterSpeedMph.takeIf { it.isFinite() } ?: 0.0,
                currentSpeedMph.takeIf { it.isFinite() } ?: 0.0
            )
            if (peakSpeedMph < AUTO_LOCKOUT_MIN_MOVEMENT_SPEED_MPH) return false

            val safeEncounterTravel = encounterTravelDistanceMeters
                .takeIf { it.isFinite() && it >= 0.0 } ?: 0.0

            if (previousPass == null) return true

            val odometerDeltaMeters = (currentOdometerMeters - previousPass.odometerMeters)
                .takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val directDisplacementMeters = if (
                encounterLat.isFinite() && encounterLng.isFinite() &&
                previousPass.lat.isFinite() && previousPass.lng.isFinite() &&
                !(encounterLat == 0.0 && encounterLng == 0.0) &&
                !(previousPass.lat == 0.0 && previousPass.lng == 0.0)
            ) {
                AheadFilter.haversineMeters(
                    LatLngPoint(previousPass.lat, previousPass.lng),
                    LatLngPoint(encounterLat, encounterLng)
                )
            } else {
                0.0
            }
            val movementSinceLastPassMeters = maxOf(
                odometerDeltaMeters,
                directDisplacementMeters,
                safeEncounterTravel
            )
            return peakSpeedMph >= AUTO_LOCKOUT_MIN_MOVEMENT_SPEED_MPH &&
                movementSinceLastPassMeters >= AUTO_LOCKOUT_MIN_DISPLACEMENT_METERS
        }

        internal fun shouldForwardUrbanGnssToNavigator(location: Location): Boolean {
            if (!location.latitude.isFinite() || !location.longitude.isFinite()) return false
            if (location.latitude == 0.0 && location.longitude == 0.0) return false
            if (location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0) return false
            if (!location.hasAccuracy()) return true
            val acc = location.accuracy
            return acc.isFinite() && acc > 0f && acc <= URBAN_NAV_MAX_ACCURACY_METERS
        }

        internal fun isAccurateEnoughForBreadcrumbRecording(location: Location): Boolean {
            if (!location.hasAccuracy()) return true
            val acc = location.accuracy
            return acc.isFinite() && acc > 0f && acc <= BREADCRUMB_MAX_ACCURACY_METERS
        }

        internal fun isSolidGpsFixForParkedPin(location: Location?): Boolean {
            if (location == null) return false
            if (location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING) return false
            if (!location.latitude.isFinite() || !location.longitude.isFinite()) return false
            if (location.latitude == 0.0 && location.longitude == 0.0) return false
            if (location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0) return false
            if (!location.hasAccuracy()) return false
            val acc = location.accuracy
            return acc.isFinite() && acc > 0f && acc <= PARKED_PIN_SOLID_GPS_MAX_ACCURACY_METERS
        }

        internal fun isPinAtHomeGarage(
            pinLat: Double,
            pinLon: Double,
            favorites: List<FavoriteDestination>,
            savedGpsLossZones: List<GpsLossZone>,
            matchedGarageZone: GpsLossZone? = null
        ): Boolean {
            val homeFav = favorites.firstOrNull { it.slotType == FavoriteSlotType.HOME } ?: return false
            val pinPt = LatLngPoint(pinLat, pinLon)
            val homeDestPt = LatLngPoint(homeFav.destination.lat, homeFav.destination.lng)
            if (AheadFilter.haversineMeters(pinPt, homeDestPt) <= HOME_GARAGE_PROXIMITY_METERS) {
                return true
            }
            val homeEntrancePt = if (homeFav.hasEntrancePin) {
                LatLngPoint(homeFav.entranceLat!!, homeFav.entranceLon!!)
            } else {
                null
            }
            if (homeEntrancePt != null &&
                AheadFilter.haversineMeters(pinPt, homeEntrancePt) <= HOME_GARAGE_PROXIMITY_METERS
            ) {
                return true
            }
            val candidateZones = buildList {
                matchedGarageZone?.let { add(it) }
                savedGpsLossZones.forEach { if (it.enabled) add(it) }
            }
            return candidateZones.any { zone ->
                val zonePt = LatLngPoint(zone.entryLat, zone.entryLng)
                val zoneNearHome = AheadFilter.haversineMeters(zonePt, homeDestPt) <= HOME_GARAGE_PROXIMITY_METERS ||
                    (homeEntrancePt != null &&
                        AheadFilter.haversineMeters(zonePt, homeEntrancePt) <= HOME_GARAGE_PROXIMITY_METERS)
                if (!zoneNearHome) return@any false
                val matchRadius = maxOf(zone.radiusMeters, HOME_GARAGE_PROXIMITY_METERS)
                AheadFilter.haversineMeters(pinPt, zonePt) <= matchRadius
            }
        }

        /**
         * Resolves the best per-vehicle [ParkedVehiclePin] when an active vehicle session ends:
         * - When parked inside a GPS dead zone or saved garage zone (`inDeadZone == true`),
         *   preserves the actual parked spot inside the garage by prioritizing a valid finite
         *   indoor DR / `currentLocation` pose within `<= 400.0 m` of the garage/entry reference
         *   point, falling back to `solidLoc` -> `matchingEntranceFavorite` -> `matchedGarageZone`.
         * - Otherwise uses the last solid GPS fix (`<= 25m`), falling back to a matching Favorite
         *   Entrance Pin if no solid fix was captured.
         */
        internal fun resolveParkedVehiclePinCandidate(
            vehicleId: String,
            lastSolidGpsLocation: Location?,
            currentLocation: Location?,
            entryBearingDeg: Float?,
            isInGpsDeadZoneOrGarage: Boolean,
            matchedGarageZone: GpsLossZone?,
            favorites: List<FavoriteDestination>,
            savedGpsLossZones: List<GpsLossZone>,
            nowMs: Long = System.currentTimeMillis(),
            parkedAltitudeMeters: Double? = null
        ): ParkedVehiclePin? {
            val cleanVehicleId = vehicleId.trim()
            if (cleanVehicleId.isEmpty()) return null

            val solidLoc = lastSolidGpsLocation?.takeIf { isSolidGpsFixForParkedPin(it) }
            val validCurrentPose = currentLocation?.takeIf {
                it.latitude.isFinite() && it.longitude.isFinite() &&
                    it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 &&
                    !(it.latitude == 0.0 && it.longitude == 0.0)
            }
            val fallbackCurrentPt = validCurrentPose
                ?.takeIf { it.provider != TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING }
                ?.let { LatLngPoint(it.latitude, it.longitude) }
            val currentPosePt = validCurrentPose?.let { LatLngPoint(it.latitude, it.longitude) }
            val refPt = solidLoc?.let { LatLngPoint(it.latitude, it.longitude) }
                ?: matchedGarageZone?.let { LatLngPoint(it.entryLat, it.entryLng) }
                ?: fallbackCurrentPt
                ?: currentPosePt

            val matchingEntranceFavorite = if (refPt != null) {
                favorites
                    .filter { it.hasEntrancePin }
                    .minByOrNull { fav ->
                        minOf(
                            AheadFilter.haversineMeters(refPt, LatLngPoint(fav.entranceLat!!, fav.entranceLon!!)),
                            AheadFilter.haversineMeters(refPt, LatLngPoint(fav.destination.lat, fav.destination.lng))
                        )
                    }
                    ?.takeIf { fav ->
                        minOf(
                            AheadFilter.haversineMeters(refPt, LatLngPoint(fav.entranceLat!!, fav.entranceLon!!)),
                            AheadFilter.haversineMeters(refPt, LatLngPoint(fav.destination.lat, fav.destination.lng))
                        ) <= FAVORITE_ENTRANCE_MATCH_RADIUS_METERS
                    }
            } else {
                null
            }

            val inDeadZone = isInGpsDeadZoneOrGarage || matchedGarageZone != null
            val indoorPoseAnchor = refPt
                ?: matchingEntranceFavorite?.let { LatLngPoint(it.entranceLat!!, it.entranceLon!!) }
            val indoorParkedPosePt = if (inDeadZone && currentPosePt != null && indoorPoseAnchor != null) {
                val distToAnchor = AheadFilter.haversineMeters(currentPosePt, indoorPoseAnchor)
                if (distToAnchor.isFinite() && distToAnchor <= PARKED_PIN_INDOOR_POSE_MAX_DISTANCE_METERS) {
                    currentPosePt
                } else {
                    null
                }
            } else {
                null
            }
            val resolvedCoords: Pair<Double, Double>? = if (inDeadZone) {
                when {
                    indoorParkedPosePt != null ->
                        indoorParkedPosePt.lat to indoorParkedPosePt.lng
                    solidLoc != null ->
                        solidLoc.latitude to solidLoc.longitude
                    matchingEntranceFavorite != null ->
                        matchingEntranceFavorite.entranceLat!! to matchingEntranceFavorite.entranceLon!!
                    matchedGarageZone != null ->
                        matchedGarageZone.entryLat to matchedGarageZone.entryLng
                    else -> null
                }
            } else {
                when {
                    solidLoc != null ->
                        solidLoc.latitude to solidLoc.longitude
                    matchingEntranceFavorite != null ->
                        matchingEntranceFavorite.entranceLat!! to matchingEntranceFavorite.entranceLon!!
                    else -> null
                }
            }

            val (pinLat, pinLon) = resolvedCoords ?: return null
            val atHomeGarage = isPinAtHomeGarage(
                pinLat = pinLat,
                pinLon = pinLon,
                favorites = favorites,
                savedGpsLossZones = savedGpsLossZones,
                matchedGarageZone = matchedGarageZone
            )
            val isNoGpsSpot = inDeadZone || solidLoc == null
            val resolvedAltitudeMeters = parkedAltitudeMeters?.takeIf { it.isFinite() }
                ?: solidLoc?.takeIf { it.hasAltitude() && it.altitude.isFinite() }?.altitude
            return ParkedVehiclePin(
                vehicleId = cleanVehicleId,
                lat = pinLat,
                lon = pinLon,
                entryBearingDeg = entryBearingDeg?.takeIf { it.isFinite() },
                savedAtMs = nowMs,
                isAtHomeGarage = atHomeGarage,
                altitudeMeters = resolvedAltitudeMeters,
                isNoGpsParkingSpot = isNoGpsSpot
            ).normalized().takeIf { it.isValid() }
        }

        /**
         * Suppresses raw cold-start geoid altitude spikes (e.g., -38 ft) while in Cold-Start
         * Parked-Pin Mode or until GPS horizontal accuracy settles strictly below
         * [ALTITUDE_LOCK_ACCURACY_METERS] (15m), returning null so the HUD displays "ALT --" until locked.
         */
        internal fun resolveLockedAltitudeFeet(
            hasAltitude: Boolean,
            altitudeMeters: Double,
            hasAccuracy: Boolean,
            accuracyMeters: Float,
            hasEverLocked: Boolean,
            previousAltitudeFeet: Int?,
            suppressForColdStart: Boolean = false
        ): Pair<Int?, Boolean> {
            if (suppressForColdStart) {
                return null to false
            }
            val isAccurateLock = hasAccuracy &&
                accuracyMeters.isFinite() &&
                accuracyMeters > 0f &&
                accuracyMeters < ALTITUDE_LOCK_ACCURACY_METERS

            if (!isAccurateLock) {
                return if (!hasEverLocked) {
                    null to false
                } else {
                    // Preserve last locked altitude if accuracy briefly drifts, unless it was negative
                    val safePrev = previousAltitudeFeet?.takeIf { it >= 0 }
                    safePrev to true
                }
            }

            if (!hasAltitude || !altitudeMeters.isFinite()) {
                return previousAltitudeFeet to true
            }
            val feet = (altitudeMeters * 3.2808399).roundToInt()
            return feet to true
        }

        fun isCarConnectionProviderAvailable(context: Context): Boolean {
            return runCatching {
                context.packageManager.resolveContentProvider("androidx.car.app.connection", 0) != null
            }.getOrDefault(false)
        }

        fun start(context: Context): Boolean {
            RadarAppState.markServiceUserStopped(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                !hasAnyForegroundPermission(context)
            ) {
                RadarAppState.appendLog(
                    "SERVICE",
                    "Waiting for Location or Bluetooth permission before starting Foreground Service",
                    isWarning = true
                )
                return false
            }
            val intent = Intent(context, RadarForegroundService::class.java).apply {
                action = ACTION_START
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.onFailure { err ->
                RadarAppState.appendLog(
                    "SERVICE",
                    "Deferred foreground service start: ${err.javaClass.simpleName}",
                    isWarning = true
                )
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            RadarAppState.markServiceUserStopped(true)
            val intent = Intent(context, RadarForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }

        const val THREAT_SEGMENT_CLUSTER_ENVELOPE_DEG: Double = 0.006

        /**
         * Pure-JVM 64-bit threat-segment invalidation signature (`C2-AUD-16`) combining
         * [RouteProjectionCache.computeRouteSignature] (start, end, and interior quartiles with
         * full latitude and longitude), ahead SABRE alerts, traffic incidents including
         * `isCritical` severity flips, and heatmap clusters (`(threatScore * 10.0).toInt()` plus
         * quantized `(centerLat, centerLng)`) within the active route's `+-0.006 deg` envelope.
         */
        fun computeThreatSegmentsSignaturePure(
            routePoints: List<LatLngPoint>,
            aheadAlerts: List<RoadAlert> = emptyList(),
            incidents: List<com.example.state.TrafficIncident> = emptyList(),
            clusters: List<HeatMapCluster> = emptyList()
        ): Long {
            var sig: Long = RouteProjectionCache.computeRouteSignature(routePoints)
            for (idx in aheadAlerts.indices) {
                val a = aheadAlerts[idx]
                val qLat = if (a.lat.isFinite()) (a.lat * 10_000.0).roundToInt() else 0
                val qLng = if (a.lng.isFinite()) (a.lng * 10_000.0).roundToInt() else 0
                sig = 31L * sig + a.id.hashCode().toLong()
                sig = 31L * sig + a.type.ordinal.toLong()
                sig = 31L * sig + qLat.toLong()
                sig = 31L * sig + qLng.toLong()
            }
            for (idx in incidents.indices) {
                val i = incidents[idx]
                val qLat = if (i.lat.isFinite()) (i.lat * 10_000.0).roundToInt() else 0
                val qLng = if (i.lng.isFinite()) (i.lng * 10_000.0).roundToInt() else 0
                sig = 31L * sig + i.id.hashCode().toLong()
                sig = 31L * sig + i.category.ordinal.toLong()
                sig = 31L * sig + (if (i.isCritical) 1L else 0L)
                sig = 31L * sig + qLat.toLong()
                sig = 31L * sig + qLng.toLong()
            }
            if (routePoints.isNotEmpty() && clusters.isNotEmpty()) {
                var minLat = Double.POSITIVE_INFINITY
                var maxLat = Double.NEGATIVE_INFINITY
                var minLng = Double.POSITIVE_INFINITY
                var maxLng = Double.NEGATIVE_INFINITY
                for (idx in routePoints.indices) {
                    val pt = routePoints[idx]
                    if (!pt.lat.isFinite() || !pt.lng.isFinite()) continue
                    if (pt.lat < minLat) minLat = pt.lat
                    if (pt.lat > maxLat) maxLat = pt.lat
                    if (pt.lng < minLng) minLng = pt.lng
                    if (pt.lng > maxLng) maxLng = pt.lng
                }
                if (minLat <= maxLat && minLng <= maxLng) {
                    val envMinLat = minLat - THREAT_SEGMENT_CLUSTER_ENVELOPE_DEG
                    val envMaxLat = maxLat + THREAT_SEGMENT_CLUSTER_ENVELOPE_DEG
                    val envMinLng = minLng - THREAT_SEGMENT_CLUSTER_ENVELOPE_DEG
                    val envMaxLng = maxLng + THREAT_SEGMENT_CLUSTER_ENVELOPE_DEG
                    for (idx in clusters.indices) {
                        val c = clusters[idx]
                        if (!c.centerLat.isFinite() || !c.centerLng.isFinite()) continue
                        if (c.centerLat < envMinLat || c.centerLat > envMaxLat ||
                            c.centerLng < envMinLng || c.centerLng > envMaxLng
                        ) {
                            continue
                        }
                        val scoreDeci = if (c.threatScore.isFinite()) (c.threatScore * 10.0).toInt() else 0
                        sig = 31L * sig + c.id.hashCode().toLong()
                        sig = 31L * sig + c.encounterCount.toLong()
                        sig = 31L * sig + c.dominantBand.ordinal.toLong()
                        sig = 31L * sig + scoreDeci.toLong()
                        sig = 31L * sig + (c.centerLat * 10_000.0).roundToInt().toLong()
                        sig = 31L * sig + (c.centerLng * 10_000.0).roundToInt().toLong()
                    }
                }
            }
            return sig
        }

        internal fun computeThreatSegmentsSignature(
            routePoints: List<LatLngPoint>,
            aheadAlerts: List<RoadAlert>,
            incidents: List<com.example.state.TrafficIncident>,
            clusters: List<HeatMapCluster>
        ): Long = computeThreatSegmentsSignaturePure(
            routePoints = routePoints,
            aheadAlerts = aheadAlerts,
            incidents = incidents,
            clusters = clusters
        )

        const val CAR_HARDWARE_LOCATION_PROVIDER: String = "car_hardware"
        const val CAR_LOC_EXCLUSIVE_FRESHNESS_MS: Long = 2_000L
        const val CAR_HARDWARE_LOCATION_STALE_MS: Long = CAR_LOC_EXCLUSIVE_FRESHNESS_MS
        const val CAR_HARDWARE_LOCATION_MAX_ACCURACY_METERS: Float = 25f
        const val CAR_LOC_DEFAULT_ACCURACY_METERS: Float =
            TunnelDeadReckoningEngine.CAR_LOC_DEFAULT_NORMALIZED_ACCURACY_METERS

        /**
         * Pure-JVM helper normalizing missing or zero/non-positive `CAR_LOC` accuracy
         * (`!hasAccuracy || accuracy <= 0f`) to `12f` before Solid-Lock / `PIN_HOLD` and
         * single-source `CAR_LOC` arbitration evaluation.
         */
        internal fun normalizeCarLocAccuracyMeters(
            hasAccuracy: Boolean,
            accuracyMeters: Float?
        ): Float = TunnelDeadReckoningEngine.normalizeCarLocAccuracyMeters(
            hasAccuracy = hasAccuracy,
            accuracyMeters = accuracyMeters
        )

        /**
         * Pure-JVM helper deciding whether a stale garage/favorite street lock and its
         * cached `currentRoadName` must be cleared immediately on departure (`> 60.0 m`,
         * lock release, or `> 8.0 mph` onto a confirmed different cross-street).
         */
        internal fun shouldClearStaleGarageStreetLock(
            previousLockedStreet: String?,
            nextIsLocked: Boolean,
            speedMph: Double,
            distanceFromAnchorMeters: Double? = null,
            candidateStreet: String? = null,
            clearDistanceMeters: Double = FAVORITE_STREET_LOCK_RADIUS_METERS,
            departureSpeedMph: Double = FAVORITE_STREET_LOCK_RELEASE_SPEED_MPH
        ): Boolean {
            val locked = previousLockedStreet?.takeIf { it.isNotBlank() } ?: return false
            if (!nextIsLocked) return true
            if (distanceFromAnchorMeters != null &&
                distanceFromAnchorMeters.isFinite() &&
                distanceFromAnchorMeters > clearDistanceMeters
            ) {
                return true
            }
            val candidate = candidateStreet?.takeIf { it.isNotBlank() }
            val isDifferentCrossStreet = candidate != null &&
                looksLikeStreetOrAddress(candidate) &&
                !AddressDisplayFormatter.doStreetNamesMatch(locked, candidate)
            return isDifferentCrossStreet && speedMph.isFinite() && speedMph > departureSpeedMph
        }

        /**
         * Pure-JVM check returning `true` when (`lat`, `lng`) is inside an enabled saved-garage
         * footprint (with exit hysteresis while already latched/muted) or experiencing detector/no-GPS
         * garage loss at `<= 15.0 mph` ([GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH]).
         */
        internal fun isPointInActiveSavedGarageFootprint(
            lat: Double?,
            lng: Double?,
            speedMph: Double,
            savedGarageZones: List<GpsLossZone>,
            isGarageMuteActive: Boolean = false,
            isDetectorGpsLostInGarageZone: Boolean = false,
            isNoGpsParkingZone: Boolean = false,
            hasExistingLock: Boolean = false
        ): Boolean {
            if (!speedMph.isFinite() || speedMph > GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH) {
                return false
            }
            if (isDetectorGpsLostInGarageZone || isNoGpsParkingZone) {
                return true
            }
            if (!isGarageMuteActive) {
                return false
            }
            if (lat == null || lng == null || !lat.isFinite() || !lng.isFinite() || savedGarageZones.isEmpty()) {
                return false
            }
            val currentPt = LatLngPoint(lat, lng)
            val hysteresisBuffer = if (isGarageMuteActive || isDetectorGpsLostInGarageZone || hasExistingLock) {
                GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS
            } else {
                0.0
            }
            return savedGarageZones.any { zone ->
                zone.enabled &&
                    zone.entryLat.isFinite() &&
                    zone.entryLng.isFinite() &&
                    zone.radiusMeters.isFinite() &&
                    zone.radiusMeters > 0.0 &&
                    AheadFilter.haversineMeters(
                        currentPt,
                        LatLngPoint(zone.entryLat, zone.entryLng)
                    ) <= zone.radiusMeters + hysteresisBuffer
            }
        }

        /**
         * Pure-JVM guard ensuring [shouldClearStaleGarageStreetLock] (with its 60 m / 8 mph
         * favorite-pin defaults) never evicts an active street latch while [favResolutionIsLocked]
         * is `true`, while inside an active saved-garage footprint at `<= 15.0 mph`, or while
         * active Garage Mute is latched. Once unlocked outdoors outside active garage holds,
         * delegates to [shouldClearStaleGarageStreetLock] so departing Home or a saved garage
         * cleanly evicts the stale street.
         */
        internal fun shouldEvictLatchedGarageOrFavoriteStreet(
            previousLockedStreet: String?,
            favResolutionIsLocked: Boolean,
            speedMph: Double,
            distanceFromAnchorMeters: Double? = null,
            candidateStreet: String? = null,
            isInSavedGarageFootprintAtGarageSpeed: Boolean = false,
            isGarageMuteActive: Boolean = false
        ): Boolean {
            val locked = previousLockedStreet?.takeIf { it.isNotBlank() } ?: return false
            if (favResolutionIsLocked || isInSavedGarageFootprintAtGarageSpeed || isGarageMuteActive) {
                return false
            }
            return shouldClearStaleGarageStreetLock(
                previousLockedStreet = locked,
                nextIsLocked = false,
                speedMph = speedMph,
                distanceFromAnchorMeters = distanceFromAnchorMeters,
                candidateStreet = candidateStreet
            )
        }

        /**
         * Pure-JVM Cold-Start Solid-Lock Exit Gate decision helper.
         *
         * Preserves an active garage/favorite street lock when handing over from Cold-Start
         * `PIN_HOLD` to live GPS while still stationary or creeping (`<= 8.0 mph` and within
         * `<= 60.0 m` of the pin/Entrance Pin or inside an active Garage Mute Zone). Clears the
         * lock only once the vehicle has actually departed (`departureDistanceFromPinMeters > 60.0 m`
         * or `departureSpeedMph > 8.0 mph`).
         */
        internal fun shouldClearGarageLockOnColdStartExit(
            previousLockedStreet: String?,
            departureSpeedMph: Double,
            departureDistanceFromPinMeters: Double?,
            isGarageMuteActive: Boolean = false,
            clearDistanceMeters: Double = FAVORITE_STREET_LOCK_RADIUS_METERS,
            departureSpeedThresholdMph: Double = FAVORITE_STREET_LOCK_RELEASE_SPEED_MPH
        ): Boolean {
            val locked = previousLockedStreet?.takeIf { it.isNotBlank() } ?: return false
            val departedByDistance = departureDistanceFromPinMeters != null &&
                departureDistanceFromPinMeters.isFinite() &&
                departureDistanceFromPinMeters > clearDistanceMeters
            val departedBySpeed = departureSpeedMph.isFinite() &&
                departureSpeedMph > departureSpeedThresholdMph
            val stillWithinPinRadius = departureDistanceFromPinMeters != null &&
                departureDistanceFromPinMeters.isFinite() &&
                departureDistanceFromPinMeters <= clearDistanceMeters
            val stillAnchored = (stillWithinPinRadius || isGarageMuteActive) &&
                !departedByDistance &&
                !departedBySpeed
            return shouldClearStaleGarageStreetLock(
                previousLockedStreet = locked,
                nextIsLocked = stillAnchored,
                speedMph = departureSpeedMph,
                distanceFromAnchorMeters = departureDistanceFromPinMeters,
                clearDistanceMeters = clearDistanceMeters,
                departureSpeedMph = departureSpeedThresholdMph
            )
        }

        /**
         * Pure-JVM Cold-Start `PIN_HOLD` driveway creep gate (Issue #3):
         * Holds cold-start `PIN_HOLD` while stationary/creeping (`<= 5.0 mph`) inside the
         * Home/Work/Saved pin radius (`<= 65.0 m`), preventing 10 Hz `CAR_LOC` (`acc=1m`)
         * fixes at `2 mph` in the driveway from exiting `PIN_HOLD` into parallel-street
         * reverse-geocoding (`Prospect St`) until moving `> 5.0 mph` or clearing the pin radius.
         */
        internal fun shouldHoldColdStartPinDuringDrivewayCreep(
            speedMph: Double,
            distanceFromPinMeters: Double?,
            isNoGpsGarageExitDr: Boolean = false,
            maxCreepSpeedMph: Double = COLD_START_PIN_HOLD_CREEP_MAX_SPEED_MPH,
            pinRadiusMeters: Double = COLD_START_PIN_HOLD_RADIUS_METERS
        ): Boolean {
            if (isNoGpsGarageExitDr) return false
            val safeSpeed = if (speedMph.isFinite() && speedMph >= 0.0) speedMph else 0.0
            if (safeSpeed > maxCreepSpeedMph) return false
            val dist = distanceFromPinMeters?.takeIf { it.isFinite() && it >= 0.0 } ?: return false
            return dist <= pinRadiusMeters
        }

        internal enum class RoadControlManualSyncDecision {
            IGNORE_ACTIVE_MANUAL,
            PREEMPT_AND_LAUNCH_MANUAL,
            LAUNCH
        }

        internal fun evaluateRoadControlManualSyncPreemption(
            isSyncing: Boolean,
            jobActive: Boolean,
            jobIsManual: Boolean
        ): RoadControlManualSyncDecision = when {
            jobActive && jobIsManual -> RoadControlManualSyncDecision.IGNORE_ACTIVE_MANUAL
            jobActive && !jobIsManual -> RoadControlManualSyncDecision.PREEMPT_AND_LAUNCH_MANUAL
            else -> RoadControlManualSyncDecision.LAUNCH
        }

        internal fun applyOpportunisticRoadControlOutcome(
            previousState: RoadControlCacheSyncState,
            success: Boolean,
            providerName: String?,
            effectiveNodes: List<ExternalRoadControlNode>,
            nowMs: Long,
            redactSecrets: (String) -> String = { it }
        ): RoadControlCacheSyncState {
            if (!success || effectiveNodes.isEmpty()) return previousState
            return buildRoadControlSyncStateFromResult(
                previous = previousState,
                success = true,
                providerName = providerName,
                errorMessage = null,
                effectiveNodes = effectiveNodes,
                nowMs = nowMs,
                redactSecrets = redactSecrets
            )
        }

        /**
         * Returns true when a `CAR_LOC` sample meets the horizontal accuracy gate (`<= 25 m`) or
         * omits horizontal accuracy metadata.
         */
        internal fun isCarLocValidAccuracy(
            hasAccuracy: Boolean,
            accuracyMeters: Float
        ): Boolean {
            if (!hasAccuracy) return true
            return accuracyMeters.isFinite() &&
                accuracyMeters >= 0f &&
                accuracyMeters <= CAR_HARDWARE_LOCATION_MAX_ACCURACY_METERS
        }

        /**
         * Pure JVM-testable single-source `CAR_LOC` arbitration gate: suppresses concurrent Phone
         * GNSS emissions while `CAR_LOC` has delivered a valid (`accuracy <= 25 m`, with missing
         * or `<= 0f` accuracy normalized to `12f`) fix within [freshnessWindowMs] (`2,000 ms`),
         * and falls back immediately to hot-standby Phone GNSS if `CAR_LOC` is absent, reset
         * (`<= 0L`), stale (`> 2,000 ms`), or degraded (`> 25 m`).
         */
        internal fun shouldSuppressPhoneGnssForActiveCarLoc(
            lastHealthyCarLocAtMs: Long,
            nowMs: Long,
            carLocAccuracyMeters: Float? = null,
            carLocHasAccuracy: Boolean = carLocAccuracyMeters != null,
            freshnessWindowMs: Long = CAR_LOC_EXCLUSIVE_FRESHNESS_MS
        ): Boolean {
            if (lastHealthyCarLocAtMs <= 0L) return false
            val ageMs = nowMs - lastHealthyCarLocAtMs
            if (ageMs < 0L || ageMs > freshnessWindowMs) return false
            if (carLocHasAccuracy && carLocAccuracyMeters != null && !carLocAccuracyMeters.isFinite()) {
                return false
            }
            val normalizedAcc = normalizeCarLocAccuracyMeters(
                hasAccuracy = carLocHasAccuracy,
                accuracyMeters = carLocAccuracyMeters
            )
            return isCarLocValidAccuracy(hasAccuracy = true, accuracyMeters = normalizedAcc)
        }

        internal fun isStandaloneLockoutSuppressedByBleState(
            connState: UnidenConnectionState,
            sessionMode: com.example.state.DetectorSessionMode,
            wasDetectorConnectedThisSession: Boolean,
            adapterState: com.example.uniden.DetectorAdapterState,
            preferredR8Address: String,
            lastPairedBleUuid: String,
            pairedDevices: List<com.example.state.PairedBtDevice>
        ): Boolean {
            return connState is UnidenConnectionState.Connected ||
                connState is UnidenConnectionState.Connecting ||
                connState is UnidenConnectionState.Scanning ||
                connState is UnidenConnectionState.Error ||
                sessionMode != com.example.state.DetectorSessionMode.STANDALONE_GPS ||
                wasDetectorConnectedThisSession ||
                adapterState != com.example.uniden.DetectorAdapterState.DISCONNECTED ||
                preferredR8Address.isNotBlank() ||
                lastPairedBleUuid.isNotBlank() ||
                pairedDevices.any {
                    it.likelyUnidenR8 ||
                        com.example.uniden.DetectorBleUuidRegistry.matchesAnyRegisteredDetector(it.name, emptyList())
                }
        }

        /**
         * Pure-JVM evaluator for Build 108 Bug A (`isDetectorGpsLost`):
         * Returns `true` ONLY when a connected GPS-capable radar detector explicitly reports
         * `GPS:LOST` (`detectorGpsLocked == false`) AND arbitrated vehicle speed fits the
         * Garage Mode speed window (`<= 15.0 mph` for initial entry, or `<= 17.0 mph` while
         * already latched; `null` speed is permitted for indoor cold starts).
         */
        fun isDetectorGpsLostForGarageMode(
            isDetectorConnected: Boolean,
            supportsDetectorGps: Boolean,
            detectorGpsLocked: Boolean?,
            vehicleSpeedMph: Double?,
            isAlreadyLatched: Boolean = false,
            entryMaxSpeedMph: Double = GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH,
            latchedMaxSpeedMph: Double = GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_SPEED_MPH,
            detectorGpsLostDurationMs: Long? = null,
            minArmDurationMs: Long = GpsSignalLossMonitor.DETECTOR_GPS_LOST_GARAGE_ARM_MIN_DURATION_MS
        ): Boolean {
            if (!isDetectorConnected || !supportsDetectorGps) return false
            if (detectorGpsLocked != false) return false
            if (!isAlreadyLatched &&
                detectorGpsLostDurationMs != null &&
                detectorGpsLostDurationMs < minArmDurationMs.coerceAtLeast(0L)
            ) {
                return false
            }
            if (vehicleSpeedMph == null) return true
            if (!vehicleSpeedMph.isFinite() || vehicleSpeedMph < 0.0) return false
            val maxAllowedSpeedMph = if (isAlreadyLatched) {
                maxOf(entryMaxSpeedMph, latchedMaxSpeedMph)
            } else {
                entryMaxSpeedMph
            }
            return vehicleSpeedMph <= maxAllowedSpeedMph
        }

        /**
         * Pure-JVM transition guard for `handleGpsLossStateTransition` (Build 108 Bug A):
         * Prevents `hasLivePhoneGnssFix` or moving-false-garage guard from clearing Garage Mode
         * while `isDetectorGpsLost == true` inside a matching Saved Garage Zone.
         */
        internal fun resolveEffectiveGpsLossTransitionState(
            nextState: com.example.state.GpsLossMuteState,
            isNextGeofenceGarage: Boolean,
            isNextSavedGarage: Boolean,
            retainNextSavedZoneMute: Boolean,
            isSimulationIsolationActive: Boolean,
            hasLivePhoneGnssFix: Boolean,
            movingFalseGarageGuarded: Boolean,
            isDetectorGpsLost: Boolean = false,
            isDetectorGpsLostInMatchingGarageZone: Boolean = false,
            hasPerSourceSolidLockRelease: Boolean = false
        ): com.example.state.GpsLossMuteState {
            if (hasPerSourceSolidLockRelease) {
                return com.example.state.GpsLossMuteState()
            }
            val holdForDetectorGarage = isDetectorGpsLost && isDetectorGpsLostInMatchingGarageZone
            return when {
                isNextGeofenceGarage && !retainNextSavedZoneMute && !holdForDetectorGarage ->
                    com.example.state.GpsLossMuteState()
                isNextSavedGarage && !nextState.isGpsLost && !holdForDetectorGarage ->
                    com.example.state.GpsLossMuteState()
                !isSimulationIsolationActive &&
                    !retainNextSavedZoneMute &&
                    !holdForDetectorGarage &&
                    (nextState.shouldPromptSaveZone || (nextState.isGpsLost && !nextState.isMutedForGpsLoss)) &&
                    (hasLivePhoneGnssFix || movingFalseGarageGuarded) ->
                    com.example.state.GpsLossMuteState()
                else -> nextState
            }
        }

        /**
         * Pure-JVM moving-speed (`>= 5.0 mph`) city parallel-street / cross-street blip guard
         * (Build 111): prevents single-tick cross-street intersection blips (e.g., `Soundview Ave`
         * while driving straight down `Prospect Street` at `19 mph`) or parallel-street snaps
         * during straight travel from hijacking the committed street pill, while allowing
         * immediate handoff from `"Unknown"`, real turns (`> 45°`), active-route step matches,
         * or TBT step advances.
         */
        internal fun shouldRejectMovingCityParallelStreetBlip(
            speedMph: Double,
            currentCommittedStreet: String?,
            candidateStreet: String?,
            activeRouteStepRoad: String?,
            headingDeltaFromCommittedDeg: Double?,
            stepIndexAdvanced: Boolean,
            consecutiveCandidateTicks: Int,
            minCitySpeedMph: Double = AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH,
            straightHeadingToleranceDeg: Double = 35.0,
            turnBypassMinDeg: Double = AddressDisplayFormatter.CROSS_STREET_TURN_BYPASS_MIN_DEG,
            requiredConsecutiveTicks: Int = 2
        ): Boolean {
            if (!speedMph.isFinite() || speedMph < minCitySpeedMph) return false
            val committed = currentCommittedStreet?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            } ?: return false
            val candidate = candidateStreet?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            } ?: return false
            if (AddressDisplayFormatter.doStreetNamesMatch(committed, candidate)) return false
            if (stepIndexAdvanced) return false

            val cleanRouteRoad = activeRouteStepRoad?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
            if (cleanRouteRoad != null &&
                AddressDisplayFormatter.doStreetNamesMatch(candidate, cleanRouteRoad)
            ) {
                return false
            }

            val validHeadingDelta = headingDeltaFromCommittedDeg?.takeIf { it.isFinite() && it >= 0.0 }
            if (validHeadingDelta != null && validHeadingDelta >= turnBypassMinDeg) {
                return false
            }

            val safeRequiredTicks = requiredConsecutiveTicks.coerceAtLeast(1)
            val isStraightHeading = validHeadingDelta == null || validHeadingDelta <= straightHeadingToleranceDeg
            if (cleanRouteRoad != null &&
                isStraightHeading &&
                !AddressDisplayFormatter.doStreetNamesMatch(candidate, cleanRouteRoad)
            ) {
                return true
            }

            return consecutiveCandidateTicks < safeRequiredTicks
        }

        data class StaleGarageStreetEvictionResult(
            val shouldEvictCurrentRoad: Boolean,
            val replacementRoadName: String?
        )

        /**
         * Pure-JVM eviction helper for Build 108 Bug D (`clearStaleGarageLockedStreet`):
         * Removes the `!activeNavigationState.isActive` gate so leaving a garage into Active Nav
         * immediately evicts a stale garage-locked street (e.g. `"Guernsey Ave"`), either clearing
         * `currentRoadName` to `null` or re-seeding from a distinct non-locality active route step.
         */
        internal fun resolveStaleGarageStreetEviction(
            staleLockedStreet: String?,
            currentRoadName: String?,
            isActiveNav: Boolean,
            activeRouteStepRoadName: String? = null,
            knownCity: String? = null
        ): StaleGarageStreetEvictionResult {
            val stale = staleLockedStreet?.trim()?.takeIf { it.isNotEmpty() }
                ?: return StaleGarageStreetEvictionResult(
                    shouldEvictCurrentRoad = false,
                    replacementRoadName = currentRoadName
                )
            val current = currentRoadName?.trim()?.takeIf { it.isNotEmpty() }
                ?: return StaleGarageStreetEvictionResult(
                    shouldEvictCurrentRoad = false,
                    replacementRoadName = null
                )
            if (!AddressDisplayFormatter.doStreetNamesMatch(current, stale)) {
                return StaleGarageStreetEvictionResult(
                    shouldEvictCurrentRoad = false,
                    replacementRoadName = current
                )
            }
            val reseedCandidate = if (isActiveNav) {
                activeRouteStepRoadName
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.takeUnless { isBareLocalityOrCityName(it, knownCity) }
                    ?.takeUnless { AddressDisplayFormatter.doStreetNamesMatch(it, stale) }
            } else {
                null
            }
            return StaleGarageStreetEvictionResult(
                shouldEvictCurrentRoad = true,
                replacementRoadName = reseedCandidate
            )
        }

        /**
         * Pure-JVM helper for Build 108 Bug D breaking the circular cross-check in
         * `handleTomTomRoadLimitResolved`: resolves the active route's step/segment road strictly
         * from `routeStartLegStreet`, `navStepPreview.roadName`, or `activeStep.roadName` — never
         * from a self-looped `currentRoadName` / `activeNavigationState.currentRoad`.
         */
        internal fun resolveActiveRouteCrossCheckRoad(
            routeStartLegStreet: String?,
            isActiveNav: Boolean,
            navStepPreviewRoadName: String?,
            activeStepRoadName: String?,
            knownCity: String? = null,
            enteredLegRoadName: String? = null
        ): String? {
            val cleanStart = routeStartLegStreet?.trim()?.takeIf {
                it.isNotEmpty() && !isBareLocalityOrCityName(it, knownCity)
            }
            if (cleanStart != null) return cleanStart
            if (!isActiveNav) return null
            val cleanEnteredLeg = enteredLegRoadName?.trim()?.takeIf {
                it.isNotEmpty() &&
                    !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) &&
                    !isBareLocalityOrCityName(it, knownCity)
            }
            if (cleanEnteredLeg != null) return cleanEnteredLeg
            val previewRoad = navStepPreviewRoadName?.trim()?.takeIf {
                it.isNotEmpty() && !isBareLocalityOrCityName(it, knownCity)
            }
            if (previewRoad != null) return previewRoad
            return activeStepRoadName?.trim()?.takeIf {
                it.isNotEmpty() && !isBareLocalityOrCityName(it, knownCity)
            }
        }

        /**
         * Pure-JVM check returning `true` when [connectedIdentity] carries a whitelisted trusted
         * vehicle Bluetooth MAC address (untrusted audio/wearable BT links are stripped to `null`
         * by [VehicleProfileMonitor.resolveEffectiveConnectedIdentity]).
         */
        fun hasActiveTrustedVehicleBluetoothLink(
            connectedIdentity: com.example.state.VehicleIdentity?
        ): Boolean = !connectedIdentity?.bluetoothAddress.isNullOrBlank()

        /**
         * Pure-JVM check returning `true` ONLY when the active route previously had an Android Auto
         * session or a whitelisted trusted vehicle Bluetooth link ([hadVehicleTransportInRoute]) AND
         * BOTH Android Auto ([carSessionActive]) and trusted vehicle Bluetooth ([connectedIdentity])
         * are currently disconnected. Guarantees standalone phone routes and BT-only phone-HUD
         * drives are never treated as disconnected.
         */
        internal fun isPostVehicleSessionDisconnected(
            hadVehicleTransportInRoute: Boolean,
            carSessionActive: Boolean,
            connectedIdentity: VehicleIdentity?
        ): Boolean = hadVehicleTransportInRoute &&
            !carSessionActive &&
            !hasActiveTrustedVehicleBluetoothLink(connectedIdentity)

        /**
         * Pure-JVM gate returning `true` iff live navigation (not simulation) has remained in a
         * post-vehicle-disconnect state for at least [NavigatorHolder.POST_DISCONNECT_AUTO_END_TIMEOUT_MS]
         * (`180,000 ms` / 3 minutes) within [NavigatorHolder.POST_DISCONNECT_CAMPUS_RADIUS_METERS]
         * (`1,609.34 m` / 1 mile) of the active destination.
         */
        internal fun shouldAutoEndDisconnectedCampusGuidance(
            isDisconnectedAfterVehicleSession: Boolean,
            disconnectedSinceMs: Long?,
            nowMs: Long,
            distanceToDestinationMeters: Double?,
            isSimulationActive: Boolean = false
        ): Boolean = !isSimulationActive &&
            isDisconnectedAfterVehicleSession &&
            disconnectedSinceMs != null &&
            nowMs >= disconnectedSinceMs &&
            (nowMs - disconnectedSinceMs) >= NavigatorHolder.POST_DISCONNECT_AUTO_END_TIMEOUT_MS &&
            distanceToDestinationMeters != null &&
            distanceToDestinationMeters.isFinite() &&
            distanceToDestinationMeters <= NavigatorHolder.POST_DISCONNECT_CAMPUS_RADIUS_METERS

        data class ActiveNavRoadUnstickResolution(
            val shouldUnstick: Boolean,
            val stepTransitioned: Boolean,
            val regimeUnstickTriggered: Boolean,
            val promotedRoadName: String?,
            val nextTrackedStepIndex: Int?
        )

        /**
         * Pure-JVM Active-Navigation and Free-Drive road regime-unstick evaluator delegating to
         * [SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick] (without an
         * `!isActiveNavigation` gate) and detecting Active-Nav maneuver step advances so `>= 45°`
         * turn deltas, `>= 15 mph` posted-limit jumps, `<= 45 mph` highway-to-surface exits, and
         * step transitions trigger immediate tick-1 unsticking while preserving Build 114 `<= 75 m`
         * arrival house-number holds (such as `"18 Vermont Ave"`).
         */
        fun evaluateActiveNavRoadUnstick(
            isActiveNavigation: Boolean,
            activeStepIndex: Int? = null,
            previousTrackedStepIndex: Int? = null,
            hasLockedStreet: Boolean = false,
            previousLimitMph: Int? = null,
            candidateLimitMph: Int? = null,
            vehicleHeadingDeg: Double? = null,
            committedRoadHeadingDeg: Double? = null,
            previousRoadName: String? = null,
            enteredLegRoadName: String? = null,
            activeNavCurrentRoad: String? = null,
            candidateRoadName: String? = null,
            currentSpeedMph: Double = 0.0,
            distanceToDestinationMeters: Double? = null,
            isExplicitHighway: Boolean = false
        ): ActiveNavRoadUnstickResolution {
            val cleanPrev = previousRoadName?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
            val cleanEnteredLeg = enteredLegRoadName?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
            val cleanNavCurrent = activeNavCurrentRoad?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
            val cleanCandidate = candidateRoadName?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
            if (!isActiveNavigation) {
                val regimeUnstick = SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick(
                    isActiveNavigation = false,
                    hasLockedStreet = hasLockedStreet,
                    previousLimitMph = previousLimitMph,
                    candidateLimitMph = candidateLimitMph,
                    vehicleHeadingDeg = vehicleHeadingDeg,
                    committedRoadHeadingDeg = committedRoadHeadingDeg,
                    previousRoadName = cleanPrev,
                    candidateRoadName = cleanCandidate,
                    currentSpeedMph = currentSpeedMph
                )
                return ActiveNavRoadUnstickResolution(
                    shouldUnstick = regimeUnstick,
                    stepTransitioned = false,
                    regimeUnstickTriggered = regimeUnstick,
                    promotedRoadName = if (regimeUnstick) cleanCandidate else null,
                    nextTrackedStepIndex = null
                )
            }

            val validStepIndex = activeStepIndex?.takeIf { it >= 0 }
            val stepTransitioned = !hasLockedStreet &&
                validStepIndex != null &&
                previousTrackedStepIndex != null &&
                validStepIndex != previousTrackedStepIndex
            val effectiveCandidateForRegime = cleanCandidate ?: cleanEnteredLeg ?: cleanNavCurrent
            val regimeUnstick = SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick(
                isActiveNavigation = true,
                hasLockedStreet = hasLockedStreet,
                previousLimitMph = previousLimitMph,
                candidateLimitMph = candidateLimitMph,
                vehicleHeadingDeg = vehicleHeadingDeg,
                committedRoadHeadingDeg = committedRoadHeadingDeg,
                previousRoadName = cleanPrev,
                candidateRoadName = effectiveCandidateForRegime,
                currentSpeedMph = currentSpeedMph
            )
            val shouldUnstick = stepTransitioned || regimeUnstick
            val basePromoted = if (stepTransitioned) {
                cleanEnteredLeg ?: cleanNavCurrent ?: cleanCandidate
            } else {
                cleanCandidate ?: cleanEnteredLeg ?: cleanNavCurrent
            }
            val promoted = when {
                basePromoted == null -> null
                cleanPrev != null &&
                    shouldPreserveNumberedRoadOverUnnumberedSnap(
                        currentRoadName = cleanPrev,
                        candidateRoadName = basePromoted,
                        speedMph = currentSpeedMph,
                        lockedFavoriteId = null,
                        distanceToDestinationMeters = distanceToDestinationMeters,
                        isExplicitHighway = isExplicitHighway,
                        isActiveNavigation = true
                    ) -> cleanPrev
                cleanCandidate != null &&
                    AddressDisplayFormatter.hasLeadingHouseNumber(cleanCandidate) &&
                    !AddressDisplayFormatter.hasLeadingHouseNumber(basePromoted) &&
                    AddressDisplayFormatter.doStreetNamesMatch(cleanCandidate, basePromoted) &&
                    distanceToDestinationMeters != null &&
                    distanceToDestinationMeters.isFinite() &&
                    distanceToDestinationMeters in 0.0..ARRIVAL_NUMBERED_STREET_HOLD_RADIUS_METERS ->
                    cleanCandidate
                else -> basePromoted
            }
            return ActiveNavRoadUnstickResolution(
                shouldUnstick = shouldUnstick,
                stepTransitioned = stepTransitioned,
                regimeUnstickTriggered = regimeUnstick,
                promotedRoadName = if (shouldUnstick) promoted else null,
                nextTrackedStepIndex = validStepIndex
            )
        }

        data class FreeDriveGeocodeServiceResolution(
            val updatedLastKnownStreet: String,
            val updatedCurrentRoadName: String?,
            val isOriginInvalidated: Boolean,
            val shouldForceFreshLookupOnStop: Boolean,
            val shouldResetStreetHoldState: Boolean
        )

        /**
         * Pure-JVM Free-Drive `> 75.0 m` origin-anchored reverse-geocode evaluator wiring
         * [AddressDisplayFormatter.FreeDriveReverseGeocodeAnchorTracker] and
         * [AddressDisplayFormatter.resolveOriginAnchoredFreeDriveAddress]:
         * - Keeps locked Favorites/Garages, Active Navigation, and `<= 75.0 m` destination arrival
         *   holds intact.
         * - Once displacement from the anchored Free-Drive `(originLat, originLon)` exceeds
         *   `75.0 m`, immediately strips stale parcel house numbers (e.g. `"33 Prospect St"`) while
         *   moving and clears the stale hold completely on stop (`<= 5.0 mph`), signaling an
         *   immediate fresh lookup at the new stopped coordinate.
         */
        fun evaluateFreeDriveOriginAnchoredRoadHold(
            tracker: AddressDisplayFormatter.FreeDriveReverseGeocodeAnchorTracker,
            lastKnownStreet: String?,
            currentRoadName: String?,
            currentLat: Double?,
            currentLon: Double?,
            speedMph: Double,
            isActiveNavigation: Boolean,
            isLockedFavoriteOrGarage: Boolean,
            isNearDestinationArrivalHold: Boolean = false
        ): FreeDriveGeocodeServiceResolution {
            val protectedHold = isActiveNavigation ||
                isLockedFavoriteOrGarage ||
                isNearDestinationArrivalHold
            val anchorBefore = tracker.currentAnchor()
            val eval = tracker.evaluate(
                currentLat = currentLat,
                currentLon = currentLon,
                speedMph = speedMph,
                isActiveNavigation = isActiveNavigation,
                isLockedFavoriteOrGarage = isLockedFavoriteOrGarage || isNearDestinationArrivalHold
            )
            if (protectedHold || !eval.isInvalidated) {
                return FreeDriveGeocodeServiceResolution(
                    updatedLastKnownStreet = lastKnownStreet.orEmpty(),
                    updatedCurrentRoadName = currentRoadName,
                    isOriginInvalidated = false,
                    shouldForceFreshLookupOnStop = false,
                    shouldResetStreetHoldState = false
                )
            }
            if (eval.shouldForceFreshLookupOnStop) {
                if (anchorBefore != null) {
                    AddressDisplayFormatter.resolveOriginAnchoredFreeDriveAddress(
                        rawAddress = lastKnownStreet,
                        originLat = anchorBefore.originLat,
                        originLon = anchorBefore.originLon,
                        currentLat = currentLat,
                        currentLon = currentLon,
                        returnNullOnInvalidation = true
                    )
                }
                return FreeDriveGeocodeServiceResolution(
                    updatedLastKnownStreet = "",
                    updatedCurrentRoadName = null,
                    isOriginInvalidated = true,
                    shouldForceFreshLookupOnStop = true,
                    shouldResetStreetHoldState = true
                )
            }
            val strippedLastKnown = if (lastKnownStreet.isNullOrBlank()) {
                ""
            } else if (anchorBefore != null) {
                AddressDisplayFormatter.resolveOriginAnchoredFreeDriveAddress(
                    rawAddress = lastKnownStreet,
                    originLat = anchorBefore.originLat,
                    originLon = anchorBefore.originLon,
                    currentLat = currentLat,
                    currentLon = currentLon,
                    returnNullOnInvalidation = false
                ).orEmpty()
            } else {
                AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                    rawRoad = lastKnownStreet,
                    speedMph = AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH + 1.0,
                    isActiveNavigation = false,
                    isLockedFavoriteOrGarage = false,
                    currentLat = currentLat,
                    currentLon = currentLon,
                    isNearDestinationArrivalHold = isNearDestinationArrivalHold
                )
            }
            val strippedCurrentRoad = if (currentRoadName.isNullOrBlank()) {
                currentRoadName
            } else if (anchorBefore != null) {
                AddressDisplayFormatter.resolveOriginAnchoredFreeDriveAddress(
                    rawAddress = currentRoadName,
                    originLat = anchorBefore.originLat,
                    originLon = anchorBefore.originLon,
                    currentLat = currentLat,
                    currentLon = currentLon,
                    returnNullOnInvalidation = false
                )
            } else {
                AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                    rawRoad = currentRoadName,
                    speedMph = AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH + 1.0,
                    isActiveNavigation = false,
                    isLockedFavoriteOrGarage = false,
                    currentLat = currentLat,
                    currentLon = currentLon,
                    isNearDestinationArrivalHold = isNearDestinationArrivalHold
                ).ifBlank { null }
            }
            val holdChanged = anchorBefore != null ||
                strippedLastKnown != lastKnownStreet.orEmpty() ||
                strippedCurrentRoad != currentRoadName
            return FreeDriveGeocodeServiceResolution(
                updatedLastKnownStreet = strippedLastKnown,
                updatedCurrentRoadName = strippedCurrentRoad,
                isOriginInvalidated = true,
                shouldForceFreshLookupOnStop = false,
                shouldResetStreetHoldState = holdChanged
            )
        }

        /**
         * Pure-JVM post-`END TRIP` (`RadarCommand.StopGuidance`) road cleanup evaluator (`[AUD-120-08]`):
         * - Evaluates [evaluateFreeDriveOriginAnchoredRoadHold] with `isActiveNavigation = false` so
         *   any `(originLat, originLon)` anchor stamped `> 75.0 m` earlier during Active Navigation
         *   or Free Drive is immediately stripped (while moving) or cleared for fresh lookup (when
         *   stopped `<= 5.0 mph`).
         * - Also invalidates and clears any leftover unanchored house-numbered street when
         *   `tracker.currentAnchor() == null && !isLockedFavoriteOrGarage && !isNearDestinationArrivalHold`
         *   and `speedMph <= CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH` (or strips the leading house
         *   number when moving in Free Drive).
         */
        fun evaluatePostStopGuidanceRoadCleanup(
            tracker: AddressDisplayFormatter.FreeDriveReverseGeocodeAnchorTracker,
            lastKnownStreet: String?,
            currentRoadName: String?,
            currentLat: Double?,
            currentLon: Double?,
            speedMph: Double,
            isLockedFavoriteOrGarage: Boolean,
            isNearDestinationArrivalHold: Boolean = false
        ): FreeDriveGeocodeServiceResolution {
            val baseResolution = evaluateFreeDriveOriginAnchoredRoadHold(
                tracker = tracker,
                lastKnownStreet = lastKnownStreet,
                currentRoadName = currentRoadName,
                currentLat = currentLat,
                currentLon = currentLon,
                speedMph = speedMph,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = isLockedFavoriteOrGarage,
                isNearDestinationArrivalHold = isNearDestinationArrivalHold
            )
            if (baseResolution.isOriginInvalidated ||
                isLockedFavoriteOrGarage ||
                isNearDestinationArrivalHold ||
                tracker.currentAnchor() != null
            ) {
                return baseResolution
            }
            val hasLeftoverHouseNumber =
                AddressDisplayFormatter.hasLeadingHouseNumber(lastKnownStreet) ||
                    AddressDisplayFormatter.hasLeadingHouseNumber(currentRoadName)
            if (!hasLeftoverHouseNumber) {
                return baseResolution
            }
            val isStoppedOrCrawl = !speedMph.isFinite() ||
                speedMph <= AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH
            if (isStoppedOrCrawl) {
                return FreeDriveGeocodeServiceResolution(
                    updatedLastKnownStreet = "",
                    updatedCurrentRoadName = null,
                    isOriginInvalidated = true,
                    shouldForceFreshLookupOnStop = true,
                    shouldResetStreetHoldState = true
                )
            }
            val strippedLastKnown = AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = lastKnownStreet,
                speedMph = speedMph,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = false,
                currentLat = currentLat,
                currentLon = currentLon,
                isNearDestinationArrivalHold = false
            )
            val strippedCurrentRoad = AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = currentRoadName,
                speedMph = speedMph,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = false,
                currentLat = currentLat,
                currentLon = currentLon,
                isNearDestinationArrivalHold = false
            ).ifBlank { null }
            return FreeDriveGeocodeServiceResolution(
                updatedLastKnownStreet = strippedLastKnown,
                updatedCurrentRoadName = strippedCurrentRoad,
                isOriginInvalidated = true,
                shouldForceFreshLookupOnStop = false,
                shouldResetStreetHoldState = true
            )
        }

        /**
         * Pure-JVM helper preserving raw route/shield tokens (`"I-95 S"`, `"NY-153"`,
         * `"NY-153 • 120 Bryant Ave"`) from TomTom [ResolvedRoadLimit] so Build 109's inline
         * shield parser receives lossless metadata on committed display strings.
         */
        internal fun resolvePreferredTomTomStreet(
            resolved: ResolvedRoadLimit,
            isExplicitHighway: Boolean
        ): String? {
            val rawRoadName = resolved.roadName?.trim()?.takeIf { it.isNotEmpty() }
            val rawFormatted = resolved.formattedAddress?.trim()?.takeIf { it.isNotEmpty() }
            if (isExplicitHighway) {
                return rawRoadName ?: rawFormatted
            }
            if (rawRoadName != null &&
                (rawRoadName.contains('•') || ROUTE_SHIELD_TOKEN_REGEX.containsMatchIn(rawRoadName))
            ) {
                return rawRoadName
            }
            return rawFormatted ?: rawRoadName
        }

        internal const val MOTORWAY_GUARD_RESIDENTIAL_LIMIT_MAX_MPH: Int = 35

        /**
         * Pure-JVM motorway guard preventing residential reverse-geocoder / TomTom address
         * fallbacks from firing on an active motorway leg (even during 0–35 mph congestion).
         */
        internal fun shouldBlockResidentialFallbackOnMotorway(
            isActiveNav: Boolean,
            isActiveNavHighwayStep: Boolean,
            expectedStreet: String?,
            geocoderThoroughfare: String?,
            roadUseTags: Collection<String>
        ): Boolean {
            if (isActiveNav && isActiveNavHighwayStep) return true
            return LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                roadName = expectedStreet ?: geocoderThoroughfare,
                roadUseTags = roadUseTags.toList()
            )
        }

        /**
         * Pure-JVM motorway guard for `handleTomTomRoadLimitResolved`: rejects non-motorway
         * surface street names (e.g., underpass/overpass `Taylor Street`) and `<= 35 mph`
         * residential speed limits while actively navigating a motorway leg.
         */
        internal fun shouldRejectNonMotorwayTomTomSampleOnActiveMotorway(
            isActiveNav: Boolean,
            isActiveNavHighwayStep: Boolean,
            resolvedRoadName: String?,
            resolvedFormattedAddress: String?,
            resolvedRoadUseTags: Collection<String>,
            resolvedLimitMph: Int?
        ): Boolean {
            if (!isActiveNav || !isActiveNavHighwayStep) return false
            if (resolvedLimitMph != null && resolvedLimitMph <= MOTORWAY_GUARD_RESIDENTIAL_LIMIT_MAX_MPH) {
                return true
            }
            val sampleIsMotorway = LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                roadName = resolvedRoadName ?: resolvedFormattedAddress,
                roadUseTags = resolvedRoadUseTags.toList()
            )
            if (sampleIsMotorway) return false
            return !resolvedRoadName.isNullOrBlank() || !resolvedFormattedAddress.isNullOrBlank()
        }

        /**
         * Pure-JVM predicate returning `true` on `GPS:LOST -> GPS:LOCK` recovery so
         * `SpeedLimitJumpDebouncer` resets and commits the first highway posted limit immediately.
         */
        internal fun shouldResetSpeedLimitJumpDebouncerOnGpsTransition(
            previousGpsLost: Boolean,
            nextGpsLost: Boolean,
            previousMutedForGpsLoss: Boolean = false,
            nextMutedForGpsLoss: Boolean = false,
            previousDetectorGpsLocked: Boolean? = null,
            nextDetectorGpsLocked: Boolean? = null
        ): Boolean {
            val monitorRecovered = (previousGpsLost && !nextGpsLost) ||
                (previousMutedForGpsLoss && !nextMutedForGpsLoss)
            val detectorRecovered = previousDetectorGpsLocked == false && nextDetectorGpsLocked == true
            return monitorRecovered || detectorRecovered
        }

        /**
         * Resets [SpeedLimitProvider]'s internal `SpeedLimitJumpDebouncer` directly via
         * [SpeedLimitProvider.resetJumpDebouncer] on `GPS:LOST -> GPS:LOCK` recovery.
         */
        internal fun resetSpeedLimitJumpDebouncerForProvider(provider: SpeedLimitProvider): Boolean {
            provider.resetJumpDebouncer()
            return true
        }

        internal fun isNonStraightTurnManeuverDirection(
            direction: com.example.state.ManeuverDirection?
        ): Boolean {
            if (direction == null) return false
            return direction != com.example.state.ManeuverDirection.STRAIGHT &&
                direction != com.example.state.ManeuverDirection.DEPART &&
                direction != com.example.state.ManeuverDirection.ARRIVE
        }

        /**
         * Pure-JVM helper computing the active route-leg forward bearing (degrees `0..360`) from
         * the nearest segment along [routePoints] around ([lat], [lng]), falling back to the
         * bearing toward [activeStep]'s maneuver vertex when the polyline is sparse.
         */
        internal fun resolveActiveRouteLegBearingDeg(
            lat: Double?,
            lng: Double?,
            routePoints: List<LatLngPoint>,
            activeStep: com.example.state.OpenRouteStep? = null
        ): Double? {
            if (lat == null || lng == null || !lat.isFinite() || !lng.isFinite()) return null
            val currentPt = LatLngPoint(lat, lng)
            if (routePoints.size >= 2) {
                var bestIdx = -1
                var bestDist = Double.POSITIVE_INFINITY
                for (i in 0 until routePoints.size) {
                    val pt = routePoints[i]
                    if (!pt.lat.isFinite() || !pt.lng.isFinite()) continue
                    val dist = AheadFilter.haversineMeters(currentPt, pt)
                    if (dist < bestDist) {
                        bestDist = dist
                        bestIdx = i
                    }
                }
                if (bestIdx >= 0) {
                    val fromPt = routePoints[bestIdx]
                    for (j in (bestIdx + 1) until routePoints.size) {
                        val toPt = routePoints[j]
                        if (!toPt.lat.isFinite() || !toPt.lng.isFinite()) continue
                        if (AheadFilter.haversineMeters(fromPt, toPt) >= 5.0) {
                            return AddressDisplayFormatter.bearingBetweenCoordinatesDeg(
                                fromPt.lat,
                                fromPt.lng,
                                toPt.lat,
                                toPt.lng
                            )
                        }
                    }
                    for (j in (bestIdx - 1) downTo 0) {
                        val prevPt = routePoints[j]
                        if (!prevPt.lat.isFinite() || !prevPt.lng.isFinite()) continue
                        if (AheadFilter.haversineMeters(prevPt, fromPt) >= 5.0) {
                            return AddressDisplayFormatter.bearingBetweenCoordinatesDeg(
                                prevPt.lat,
                                prevPt.lng,
                                fromPt.lat,
                                fromPt.lng
                            )
                        }
                    }
                }
            }
            if (activeStep != null &&
                activeStep.maneuverLat.isFinite() &&
                activeStep.maneuverLng.isFinite() &&
                AheadFilter.haversineMeters(
                    currentPt,
                    LatLngPoint(activeStep.maneuverLat, activeStep.maneuverLng)
                ) >= 5.0
            ) {
                return AddressDisplayFormatter.bearingBetweenCoordinatesDeg(
                    lat,
                    lng,
                    activeStep.maneuverLat,
                    activeStep.maneuverLng
                )
            }
            return null
        }

        /**
         * Pure-JVM active-route road-name resolver retained for compatibility with legacy callers,
         * preferring non-blank [navStepRoadName] when [routePoints] has an active polyline
         * (`size >= 2`) and falling back to non-blank [currentRoadName].
         */
        internal fun resolveActiveRouteRoadNameForControlEval(
            routePoints: List<LatLngPoint>,
            navStepRoadName: String?,
            currentRoadName: String?
        ): String? {
            val cleanNavStep = navStepRoadName?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
            val cleanCurrent = currentRoadName?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
            return if (routePoints.size >= 2) {
                cleanNavStep ?: cleanCurrent
            } else {
                cleanCurrent ?: cleanNavStep
            }
        }

        private fun sanitizeRoadNameCandidateForControlEval(raw: String?): String? {
            val trimmed = raw?.trim() ?: return null
            if (trimmed.isEmpty() || AddressDisplayFormatter.isUncommittedPlaceholderStreet(trimmed)) {
                return null
            }
            return trimmed
        }

        /**
         * Pure-JVM canonical active road-name resolver (`C2-AUD-14`) shared by both
         * `recomputeUpcomingRoadControlsNow` and `processRoadControlTickAsync`, preferring
         * non-blank, non-`"Unknown"` [currentRoadName], then [activeNavCurrentRoad], then
         * [navStepRoadName], then [lastKnownStreet].
         */
        @Suppress("UNUSED_PARAMETER")
        fun resolveCanonicalActiveRoadNameForControlEval(
            routePoints: List<LatLngPoint>,
            currentRoadName: String?,
            activeNavCurrentRoad: String?,
            navStepRoadName: String?,
            lastKnownStreet: String?
        ): String? {
            return sanitizeRoadNameCandidateForControlEval(currentRoadName)
                ?: sanitizeRoadNameCandidateForControlEval(activeNavCurrentRoad)
                ?: sanitizeRoadNameCandidateForControlEval(navStepRoadName)
                ?: sanitizeRoadNameCandidateForControlEval(lastKnownStreet)
        }

        /**
         * Pure-JVM unstuck live-leg road-name resolver fed into
         * [RoadControlLearningEngine.evaluateUpcomingRoadControls] at both
         * `recomputeUpcomingRoadControlsNow` and `processRoadControlTickAsync`: promotes the newly
         * entered route leg ([enteredLegRoadName] / [activeNavCurrentRoad]) whenever Active
         * Navigation is outside route-start / Favorite-lock holds and [currentRoadName] or
         * [lastKnownStreet] still carries a distinct completed approach street.
         */
        fun resolveUnstuckLiveLegRoadNameForControlEval(
            routePoints: List<LatLngPoint>,
            isActiveNavigation: Boolean,
            enteredLegRoadName: String?,
            activeNavCurrentRoad: String?,
            navStepRoadName: String?,
            currentRoadName: String?,
            lastKnownStreet: String?,
            hasLockedOrRouteStartHold: Boolean = false,
            isMidDriveReroute: Boolean = false
        ): String? {
            val effectiveHold = hasLockedOrRouteStartHold && !isMidDriveReroute
            val cleanEnteredLeg = sanitizeRoadNameCandidateForControlEval(enteredLegRoadName)
            val cleanNavCurrent = sanitizeRoadNameCandidateForControlEval(activeNavCurrentRoad)
                ?: cleanEnteredLeg
            val cleanCurrent = sanitizeRoadNameCandidateForControlEval(currentRoadName)
            val cleanStep = cleanEnteredLeg ?: sanitizeRoadNameCandidateForControlEval(navStepRoadName)
            val unstuckCurrentRoad = if (isActiveNavigation &&
                !effectiveHold &&
                cleanEnteredLeg != null &&
                cleanCurrent != null &&
                !AddressDisplayFormatter.doStreetNamesMatch(cleanCurrent, cleanEnteredLeg)
            ) {
                cleanNavCurrent ?: cleanEnteredLeg
            } else {
                cleanCurrent
            }
            val unstuckLastKnown = if (isActiveNavigation &&
                !effectiveHold &&
                cleanEnteredLeg != null &&
                !lastKnownStreet.isNullOrBlank() &&
                !AddressDisplayFormatter.doStreetNamesMatch(lastKnownStreet, cleanEnteredLeg)
            ) {
                cleanEnteredLeg
            } else {
                lastKnownStreet
            }
            return resolveCanonicalActiveRoadNameForControlEval(
                routePoints = routePoints,
                currentRoadName = unstuckCurrentRoad,
                activeNavCurrentRoad = cleanNavCurrent,
                navStepRoadName = cleanStep,
                lastKnownStreet = unstuckLastKnown
            )
        }

        /**
         * Pure-JVM adaptive lookahead evaluation gate (`C2-OPT-26` revised) throttling
         * `RoadControlLearningEngine.processLocationTick` to `1_000 ms` during steady cruise
         * while dropping to [minIntervalMs] (`250 ms`) at crawl/turn speeds
         * (`<= crawlSpeedThresholdMph`) or within [stopProximityThresholdMeters] (`60.0 m`) of a
         * surfaced stop sign, and firing immediately when [forceImmediate] is `true`.
         */
        fun shouldRunRoadControlEvalNow(
            nowMs: Long,
            lastEvalAtMs: Long,
            speedMph: Double,
            nearestSurfacedStopMeters: Double?,
            forceImmediate: Boolean = false,
            minIntervalMs: Long = 250L,
            crawlSpeedThresholdMph: Double = 10.0,
            stopProximityThresholdMeters: Double = 60.0
        ): Boolean {
            if (forceImmediate || lastEvalAtMs <= 0L) return true
            val safeMinIntervalMs = minIntervalMs.coerceAtLeast(0L)
            if (safeMinIntervalMs == 0L) return true
            val elapsedMs = nowMs - lastEvalAtMs
            if (elapsedMs < 0L) return true
            val safeCrawlSpeedMph = if (crawlSpeedThresholdMph.isFinite()) {
                crawlSpeedThresholdMph.coerceAtLeast(0.0)
            } else {
                10.0
            }
            val safeStopProximityMeters = if (stopProximityThresholdMeters.isFinite()) {
                stopProximityThresholdMeters.coerceAtLeast(0.0)
            } else {
                60.0
            }
            val isCrawlSpeed = speedMph.isFinite() &&
                speedMph >= 0.0 &&
                speedMph <= safeCrawlSpeedMph
            val isNearSurfacedStop = nearestSurfacedStopMeters != null &&
                nearestSurfacedStopMeters.isFinite() &&
                nearestSurfacedStopMeters <= safeStopProximityMeters
            val requiredIntervalMs = if (isCrawlSpeed || isNearSurfacedStop) {
                safeMinIntervalMs
            } else {
                maxOf(safeMinIntervalMs, ROAD_CONTROL_CRUISE_EVAL_INTERVAL_MS)
            }
            return elapsedMs >= requiredIntervalMs
        }

        internal fun resolveNearestSurfacedStopMeters(
            carPt: LatLngPoint?,
            surfacedUpcomingControls: List<UpcomingRoadControl>
        ): Double? {
            if (surfacedUpcomingControls.isEmpty()) return null
            val hasValidCarPt = carPt != null && carPt.lat.isFinite() && carPt.lng.isFinite()
            var bestMeters = Double.POSITIVE_INFINITY
            for (i in surfacedUpcomingControls.indices) {
                val ctrl = surfacedUpcomingControls[i]
                if (ctrl.controlType != RoadControlType.STOP_SIGN) continue
                val distMeters = if (hasValidCarPt && ctrl.latitude.isFinite() && ctrl.longitude.isFinite()) {
                    AheadFilter.haversineMeters(carPt!!, LatLngPoint(ctrl.latitude, ctrl.longitude))
                } else {
                    ctrl.distanceMeters.toDouble()
                }
                if (distMeters.isFinite() && distMeters >= 0.0 && distMeters < bestMeters) {
                    bestMeters = distMeters
                }
            }
            return bestMeters.takeIf { it.isFinite() }
        }

        internal data class MergedTrafficCamerasMemo(
            val cachedTrafficCamerasRef: List<TrafficCamera>,
            val appStateTrafficCamerasRef: List<TrafficCamera>,
            val rawSabreAlertsRef: List<RoadAlert>,
            val detectorGpsPoisRef: List<DetectorGpsPoi>,
            val promotedRlcCamerasRef: List<TrafficCamera>,
            val secondBucket: Long,
            val mergedSnapshot: List<TrafficCamera>
        )

        internal fun sanitizeBaseCachedCamerasForMerge(
            cachedCameras: List<TrafficCamera>,
            appStateCameras: List<TrafficCamera>
        ): List<TrafficCamera> {
            val raw = cachedCameras.ifEmpty { appStateCameras }
            if (raw.isEmpty()) return emptyList()
            var needsSanitize = false
            for (i in raw.indices) {
                val cam = raw[i]
                if (cam.id.startsWith("idea01_rlc_") || cam.promotedFromRoadControlId != null) {
                    needsSanitize = true
                    break
                }
            }
            if (!needsSanitize) return raw
            val sanitized = ArrayList<TrafficCamera>(raw.size)
            for (i in raw.indices) {
                val cam = raw[i]
                if (cam.id.startsWith("idea01_rlc_")) continue
                sanitized.add(
                    if (cam.promotedFromRoadControlId != null) {
                        cam.copy(mrcdVerified = false, promotedFromRoadControlId = null)
                    } else {
                        cam
                    }
                )
            }
            return sanitized
        }

        internal fun resolveMergedTrafficCamerasMemo(
            previousMemo: MergedTrafficCamerasMemo?,
            cachedTrafficCamerasRef: List<TrafficCamera>,
            appStateTrafficCamerasRef: List<TrafficCamera>,
            rawSabreAlertsRef: List<RoadAlert>,
            detectorGpsPoisRef: List<DetectorGpsPoi>,
            promotedRlcCamerasRef: List<TrafficCamera>,
            nowMs: Long
        ): MergedTrafficCamerasMemo {
            val secondBucket = nowMs / 1_000L
            if (previousMemo != null &&
                previousMemo.secondBucket == secondBucket &&
                previousMemo.cachedTrafficCamerasRef === cachedTrafficCamerasRef &&
                previousMemo.appStateTrafficCamerasRef === appStateTrafficCamerasRef &&
                previousMemo.rawSabreAlertsRef === rawSabreAlertsRef &&
                previousMemo.detectorGpsPoisRef === detectorGpsPoisRef &&
                previousMemo.promotedRlcCamerasRef === promotedRlcCamerasRef
            ) {
                return previousMemo
            }
            val baseCached = sanitizeBaseCachedCamerasForMerge(
                cachedCameras = cachedTrafficCamerasRef,
                appStateCameras = appStateTrafficCamerasRef
            )
            val merged = TrafficCameraRepository.mergedCachedAndLiveCameras(
                cachedCameras = baseCached,
                liveSabreAlerts = rawSabreAlertsRef,
                nowMs = nowMs,
                detectorGpsPois = detectorGpsPoisRef,
                promotedRlcCameras = promotedRlcCamerasRef
            )
            return MergedTrafficCamerasMemo(
                cachedTrafficCamerasRef = cachedTrafficCamerasRef,
                appStateTrafficCamerasRef = appStateTrafficCamerasRef,
                rawSabreAlertsRef = rawSabreAlertsRef,
                detectorGpsPoisRef = detectorGpsPoisRef,
                promotedRlcCamerasRef = promotedRlcCamerasRef,
                secondBucket = secondBucket,
                mergedSnapshot = merged
            )
        }

        /**
         * Pure-JVM route-projection cache refresher (`[OPUS-01]` / `C2-OPT-25`) short-circuiting
         * immediately on reference identity (`currentCache.route === routePoints`), reusing
         * [currentCache] while [RouteProjectionCache.computeRouteSignature] and polyline point
         * count remain unchanged, and clearing to `null` whenever [routePoints] has fewer than 2 points.
         */
        internal fun resolveOrRefreshRouteProjectionCache(
            currentCache: RouteProjectionCache?,
            routePoints: List<LatLngPoint>
        ): RouteProjectionCache? {
            if (routePoints.size < 2) return null
            if (currentCache != null && currentCache.route === routePoints) return currentCache
            val sig = RouteProjectionCache.computeRouteSignature(routePoints)
            if (currentCache != null &&
                currentCache.routeSignature == sig &&
                currentCache.route.size == routePoints.size
            ) {
                return currentCache
            }
            return RouteProjectionCache(route = routePoints, routeSignature = sig)
        }

        /**
         * Pure-JVM coalescing gate (`[OPUS-03]`) preventing back-to-back `IDEA-01` background
         * recomputations from cancelling/restarting faster than [minIntervalMs] or overlapping
         * while a recompute is [inFlight].
         */
        internal fun shouldStartIdea01Recompute(
            lastStartedAtMs: Long,
            nowMs: Long,
            inFlight: Boolean,
            minIntervalMs: Long = IDEA01_RECOMPUTE_MIN_INTERVAL_MS
        ): Boolean {
            if (inFlight) return false
            if (lastStartedAtMs <= 0L || minIntervalMs <= 0L) return true
            val elapsedMs = nowMs - lastStartedAtMs
            return elapsedMs < 0L || elapsedMs >= minIntervalMs
        }

        /**
         * Pure-JVM static-camera callout dedupe gate (`[OPUS-02]`) ensuring a given [cameraId]
         * cannot emit duplicate TTS/chime announcements within [cooldownMs].
         */
        internal fun shouldAnnounceStaticCamera(
            lastAnnouncedId: String?,
            lastAnnouncedAtMs: Long,
            cameraId: String,
            nowMs: Long,
            cooldownMs: Long = STATIC_CAMERA_ANNOUNCE_COOLDOWN_MS
        ): Boolean {
            if (cameraId.isBlank()) return false
            if (lastAnnouncedId.isNullOrBlank() || lastAnnouncedId != cameraId) return true
            if (lastAnnouncedAtMs <= 0L || cooldownMs <= 0L) return true
            val elapsedMs = nowMs - lastAnnouncedAtMs
            return elapsedMs < 0L || elapsedMs >= cooldownMs
        }

        /**
         * Pure-JVM road-name publish gate (`[BUG-02a]`):
         * Returns `false` when [candidateRoad] is blank/placeholder, matches [staleGarageStreet]
         * ([AddressDisplayFormatter.doStreetNamesMatch]), or when `isActiveNav && isActiveNavHighwayStep`
         * and [candidateRoad] is a non-highway surface cross-street while [currentPublishedRoad]
         * or the active step is a highway; otherwise returns `true` (including during Active Nav
         * surface-street turns).
         */
        internal fun shouldPublishCurrentRoadNameUpdate(
            currentPublishedRoad: String?,
            candidateRoad: String?,
            isActiveNav: Boolean = false,
            isActiveNavHighwayStep: Boolean = false,
            staleGarageStreet: String? = null
        ): Boolean {
            val cleanedCandidate = AddressDisplayFormatter.stripLeadingBareStatePrefix(candidateRoad).trim()
            if (cleanedCandidate.isEmpty() ||
                AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleanedCandidate)
            ) {
                return false
            }
            val cleanedStaleGarage = staleGarageStreet?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
            if (cleanedStaleGarage != null &&
                AddressDisplayFormatter.doStreetNamesMatch(cleanedCandidate, cleanedStaleGarage)
            ) {
                return false
            }
            if (isActiveNav && isActiveNavHighwayStep) {
                val candidateIsHighway = LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                    roadName = cleanedCandidate,
                    roadUseTags = emptyList()
                )
                val currentIsHighway = LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                    roadName = currentPublishedRoad,
                    roadUseTags = emptyList()
                )
                if (!candidateIsHighway && (isActiveNavHighwayStep || currentIsHighway)) {
                    return false
                }
            }
            return true
        }

        /**
         * Pure-JVM `[GARAGE MUTE]` diagnostic log rate-limiter (`[BUG-02b]`) suppressing both
         * consecutive repeats AND A-B-A flapping repeats for any key emitted within
         * [minRepeatIntervalMs] (`15_000L` ms).
         */
        internal fun shouldEmitGarageMuteDiagnosticLog(
            previousKey: String?,
            previousLoggedAtMs: Long,
            nextKey: String,
            nowMs: Long,
            minRepeatIntervalMs: Long = GARAGE_MUTE_HOLDOFF_LOG_INTERVAL_MS,
            perKeyLastEmitAtMs: Map<String, Long> = emptyMap()
        ): Boolean {
            if (nextKey.isBlank()) return false
            if (minRepeatIntervalMs <= 0L) return true
            val mapLastAtMs = perKeyLastEmitAtMs[nextKey]?.takeIf { it > 0L }
            val prevMatchAtMs = previousLoggedAtMs.takeIf { it > 0L && previousKey == nextKey }
            val effectiveLastAtMs = when {
                mapLastAtMs != null && prevMatchAtMs != null -> maxOf(mapLastAtMs, prevMatchAtMs)
                mapLastAtMs != null -> mapLastAtMs
                else -> prevMatchAtMs
            } ?: return true
            val elapsedMs = nowMs - effectiveLastAtMs
            return elapsedMs < 0L || elapsedMs >= minRepeatIntervalMs
        }

        /**
         * Pure-JVM arrival house-number hold guard (`[BUG-04]`) returning `true` when an
         * unnumbered same-street snapper result (e.g., `"Vermont Avenue"`) must NOT overwrite an
         * existing house-numbered [currentRoadName] (e.g., `"18 Vermont Ave"`) while
         * `speedMph < 25.0` during Active Navigation (or `<= 5.0 mph` in Free Drive), while
         * [lockedFavoriteId] is held, or while within `<= 75.0 m` of the active or just-arrived
         * destination.
         */
        internal fun shouldPreserveNumberedRoadOverUnnumberedSnap(
            currentRoadName: String?,
            candidateRoadName: String?,
            speedMph: Double,
            lockedFavoriteId: String? = null,
            distanceToDestinationMeters: Double? = null,
            isExplicitHighway: Boolean = false,
            isActiveNavigation: Boolean = true,
            isOriginInvalidated: Boolean = false
        ): Boolean {
            if (isExplicitHighway) return false
            val cleanCurrent = AddressDisplayFormatter.stripLeadingBareStatePrefix(currentRoadName).trim()
            val cleanCandidate = AddressDisplayFormatter.stripLeadingBareStatePrefix(candidateRoadName).trim()
            if (cleanCurrent.isEmpty() || cleanCandidate.isEmpty()) return false
            if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleanCurrent) ||
                AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleanCandidate)
            ) {
                return false
            }
            if (!AddressDisplayFormatter.hasLeadingHouseNumber(cleanCurrent) ||
                AddressDisplayFormatter.hasLeadingHouseNumber(cleanCandidate)
            ) {
                return false
            }
            if (!AddressDisplayFormatter.doStreetNamesMatch(cleanCurrent, cleanCandidate)) {
                return false
            }
            val favoriteLockHeld = !lockedFavoriteId.isNullOrBlank()
            val nearDestination = distanceToDestinationMeters != null &&
                distanceToDestinationMeters.isFinite() &&
                distanceToDestinationMeters >= 0.0 &&
                distanceToDestinationMeters <= ARRIVAL_NUMBERED_STREET_HOLD_RADIUS_METERS
            if (isOriginInvalidated && !favoriteLockHeld && !nearDestination) {
                return false
            }
            val lowSpeedHold = if (isActiveNavigation) {
                speedMph.isFinite() && speedMph < ARRIVAL_NUMBERED_STREET_HOLD_MAX_SPEED_MPH
            } else {
                speedMph.isFinite() && speedMph <= AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH
            }
            return lowSpeedHold || favoriteLockHeld || nearDestination
        }

        /**
         * Pure-JVM reactive `IDEA-01` promoted Red-Light Camera computer combining confirmed
         * MRCD/GATSO hotspot anchors, resolved non-tombstoned `TRAFFIC_LIGHT` controls, enabled
         * `AutoMuteZoneEntity` filters, and explicit user demotions, stabilizing `updatedAtMs`
         * across unchanged recomputations.
         */
        internal fun computeIdea01PromotedRlcCamerasSnapshot(
            externalNodes: List<ExternalRoadControlNode>,
            learnedControls: List<LearnedRoadControlEntity>,
            encounters: List<AlertEncounter>,
            autoMuteZones: List<AutoMuteZoneEntity>,
            demotedEntries: List<DemotedRlcPromotionEntry>,
            existingPromoted: List<TrafficCamera> = emptyList(),
            nowMs: Long = System.currentTimeMillis(),
            isCancelled: () -> Boolean = { false }
        ): List<TrafficCamera> {
            if (isCancelled() || encounters.isEmpty() || (externalNodes.isEmpty() && learnedControls.isEmpty())) {
                return emptyList()
            }
            val mrcdCandidateEncounters = ArrayList<AlertEncounter>()
            for (idx in encounters.indices) {
                if ((idx and 0x3FF) == 0 && isCancelled()) return emptyList()
                val enc = encounters[idx]
                if (LockoutEngine.isMrcdOrGatsoBand(enc.band)) {
                    mrcdCandidateEncounters.add(enc)
                }
            }
            if (mrcdCandidateEncounters.isEmpty()) return emptyList()
            val enabledMuteZones = autoMuteZones.filter { it.enabled }
            val hotspots = RoadControlLearningEngine.clusterConfirmedMrcdHotspots(
                encounters = mrcdCandidateEncounters,
                enabledAutoMuteZones = enabledMuteZones,
                isCancelled = isCancelled
            )
            if (hotspots.isEmpty() || isCancelled()) return emptyList()
            val prefilteredExternalNodes = RoadControlLearningEngine.prefilterTrafficLightNodesNearMrcdHotspots(
                externalNodes = externalNodes,
                hotspots = hotspots
            )
            if (prefilteredExternalNodes.isEmpty() && learnedControls.isEmpty()) {
                return emptyList()
            }
            val resolvedControls = RoadControlLearningEngine.resolveEffectiveRoadControls(
                externalNodes = prefilteredExternalNodes,
                localOverrides = learnedControls,
                trafficCameras = emptyList(),
                isCancelled = isCancelled
            )
            if (resolvedControls.isEmpty() || isCancelled()) return emptyList()
            val rawPromoted = RoadControlLearningEngine.resolveIdea01PromotedRlcCameras(
                resolvedControls = resolvedControls,
                mrcdHotspots = hotspots,
                demotedEntries = demotedEntries,
                nowMs = nowMs
            )
            if (isCancelled()) return emptyList()
            if (rawPromoted.isEmpty() || existingPromoted.isEmpty()) return rawPromoted
            val existingById = existingPromoted.associateBy { it.id }
            return rawPromoted.map { candidate ->
                val prior = existingById[candidate.id]
                if (prior != null &&
                    prior.type == candidate.type &&
                    prior.lat == candidate.lat &&
                    prior.lng == candidate.lng &&
                    prior.bearingDeg == candidate.bearingDeg &&
                    prior.roadName == candidate.roadName &&
                    prior.source == candidate.source &&
                    prior.mrcdVerified == candidate.mrcdVerified &&
                    prior.promotedFromRoadControlId == candidate.promotedFromRoadControlId
                ) {
                    candidate.copy(updatedAtMs = prior.updatedAtMs)
                } else {
                    candidate
                }
            }
        }

        /**
         * Pure-JVM detector activity check returning `true` when an active live (non-ghost-tail,
         * non-junked, non-BSM, non-locked-out) MRCD or GATSO RF bogey is currently present and
         * not suppressed by GPS-loss/garage mute.
         */
        internal fun hasLiveActiveMrcdOrGatsoBogey(
            activeRadarAlert: UnidenAlert?,
            trackedBogeys: List<TrackedBogey> = emptyList(),
            isGpsLossRadarMuteActive: Boolean = false
        ): Boolean {
            if (isGpsLossRadarMuteActive) return false
            if (activeRadarAlert != null &&
                !activeRadarAlert.isGhostTail &&
                !activeRadarAlert.isJunked &&
                LockoutEngine.isMrcdOrGatsoBand(activeRadarAlert.band)
            ) {
                return true
            }
            return trackedBogeys.any { bogey ->
                !bogey.isJunked &&
                    bogey.status != BogeyTelemetryStatus.BSM &&
                    bogey.status != BogeyTelemetryStatus.LOCKED_OUT &&
                    LockoutEngine.isMrcdOrGatsoBand(bogey.band)
            }
        }

        internal const val GPS_MEMORY_UPDATE_MIN_DISTANCE_METERS: Double = 500.0
        internal const val GPS_DISK_PERSIST_MIN_DISTANCE_METERS: Double = 5_000.0
        internal const val GPS_DISK_PERSIST_MIN_INTERVAL_MS: Long = 300_000L

        /**
         * Pure-JVM disk persistence throttle for `lastValidGpsLat` and `lastValidGpsLng` (`5 km` / `5 min`):
         * - Returns `true` on the first valid fix when `prevDiskLat == null || prevDiskLng == null`.
         * - Returns `true` when elapsed monotonic time `>= minIntervalMs` or the clock wrapped (`nowElapsedMs < prevDiskPersistElapsedMs`).
         * - Returns `true` when Haversine distance from `(prevDiskLat, prevDiskLng)` is `>= minDistanceMeters`.
         */
        internal fun shouldPersistLastValidGpsFixToDisk(
            prevDiskLat: Double?,
            prevDiskLng: Double?,
            prevDiskPersistElapsedMs: Long,
            newLat: Double,
            newLng: Double,
            nowElapsedMs: Long,
            minDistanceMeters: Double = 5_000.0,
            minIntervalMs: Long = 300_000L
        ): Boolean {
            if (!newLat.isFinite() || !newLng.isFinite()) return false
            if (newLat !in -90.0..90.0 || newLng !in -180.0..180.0) return false
            if (abs(newLat) < 1e-5 && abs(newLng) < 1e-5) return false
            if (prevDiskLat == null || prevDiskLng == null ||
                !prevDiskLat.isFinite() || !prevDiskLng.isFinite()
            ) {
                return true
            }
            val elapsedMs = nowElapsedMs - prevDiskPersistElapsedMs
            if (minIntervalMs <= 0L || elapsedMs < 0L || elapsedMs >= minIntervalMs) {
                return true
            }
            val safeMinDist = if (minDistanceMeters.isFinite()) minDistanceMeters else 5_000.0
            if (safeMinDist <= 0.0) return true
            val distanceMeters = AheadFilter.haversineMeters(
                LatLngPoint(prevDiskLat, prevDiskLng),
                LatLngPoint(newLat, newLng)
            )
            return distanceMeters >= safeMinDist
        }

        /**
         * Pure-JVM semantic equivalence check for [AutoMuteZoneEntity] lists (`C2-OPT-16`):
         * compares list size and element-wise equality across all rule fields while ignoring
         * hit-count and match-timestamp touches (`hitCount = 0, lastMatchedAtMs = 0L`).
         */
        fun haveEquivalentActiveMuteZoneSemantics(
            a: List<AutoMuteZoneEntity>,
            b: List<AutoMuteZoneEntity>
        ): Boolean {
            if (a === b) return true
            if (a.size != b.size) return false
            for (i in a.indices) {
                val za = a[i]
                val zb = b[i]
                if (za === zb) continue
                if (za.copy(hitCount = 0, lastMatchedAtMs = 0L) !=
                    zb.copy(hitCount = 0, lastMatchedAtMs = 0L)
                ) {
                    return false
                }
            }
            return true
        }

        /**
         * Pure-JVM semantic equivalence check for [GpsLossZone] lists (`C2-OPT-16`):
         * compares list size and element-wise geofence-relevant attributes while ignoring
         * trigger-touch counters (`hitCount = 0, lastTriggeredAtMs = 0L`).
         */
        fun haveEquivalentGpsLossZoneSemantics(
            a: List<GpsLossZone>,
            b: List<GpsLossZone>
        ): Boolean {
            if (a === b) return true
            if (a.size != b.size) return false
            for (i in a.indices) {
                val za = a[i]
                val zb = b[i]
                if (za === zb) continue
                if (za.copy(hitCount = 0, lastTriggeredAtMs = 0L) !=
                    zb.copy(hitCount = 0, lastTriggeredAtMs = 0L)
                ) {
                    return false
                }
            }
            return true
        }

        /**
         * Pure-JVM reactive heatmap encounter filter and cluster builder (`C2-AUD-10`):
         * filters out BSM, junked, moving-follow, and sub-threshold (`<= weakSignalThresholdTen`)
         * encounters, applies active geofence mute zones via
         * [AutoMuteIntelligenceEngine.filterUnmutedRadarEncounters] (keeping Ka, Laser, and POP
         * strictly exempt), and preserves raw encounters in `first` for `IDEA-01` MRCD->RLC promotion.
         */
        fun computeReactiveHeatmapSnapshot(
            rawEncounters: List<AlertEncounter>,
            zones: List<AutoMuteZoneEntity>,
            weakSignalThresholdTen: Int
        ): Triple<List<AlertEncounter>, List<AlertEncounter>, List<HeatMapCluster>> {
            val clean = rawEncounters.filter {
                !it.isBsmFlagged &&
                    !it.isJunked &&
                    !it.isMovingFollowSource &&
                    it.peakStrengthTen > weakSignalThresholdTen
            }
            val unmuted = AutoMuteIntelligenceEngine.filterUnmutedRadarEncounters(
                clean,
                zones
            )
            return Triple(rawEncounters, clean, HeatmapClusterEngine.buildClusters(unmuted))
        }

        /**
         * Bounded, thread-safe cooldown tracker (`C2-OPT-14`) capping per-key timestamps at
         * [maxEntries] (default `64`) and performing atomic check-and-stamp acquisition under an
         * internal monitor lock.
         */
        class BoundedCooldownTracker(
            maxEntries: Int = DEFAULT_BOUNDED_COOLDOWN_MAX_ENTRIES
        ) {
            val maxEntries: Int = maxEntries.coerceAtLeast(1)
            private val lock = Any()
            private val entries = object : LinkedHashMap<String, Long>(16, 0.75f, false) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, Long>?
                ): Boolean = size > this@BoundedCooldownTracker.maxEntries
            }

            fun tryAcquire(key: String, nowMs: Long, cooldownMs: Long): Boolean {
                synchronized(lock) {
                    val prevMs = entries[key]
                    if (prevMs == null || cooldownMs <= 0L) {
                        entries.remove(key)
                        entries[key] = nowMs
                        return true
                    }
                    val elapsedMs = nowMs - prevMs
                    return if (elapsedMs < 0L || elapsedMs >= cooldownMs) {
                        entries.remove(key)
                        entries[key] = nowMs
                        true
                    } else {
                        false
                    }
                }
            }

            fun lastTimestampMs(key: String): Long? =
                synchronized(lock) { entries[key] }

            fun size(): Int =
                synchronized(lock) { entries.size }

            fun clear() {
                synchronized(lock) { entries.clear() }
            }
        }

        /**
         * Pure-JVM bounded inserter (`C2-OPT-14`) storing [record] under [anchorStorageKey]
         * (removing any superseded [matchedOldKey]) and evicting oldest entries by `recordedAtMs`
         * so [records] never exceeds [maxEntries] (`128`).
         */
        internal fun putBoundedAutoLockoutMovementRecord(
            records: MutableMap<String, AutoLockoutPassMovementRecord>,
            anchorStorageKey: String,
            record: AutoLockoutPassMovementRecord,
            matchedOldKey: String? = null,
            maxEntries: Int = MAX_AUTO_LOCKOUT_MOVEMENT_SIGNATURES
        ) {
            val safeMax = maxEntries.coerceAtLeast(1)
            if (matchedOldKey != null && matchedOldKey != anchorStorageKey) {
                records.remove(matchedOldKey)
            }
            records.remove(anchorStorageKey)
            records[anchorStorageKey] = record
            while (records.size > safeMax) {
                var oldestKey: String? = null
                var oldestRecordedAtMs = Long.MAX_VALUE
                for ((k, v) in records) {
                    if (oldestKey == null || v.recordedAtMs < oldestRecordedAtMs) {
                        oldestKey = k
                        oldestRecordedAtMs = v.recordedAtMs
                    }
                }
                if (oldestKey != null) {
                    records.remove(oldestKey)
                } else {
                    break
                }
            }
        }

        /**
         * Pure-JVM predictive-hotspot log dedupe gate (`C2-OPT-14`) ensuring a given [hotspotId]
         * is logged at most once per [cooldownMs] (`300_000L` ms) approach window.
         */
        internal fun shouldAnnounceHotspot(
            lastAnnouncedId: String?,
            lastAnnouncedAtMs: Long,
            hotspotId: String,
            nowMs: Long,
            cooldownMs: Long = HOTSPOT_ANNOUNCE_COOLDOWN_MS
        ): Boolean {
            if (hotspotId.isBlank()) return false
            if (lastAnnouncedId.isNullOrBlank() || lastAnnouncedId != hotspotId) return true
            if (lastAnnouncedAtMs <= 0L || cooldownMs <= 0L) return true
            val elapsedMs = nowMs - lastAnnouncedAtMs
            return elapsedMs < 0L || elapsedMs > cooldownMs
        }

        /**
         * Pure-JVM duplicate-write filter (`C2-AUD-08`) returning `true` when [candidate] differs
         * from [lastPersisted] and should be persisted to DataStore, or `false` when the exact
         * `(trip1, trip2)` bucket pair was already persisted most recently on the serial lane.
         */
        internal fun shouldPersistTelemetryBucketPair(
            lastPersisted: Pair<TelemetryGaugeBucket, TelemetryGaugeBucket>?,
            candidate: Pair<TelemetryGaugeBucket, TelemetryGaugeBucket>
        ): Boolean = lastPersisted != candidate

        /**
         * Pure-JVM attempt-stamp gate (`C2-AUD-09`) advancing [previousLastAttemptAtMs] to [nowMs]
         * only for non-manual (`!forceRefresh`) weekly road-control syncs after a non-null download
         * center is resolved (`hasResolvedCenter == true`).
         */
        internal fun resolveNextWeeklyRoadControlAttemptAtMs(
            previousLastAttemptAtMs: Long,
            nowMs: Long,
            forceRefresh: Boolean,
            hasResolvedCenter: Boolean
        ): Long {
            return if (!forceRefresh && hasResolvedCenter) {
                nowMs
            } else {
                previousLastAttemptAtMs
            }
        }

        /**
         * Pure-JVM single-pass counter (`C2-OPT-15`) tallying `(trafficLightCount, stopSignCount)`
         * across [nodes] without dual list passes.
         */
        internal fun countRoadControlsByType(
            nodes: List<ExternalRoadControlNode>
        ): Pair<Int, Int> {
            var lightCount = 0
            var stopCount = 0
            for (i in nodes.indices) {
                when (nodes[i].controlType) {
                    RoadControlType.TRAFFIC_LIGHT -> lightCount++
                    RoadControlType.STOP_SIGN -> stopCount++
                }
            }
            return lightCount to stopCount
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var adapterCoordinator: RadarAdapterCoordinator
    private val bleManager: UnidenR8BleManager get() = adapterCoordinator.bleManager
    private val unidenCoordinator: UnidenTelemetryCoordinator get() = adapterCoordinator.telemetryCoordinator
    private lateinit var sabreClient: SabreClient
    private lateinit var audioManager: AlertAudioManager
    private lateinit var settingsStore: SettingsStore
    private lateinit var tripSummaryStore: TripSummaryStore
    private lateinit var recentDestinationsStore: RecentDestinationsStore
    private lateinit var alertDbRepository: AlertDatabaseRepository
    private lateinit var voiceCoordinator: VoiceCommandCoordinator
    private lateinit var notificationHelper: ServiceNotificationHelper
    private lateinit var locationController: LocationTrackingController
    private lateinit var pollingCoordinator: BackgroundPollingCoordinator
    private lateinit var breadcrumbRepository: RouteBreadcrumbRepository
    private lateinit var trafficCameraRepository: TrafficCameraRepository
    private lateinit var roadControlLearningEngine: RoadControlLearningEngine
    private lateinit var radarDb: RadarAlertDatabase
    private lateinit var vehicleProfileMonitor: VehicleProfileMonitor

    private val speedEnricher = LocationSpeedEnricher()
    private val tripTracker = TripSessionTracker()
    private val speedLimitProvider = SpeedLimitProvider()
    private val pollingPolicy = AdaptivePollingPolicy()
    private val locationDrivingModeClassifier = LocationDrivingModeClassifier()
    private val passedAlertTracker = PassedAlertTracker()
    private val gpsSignalLossMonitor = GpsSignalLossMonitor()
    private val performanceEngine = PerformanceTelemetryEngine()
    private val speedSourceArbitrator = SpeedSourceArbitrator()
    private val imuMotionTracker = ImuMotionTracker()
    private val deadReckoningEngine = TunnelDeadReckoningEngine(imuMotionTracker)
    @Volatile
    private var lastHealthyCarHardwareLocAtMs: Long = 0L
    private val telemetryLogRepository: TelemetryLogRepository by lazy {
        TelemetryLogRepository(applicationContext) { stats ->
            RadarAppState.updateTelemetryLogStorageStats(stats)
        }
    }
    private val telemetryPersistDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val telemetryPersistMutex = Mutex()
    @Volatile
    private var lastPersistedTelemetryBuckets: Pair<TelemetryGaugeBucket, TelemetryGaugeBucket>? = null
    private val telemetryGaugeTracker = TelemetryGaugeTracker(
        onStateChanged = { snapshot ->
            if (!RadarAppState.isSimulationLoopActive.value && !SelfModeDriveReplayEngine.isSyntheticReplayActive()) {
                RadarAppState.updateTelemetryGaugeState(snapshot)
                val allowColdStartBaroAltitude = deadReckoningEngine.isAnyColdStartDrActive() && hasAltitudeAccuracyLock
                if ((deadReckoningEngine.isColdStartParkedPinActive() && !allowColdStartBaroAltitude) || !hasAltitudeAccuracyLock) {
                    if (lastAltitudeFeet != null) {
                        lastAltitudeFeet = null
                        RadarAppState.updateCanonicalAltitudeMsl(null)
                        publishFreeDriveLocationInfo(System.currentTimeMillis())
                    }
                } else if (snapshot.isAltitudeLocked && snapshot.currentAltitudeMeters != null) {
                    val fusedFeet = (snapshot.currentAltitudeMeters * 3.2808399).roundToInt()
                    RadarAppState.updateCanonicalAltitudeMsl(snapshot.currentAltitudeMeters)
                    if (fusedFeet != lastAltitudeFeet) {
                        lastAltitudeFeet = fusedFeet
                        publishFreeDriveLocationInfo(System.currentTimeMillis())
                    }
                }
            }
        },
        onDownsampledSample = { sample ->
            if (!RadarAppState.isSimulationLoopActive.value && !SelfModeDriveReplayEngine.isSyntheticReplayActive()) {
                telemetryLogRepository.enqueueSample(sample)
            }
        },
        onTripSlotsRolledOver = { t1, t2, windows ->
            if (!RadarAppState.isSimulationLoopActive.value && !SelfModeDriveReplayEngine.isSyntheticReplayActive()) {
                telemetryLogRepository.enqueueTripPeakMetadata(t1, t2, windows)
                enqueueTelemetryBucketsPersist(t1, t2)
            }
        }
    )
    private val ambientWeatherRepository = AmbientWeatherRepository()
    private val avgSpeedTracker: AverageSpeedZoneTracker get() = RadarAppState.averageSpeedZoneTracker
    private var telemetryGaugeWatchdogJob: Job? = null

    @Volatile private var currentPollingState = PollingModeState()
    @Volatile private var currentDrivingProfile: DrivingEnvironmentProfile =
        LocationDrivingModeClassifier.profileFor(DrivingEnvironmentMode.CITY, "City road")
    private var lastSettingsSnapshot: com.example.state.RadarHudSettings = RadarAppState.settings.value

    @Volatile private var cachedAutoMuteZones: List<AutoMuteZoneEntity> = emptyList()
    @Volatile private var cachedLockoutRules: List<GeoLockoutRule> = emptyList()
    @Volatile private var cachedRejectedSuggestions: List<RejectedSuggestionEntity> = emptyList()
    @Volatile private var lastValidHeadingDeg: Double? = null
    private val lastMrcdConfirmPersistByZoneMs = BoundedCooldownTracker(maxEntries = 64)
    private val lastMrcdSuggestionLogByKeyMs = BoundedCooldownTracker(maxEntries = 64)
    private val lockoutCandidates = mutableListOf<LockoutEngine.LockoutCandidate>()
    private val autoLockoutPassMovementBySignature =
        LinkedHashMap<String, AutoLockoutPassMovementRecord>(32, 0.75f, false)
    @Volatile private var autoLockoutOdometerMeters: Double = 0.0
    @Volatile private var lastAutoLockoutOdometerPoint: LatLngPoint? = null
    @Volatile private var cachedRawEncountersForIdea01: List<AlertEncounter> = emptyList()
    @Volatile private var cachedLearnedRoadControlEntities: List<LearnedRoadControlEntity> = emptyList()
    @Volatile private var cachedEncounters: List<AlertEncounter> = emptyList()
    @Volatile private var cachedClusters: List<HeatMapCluster> = emptyList()
    @Volatile private var cachedGpsLossZones: List<GpsLossZone> = emptyList()
    @Volatile private var cachedTrafficCameras: List<TrafficCamera> = emptyList()
    @Volatile private var lastUnfilteredSabreAlerts: List<RoadAlert> = emptyList()
    private var currentTripSessionId: String = UUID.randomUUID().toString()
    @Volatile private var breadcrumbTripSessionId: String = currentTripSessionId
    @Volatile private var explicitTripEndPending: Boolean = false
    private val hotspotAnnounceLock = Any()
    private var lastHotspotAnnouncedId: String? = null
    private var lastHotspotAnnouncedAtMs: Long = 0L
    private val cameraAnnounceLock = Any()
    private var lastCameraAnnouncedId: String? = null
    private var lastCameraAnnouncedAtMs: Long = 0L
    private val serviceRouteProjectionLock = Any()
    @Volatile private var activeServiceRouteProjectionCache: RouteProjectionCache? = null
    @Volatile private var lastActiveOrArrivedDestinationPoint: LatLngPoint? = null
    private val ignoredStopSignsIoLock = Any()
    private var pendingIgnoredStopSignsSnapshot: List<IgnoredStopSignEntry>? = null
    private var ignoredStopSignsPersistWorkerActive: Boolean = false
    private var ignoredStopSignsGeneration: Long = 0L
    private var ignoredStopSignsPersistJob: Job? = null
    @Volatile private var lastLiveMrcdRfSeenAtMs: Long = 0L
    @Volatile private var lastLiveMrcdRfPoint: LatLngPoint? = null
    private var lastSpatialEvalAtMs: Long = 0L
    private var lastThreatSegmentsSig: Long = 0L
    private var lastThreatSegmentsRouteRef: List<LatLngPoint>? = null
    private var lastAvgSpeedWarningZoneId: String? = null
    private var lastSabreHistorySig: Int = 0
    private var lastSabreHistoryRecordMs: Long = 0L
    private var lastKnownStreet: String = ""
    private var lastKnownCity: String = ""
    private var lastKnownState: String = ""
    private var lastActiveSnappedStreetKey: String = ""
    @Volatile private var lastResolvedRoadUseTags: List<String> = emptyList()
    private val streetSwitchDebouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()
    private val freeDriveGeocodeAnchorTracker = AddressDisplayFormatter.FreeDriveReverseGeocodeAnchorTracker()
    private var committedStreetBearingDeg: Double? = null
    private var lastDebouncedActiveStepIndex: Int? = null
    private var lastObservedActiveNavStepIndex: Int? = null
    private var lastObservedActiveNavPlanRef: com.example.state.OpenRoutePlan? = null
    private var movingParallelCandidateKey: String = ""
    private var movingParallelCandidateTicks: Int = 0
    private var lastRejectedParallelStreetKey: String = ""
    private var favoriteStreetLockState: FavoriteStreetLockState = FavoriteStreetLockState()
    private var garageLockedRoadName: String? = null
    private var lastResidentialGeocodeAtMs: Long = 0L
    private var lastResidentialGeocodeLocation: Location? = null
    @Volatile private var lastTurnGeocodeResetAtMs: Long = 0L
    @Volatile private var phoneGnssSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
    @Volatile private var carLocSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
    @Volatile private var detectorGpsSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
    @Volatile private var detectorGpsLostSinceMs: Long = 0L
    @Volatile private var lastRawPhoneGnssFixAtMs: Long = 0L
    @Volatile private var lastRawPhoneGnssAccuracyMeters: Float = Float.NaN
    @Volatile private var lastRawPhoneGnssLat: Double = Double.NaN
    @Volatile private var lastRawPhoneGnssLng: Double = Double.NaN
    @Volatile private var lastRawPhoneGnssSpeedMph: Double = Double.NaN
    @Volatile private var lastRawCarLocFixAtMs: Long = 0L
    @Volatile private var lastRawCarLocAccuracyMeters: Float = Float.NaN
    @Volatile private var lastSolidLockExitGatePassedAtMs: Long = 0L
    @Volatile private var activeGarageMuteAnchorPoint: LatLngPoint? = null
    @Volatile private var lastGarageMuteHoldoffLogAtMs: Long = 0L
    @Volatile private var lastGarageMuteHoldoffReasonKey: String = ""
    private val garageMuteDiagnosticLogLock = Any()
    private val garageMuteDiagnosticLastEmitByKey = LinkedHashMap<String, Long>(16, 0.75f, true)
    @Volatile private var gnssStatusRegistered: Boolean = false
    @Volatile private var lastGnssSatellitesUsedInFix: Int = 0
    @Volatile private var lastGnssStatusAtMs: Long = 0L
    @Volatile private var indoorGnssSatelliteLossSinceMs: Long = 0L
    private val gnssStatusCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            val nowMs = System.currentTimeMillis()
            var usedInFixCount = 0
            for (i in 0 until status.satelliteCount) {
                if (status.usedInFix(i)) {
                    usedInFixCount++
                }
            }
            lastGnssSatellitesUsedInFix = usedInFixCount
            lastGnssStatusAtMs = nowMs
            if (usedInFixCount >= GpsSignalLossMonitor.GNSS_MIN_SATELLITES_FOR_OUTDOOR_LOCK) {
                indoorGnssSatelliteLossSinceMs = 0L
            } else if (indoorGnssSatelliteLossSinceMs == 0L) {
                indoorGnssSatelliteLossSinceMs = nowMs
            }
        }
    }
    private var wasAboveResidentialSpeedThreshold: Boolean = false
    private var lastAltitudeFeet: Int? = null
    private var hasAltitudeAccuracyLock: Boolean = false
    private var lastGpsLossMuteAnnouncedZoneId: String? = null
    private var lastGarageMuteBleTxAtMs: Long = 0L
    private var lastGarageMuteBleTxZoneId: String? = null
    private val gpsPersistLock = Any()
    private var lastPersistedGpsLat: Double? = null
    private var lastPersistedGpsLng: Double? = null
    private var lastDiskPersistedGpsLat: Double? = null
    private var lastDiskPersistedGpsLng: Double? = null
    private var lastDiskPersistElapsedMs: Long = 0L
    private var dirtyUnpersistedGpsFix: Pair<Double, Double>? = null
    @Volatile private var lastSteadyApproachBearingDeg: Float? = null
    @Volatile private var lastSolidGpsLocation: Location? = null
    @Volatile private var activeVehicleSessionOpen: Boolean = false
    @Volatile private var activeVehicleSessionProfileId: String? = null
    @Volatile private var coldStartEvaluatedForSessionVehicleId: String? = null
    @Volatile private var sessionHadSolidGpsLock: Boolean = false
    @Volatile private var lastSavedPinVehicleId: String? = null
    @Volatile private var lastSavedPinAtMs: Long = 0L
    private val postVehicleDisconnectLock = Any()
    @Volatile private var trackedPostDisconnectRoutePlaceId: String? = null
    @Volatile private var hadVehicleTransportForActiveRoute: Boolean = false
    @Volatile private var postVehicleDisconnectSinceMs: Long? = null
    @Volatile private var hasAutoEndedCurrentPostDisconnectWindow: Boolean = false
    private var postVehicleDisconnectAutoEndJob: Job? = null

    private var commandCollectorJob: Job? = null
    private var aiTaggingJob: Job? = null
    private var instantMuteTimerJob: Job? = null
    private var gpsWatchdogJob: Job? = null
    private var deadReckoningJob: Job? = null
    private var drReconcileJob: Job? = null
    private var residentialGeocodeJob: Job? = null
    private data class PendingBreadcrumbFix(
        val location: Location,
        val speedMph: Double,
        val nowMs: Long,
        val isDeadReckoned: Boolean,
        val tripSessionId: String,
        val allowDeadReckoningPose: Boolean = false
    )

    private var breadcrumbRefreshJob: Job? = null
    private var arrivalBreadcrumbCutoffJob: Job? = null
    private val pendingBreadcrumbLock = Any()
    private val pendingBreadcrumbQueue = ArrayDeque<PendingBreadcrumbFix>()
    private var breadcrumbWorkerRunning: Boolean = false
    private var cameraRefreshJob: Job? = null
    private var roadControlTickJob: Job? = null
    private var roadControlRecomputeJob: Job? = null
    @Volatile private var lastRoadControlEvalAtMs: Long = 0L
    @Volatile private var mergedTrafficCamerasMemo: MergedTrafficCamerasMemo? = null
    @Volatile private var idea01PromotionRecomputeJob: Job? = null
    private var idea01TrailingDelayJob: Job? = null
    private val idea01RecomputeLock = Any()
    private var idea01RecomputeLastStartedAtMs: Long = 0L
    private var idea01RecomputeInFlight: Boolean = false
    private var idea01RecomputePendingTrailing: Boolean = false
    private var roadControlOsmRefreshJob: Job? = null
    @Volatile private var roadControlOsmRefreshIsManual: Boolean = false
    @Volatile private var lastWeeklyRoadControlAttemptAtMs: Long = 0L
    private var imuHealthyGnssSinceMs: Long = 0L
    @Volatile private var isShuttingDown = false
    private var carConnection: CarConnection? = null
    private val carConnectionObserver = Observer<Int> { connType ->
        when (connType) {
            CarConnection.CONNECTION_TYPE_NATIVE,
            CarConnection.CONNECTION_TYPE_PROJECTION -> {
                RadarAppState.onCarConnected()
            }
            CarConnection.CONNECTION_TYPE_NOT_CONNECTED -> {
                if (RadarAppState.carWasConnectedInSession.value) {
                    RadarAppState.onCarDisconnected()
                }
            }
        }
    }

    override fun onCreate() {
        isShuttingDown = false
        lastRoadControlEvalAtMs = 0L
        mergedTrafficCamerasMemo = null
        lastResolvedRoadUseTags = emptyList()
        lastObservedActiveNavStepIndex = null
        lastObservedActiveNavPlanRef = null
        freeDriveGeocodeAnchorTracker.reset()
        super.onCreate()
        RadarAppState.bindAppContext(applicationContext)
        runCatching { applicationContext.filesDir }
            .getOrNull()
            ?.let { filesDir -> AppActivityLogger.bindFilesDir(filesDir) }
        com.example.uniden.BlePacketLogger.init(applicationContext)
        notificationHelper = ServiceNotificationHelper(this)
        notificationHelper.createNotificationChannel()
        settingsStore = SettingsStore(this)
        tripSummaryStore = TripSummaryStore(this)
        recentDestinationsStore = RecentDestinationsStore(this)
        alertDbRepository = AlertDatabaseRepository.getInstance(this)
        radarDb = RadarAlertDatabase.getInstance(this)
        breadcrumbRepository = RouteBreadcrumbRepository(radarDb.routeBreadcrumbDao())
        trafficCameraRepository = TrafficCameraRepository(
            dao = radarDb.trafficCameraDao(),
            appContext = applicationContext
        )
        roadControlLearningEngine = RoadControlLearningEngine(this, alertDbRepository)
        sabreClient = SabreClient(this)
        audioManager = AlertAudioManager(this)
        voiceCoordinator = VoiceCommandCoordinator(this, serviceScope, audioManager)
        locationController = LocationTrackingController(
            context = this,
            scope = serviceScope,
            onLocationSample = { loc -> handleLocationUpdate(loc) },
            speedEnricher = speedEnricher
        )
        pollingCoordinator = BackgroundPollingCoordinator(
            scope = serviceScope,
            pollingPolicy = pollingPolicy,
            speedLimitProvider = speedLimitProvider,
            currentPollingStateProvider = { currentPollingState },
            onPollSabreOnce = { forceRefresh -> pollSabreOnce(forcePluginRefresh = forceRefresh) },
            onRefreshEnforcementRisk = { refreshEnforcementRiskState() },
            onRefreshThreatSegments = { refreshThreatSegmentsIfNeeded() },
            onRoadLimitResolved = { resolved -> handleTomTomRoadLimitResolved(resolved) },
            onAnnounceAerialPatrol = { target -> audioManager.speakAerialPatrolAlert(target) },
            lockedFavoriteIdProvider = { favoriteStreetLockState.lockedFavoriteId },
            lastDestinationPointProvider = { resolveActiveOrRecentArrivalDestinationPoint() },
            staleGarageStreetProvider = {
                garageLockedRoadName?.takeIf {
                    it.isNotBlank() && favoriteStreetLockState.lockedStreet.isNullOrBlank()
                }
            },
            handledByServiceDebounce = true
        )

        serviceScope.launch(Dispatchers.IO) {
            runCatching { alertDbRepository.ensureInitializedAndMigrated() }
            runCatching {
                val purgedCandidates = alertDbRepository.purgeStaleCandidateRoadControls()
                if (purgedCandidates > 0) {
                    RadarAppState.appendLog(
                        "ROAD CTRL",
                        "Purged $purgedCandidates legacy passive candidate road control(s)"
                    )
                }
            }
            runCatching {
                val (trail, rawCount) = breadcrumbRepository.loadAggregated7DayTrailWithCount()
                RadarAppState.updateBreadcrumbs7Day(trail, rawCount)
            }
            runCatching {
                OsmCameraSyncLogger.init(applicationContext)
            }
            runCatching {
                val cams = trafficCameraRepository.loadCachedCameras()
                cachedTrafficCameras = cams
                RadarAppState.updateTrafficCameras(cams)
            }
            val hydratedLastTripId = runCatching {
                settingsStore.hydrateServiceStartupMetadata()
            }.getOrNull()
            runCatching {
                val diskNodesOrNull = RoadControlLearningEngine.loadPersistedExternalNodesOrNull(
                    roadControlDiskCacheFile()
                )
                val liveCached = RadarAppState.cachedOsmRoadControls.value
                val mappedLive = if (liveCached.isNotEmpty()) {
                    liveCached.map { cached ->
                        ExternalRoadControlNode(
                            id = cached.id,
                            controlType = cached.controlType,
                            latitude = cached.latitude,
                            longitude = cached.longitude,
                            roadName = cached.roadName
                        )
                    }
                } else {
                    emptyList()
                }
                val startupNodes = when {
                    !diskNodesOrNull.isNullOrEmpty() && mappedLive.isNotEmpty() ->
                        RoadControlLearningEngine.mergeExternalRoadControlNodes(
                            existing = diskNodesOrNull,
                            incoming = mappedLive,
                            replaceExisting = false
                        )
                    !diskNodesOrNull.isNullOrEmpty() -> diskNodesOrNull
                    else -> mappedLive
                }
                val existingEngineNodes = roadControlLearningEngine.currentCachedExternalNodes()
                val mergedStartupNodes = when {
                    startupNodes.isNotEmpty() && existingEngineNodes.isNotEmpty() ->
                        RoadControlLearningEngine.mergeExternalRoadControlNodes(
                            existing = startupNodes,
                            incoming = existingEngineNodes,
                            replaceExisting = false
                        )
                    startupNodes.isNotEmpty() -> startupNodes
                    else -> existingEngineNodes
                }
                val hydratedAny = mergedStartupNodes.isNotEmpty()
                if (hydratedAny) {
                    roadControlLearningEngine.updateCachedExternalNodes(mergedStartupNodes)
                }
                roadControlLearningEngine.markExternalDiskCacheHydrated(diskNodesOrNull != null)
                val persistedIgnoredStops = RoadControlLearningEngine.loadIgnoredStopSigns(
                    ignoredStopSignsFile()
                )
                roadControlLearningEngine.hydrateIgnoredStopSignsIfEmpty(persistedIgnoredStops)
                val persistedDemotedPromotions = RoadControlLearningEngine.loadDemotedRlcPromotions(
                    demotedRlcPromotionsFile()
                )
                if (persistedDemotedPromotions.isNotEmpty() &&
                    RadarAppState.demotedRlcPromotions.value.isEmpty()
                ) {
                    RadarAppState.updateDemotedRlcPromotions(persistedDemotedPromotions)
                }
                val activeNodes = roadControlLearningEngine.currentCachedExternalNodes()
                val hydratedIgnoredStops = roadControlLearningEngine.currentIgnoredStopSigns()
                if (activeNodes.isNotEmpty()) {
                    val (lightCount, stopCount) = countRoadControlsByType(activeNodes)
                    SettingsStore.updateRoadControlCacheSyncState { current ->
                        if (current.isSyncing || current.totalCachedCount >= activeNodes.size) {
                            current
                        } else {
                            current.copy(
                                cachedTrafficLightCount = lightCount,
                                cachedStopSignCount = stopCount
                            )
                        }
                    }
                    if (hydratedAny || persistedIgnoredStops.isNotEmpty()) {
                        recomputeUpcomingRoadControlsNow()
                    }
                }
                if (activeNodes.isNotEmpty() || hydratedIgnoredStops.isNotEmpty()) {
                    val (tlCount, stopCount) = countRoadControlsByType(activeNodes)
                    val ignoredConfirmedCount = hydratedIgnoredStops.count { it.isConfirmedIgnored }
                    RadarAppState.appendLog(
                        "ROAD CTRL",
                        "Hydrated road-control cache: TL=$tlCount STOP=$stopCount Ignored=$ignoredConfirmedCount"
                    )
                }
                scheduleIdea01PromotedRlcRecompute()
            }
            runCatching {
                withContext(Dispatchers.Main.immediate) {
                    if (!isShuttingDown) {
                        val nowMs = System.currentTimeMillis()
                        maybeRunWeeklyWifiCameraRefreshAsync(RadarAppState.currentLocation.value, nowMs)
                        maybeRunWeeklyWifiRoadControlRefreshAsync(RadarAppState.currentLocation.value, nowMs)
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
            }
            runCatching {
                val runs = radarDb.performanceRunDao().getAllRuns().mapNotNull { it.toModel() }
                performanceEngine.setUseMetricUnits(RadarAppState.settings.value.useMetricUnits)
                performanceEngine.seedPersistedRuns(
                    runs = runs,
                    lastTripSessionId = hydratedLastTripId,
                    holdAsLastTrip = true
                )
                RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
            }
        }
        serviceScope.launch {
            alertDbRepository.observeLearnedRoadControls().collect { entities ->
                cachedLearnedRoadControlEntities = entities
                roadControlLearningEngine.updateCachedLearnedControls(entities)
                scheduleIdea01PromotedRlcRecompute()
                recomputeUpcomingRoadControlsNow()
            }
        }
        serviceScope.launch {
            var prevGpsLossZones: List<GpsLossZone>? = null
            alertDbRepository.observeGpsLossMuteZones().collect { entities ->
                val zones = entities.map { it.toModel() }
                val previous = prevGpsLossZones
                val geofenceChanged = previous == null ||
                    !haveEquivalentGpsLossZoneSemantics(previous, zones)
                prevGpsLossZones = zones
                cachedGpsLossZones = zones
                RadarAppState.updateGpsLossZones(zones)
                if (geofenceChanged) {
                    reevaluateGeofenceGarageMuteNow()
                }
            }
        }
        serviceScope.launch {
            var prevZones: List<AutoMuteZoneEntity>? = null
            alertDbRepository.autoMuteZonesFlow.collect { zones ->
                val previous = prevZones
                val equivalentSemantics = previous != null &&
                    haveEquivalentActiveMuteZoneSemantics(previous, zones)
                prevZones = zones
                cachedAutoMuteZones = zones
                cachedLockoutRules = zones.mapNotNull { it.toGeoLockoutRule() }
                if (!equivalentSemantics) {
                    scheduleIdea01PromotedRlcRecompute()
                    evaluateAndPublishStandaloneLockoutCue()
                }
            }
        }
        serviceScope.launch {
            alertDbRepository.rejectedSuggestionsFlow.collect { rejected ->
                cachedRejectedSuggestions = rejected
            }
        }
        serviceScope.launch {
            combine(
                alertDbRepository.allRadarEncountersFlow,
                alertDbRepository.autoMuteZonesFlow.distinctUntilChanged(
                    RadarForegroundService.Companion::haveEquivalentActiveMuteZoneSemantics
                ),
                RadarAppState.settings
                    .map { it.heatmapWeakSignalThresholdTen }
                    .distinctUntilChanged()
            ) { rawEncounters, zones, weakThreshold ->
                computeReactiveHeatmapSnapshot(
                    rawEncounters = rawEncounters,
                    zones = zones,
                    weakSignalThresholdTen = weakThreshold
                )
            }
                .flowOn(Dispatchers.Default)
                .collect { (rawEncounters, encounters, clusters) ->
                    cachedRawEncountersForIdea01 = rawEncounters
                    cachedEncounters = encounters
                    cachedClusters = clusters
                    scheduleIdea01PromotedRlcRecompute()
                    refreshEnforcementRiskState()
                    refreshThreatSegmentsIfNeeded()
                }
        }

        tripTracker.startSession(destination = RadarAppState.activeDestination.value?.name)
        RadarAppState.updateActiveTrip(tripTracker.snapshot())

        adapterCoordinator = RadarAdapterCoordinator(
            context = this,
            scope = serviceScope,
            settingsStore = settingsStore,
            audioManager = audioManager,
            tripTracker = tripTracker,
            speedSourceArbitrator = speedSourceArbitrator,
            isSimulationIsolationActive = { isSimulationIsolationActive() },
            cachedAutoMuteZonesProvider = { cachedAutoMuteZones },
            cachedLockoutRulesProvider = { cachedLockoutRules },
            onCompletedEncounter = { completed -> handleCompletedEncounter(completed) },
            onActiveRadarVisualChanged = {
                syncLiveMrcdRfTrackingAndCorroboratedPill()
                refreshEnforcementRiskState()
            },
            onEvaluateStandaloneLockoutCue = { evaluateAndPublishStandaloneLockoutCue() },
            onR8SpeedTelemetry = { r8Speed, r8Limit -> handleR8SpeedTelemetry(r8Speed, r8Limit) },
            onR8AltitudeTelemetry = { r8AltitudeMeters ->
                telemetryGaugeTracker.onDetectorAltitudeSample(r8AltitudeMeters)
            },
            onEvaluateLiveMrcdCameraConfirmation = { alert, loc, speedMph ->
                handleLiveMrcdCameraConfirmation(alert, loc, speedMph)
            }
        )
        adapterCoordinator.onLaserJammerStateChanged = { RadarAppState.updateLaserJammerState(it) }

        startCommandCollector()
        RadarAppState.setCommandCollectorAttached(true)
        RadarAppState.setServiceRunning(true)
        RadarAppState.appendLog("SERVICE", "RadarForegroundService started")
        drainPendingStartupNavigationCommands()

        // Check installed SABRE plugin availability on startup
        val detectedPkg = sabreClient.detectInstalledPlugin(forceRefresh = true)
        if (detectedPkg != null) {
            RadarAppState.updateSabreStatus(SabreStatus.PLUGIN_ACTIVE, detectedPkg)
            RadarAppState.appendLog("SABRE", "Detected plugin: $detectedPkg (initializing handshake)")
            serviceScope.launch {
                val ack = sabreClient.performHandshake(detectedPkg)
                RadarAppState.updateSabreDiagnostic(
                    if (ack) "Plugin IPC ready ($detectedPkg)"
                    else "$detectedPkg detected — tap Launch WZSabre if background IPC sleeps"
                )
            }
        } else {
            RadarAppState.updateSabreStatus(SabreStatus.IDLE, null)
            RadarAppState.updateSabreDiagnostic("No WZSabre plugin installed")
            RadarAppState.appendLog("SABRE", "No external SABRE plugin installed")
        }

        bleManager.refreshPairedDevices()
        NavigatorHolder.onSimulatedLocationListener = { simLoc ->
            serviceScope.launch { handleLocationUpdate(simLoc, fromSimulation = true) }
        }
        locationController.start()
        registerGnssStatusMonitorIfPermitted()
        NavigatorHolder.initializeInBackground(application)
        pollingCoordinator.startAllLoops()
        vehicleProfileMonitor = VehicleProfileMonitor(
            context = this,
            scope = serviceScope,
            settingsStore = settingsStore
        ).also { it.start() }
        if (isCarConnectionProviderAvailable(this)) {
            runCatching {
                carConnection = CarConnection(this).also { conn ->
                    conn.type.observeForever(carConnectionObserver)
                }
            }
        }
        startInstantMuteExpiryWatcher()
        startGpsSignalWatchdog()
        // IMU listeners register on demand during GNSS degradation, dropout, tunnel, or parking-garage proximity
        startDeadReckoningLoop()
        startTelemetryGaugeEngine()
        observeSharedStateFlows()
    }

    private fun syncTelemetryPeakGateContext(speedMphOverride: Double? = null) {
        val liveSpeedMph = speedMphOverride ?: RadarAppState.currentSpeedMph.value
        val isAaProjected = RadarAppState.carSessionActive.value
        val hasTrustedBtLink = hasActiveTrustedVehicleBluetoothLink(
            RadarAppState.connectedVehicleIdentity.value
        )
        telemetryGaugeTracker.updateVehicleDrivingContext(
            speedMph = liveSpeedMph,
            isAaProjected = isAaProjected,
            hasActiveVehicleBtLink = hasTrustedBtLink
        )
    }

    private fun evaluateTelemetrySensorLifecycle(nowMs: Long = System.currentTimeMillis()) {
        syncTelemetryPeakGateContext()
        if (RadarAppState.isSimulationLoopActive.value || SelfModeDriveReplayEngine.isSyntheticReplayActive()) {
            if (telemetryGaugeTracker.isSensorRegistered() ||
                telemetryGaugeTracker.snapshot().sensorsActive ||
                telemetryGaugeTracker.snapshot().currentCombinedG != 0.0
            ) {
                telemetryGaugeTracker.stopSensors()
                telemetryGaugeTracker.clearLiveMotionState()
            }
            return
        }
        val isDrivingSessionActive = RadarAppState.carSessionActive.value ||
            RadarAppState.connectedVehicleIdentity.value != null ||
            RadarAppState.activeDestination.value != null
        val isMoving = RadarAppState.currentSpeedMph.value >= TelemetryGaugeTracker.IDLE_MOVING_THRESHOLD_MPH
        telemetryGaugeTracker.evaluateSensorLifecycle(
            context = this,
            isDrivingSessionActive = isDrivingSessionActive,
            isMoving = isMoving,
            nowMs = nowMs
        )
    }

    private suspend fun persistTelemetryBucketsInSerialLane(
        trip1: TelemetryGaugeBucket,
        trip2: TelemetryGaugeBucket
    ) {
        if (!::settingsStore.isInitialized) return
        val candidate = trip1 to trip2
        telemetryPersistMutex.withLock {
            if (!shouldPersistTelemetryBucketPair(lastPersistedTelemetryBuckets, candidate)) {
                return@withLock
            }
            withContext(NonCancellable) {
                runCatching {
                    settingsStore.savePersistedTelemetryBuckets(trip1, trip2)
                }.onSuccess {
                    lastPersistedTelemetryBuckets = candidate
                }
            }
        }
    }

    private fun enqueueTelemetryBucketsPersist(
        trip1: TelemetryGaugeBucket,
        trip2: TelemetryGaugeBucket,
        nonCancellableFlush: Boolean = false
    ) {
        if (!::settingsStore.isInitialized) return
        if (nonCancellableFlush) {
            CoroutineScope(NonCancellable + telemetryPersistDispatcher).launch {
                persistTelemetryBucketsInSerialLane(trip1, trip2)
            }
        } else {
            serviceScope.launch(telemetryPersistDispatcher) {
                persistTelemetryBucketsInSerialLane(trip1, trip2)
            }
        }
    }

    private fun startTelemetryGaugeEngine() {
        val currentSettings = RadarAppState.settings.value
        telemetryGaugeTracker.syncSettings(
            slotMode = currentSettings.telemetrySlotMode,
            activeGauge = currentSettings.activeTelemetryGauge,
            tripMode = currentSettings.telemetryTripMode,
            showOnAndroidAuto = currentSettings.showTelemetryGaugeOnAuto,
            cometTailSeconds = currentSettings.gForceCometTailSeconds,
            calibrationLatOffsetG = currentSettings.gForceCalibrationLatOffset,
            calibrationLongOffsetG = currentSettings.gForceCalibrationLongOffset
        )
        serviceScope.launch(telemetryPersistDispatcher) {
            val (dsTrip1, dsTrip2) = telemetryPersistMutex.withLock {
                runCatching { settingsStore.getPersistedTelemetryBuckets() }
                    .onSuccess { persistedPair ->
                        if (lastPersistedTelemetryBuckets == null) {
                            lastPersistedTelemetryBuckets = persistedPair
                        }
                    }
                    .getOrDefault(
                        TelemetryGaugeBucket() to TelemetryGaugeBucket()
                    )
            }
            val peakState = runCatching { telemetryLogRepository.loadTripPeakStateSync() }
                .getOrDefault(TelemetryTripPeakState())
            val mergedTrip1 = TelemetryGaugeTracker.mergePersistedBucketWithMetadata(dsTrip1, peakState.trip1)
            val mergedTrip2 = TelemetryGaugeTracker.mergePersistedBucketWithMetadata(dsTrip2, peakState.trip2)
            telemetryGaugeTracker.seedPersistedBuckets(
                trip1 = mergedTrip1,
                trip2 = mergedTrip2,
                windows = peakState.windows
            )
            runCatching { telemetryLogRepository.refreshStatsSync() }
        }
        evaluateTelemetrySensorLifecycle()
        telemetryGaugeWatchdogJob?.cancel()
        telemetryGaugeWatchdogJob = serviceScope.launch {
            while (isActive) {
                delay(1_000L)
                val nowMs = System.currentTimeMillis()
                evaluateTelemetrySensorLifecycle(nowMs)
                if (!RadarAppState.isSimulationLoopActive.value && !SelfModeDriveReplayEngine.isSyntheticReplayActive()) {
                    telemetryGaugeTracker.tickAutoClear(nowMs)
                    telemetryGaugeTracker.consumeBucketsToPersist(force = false, nowMs = nowMs)?.let { (t1, t2) ->
                        telemetryLogRepository.enqueueTripPeakMetadata(
                            trip1 = t1,
                            trip2 = t2,
                            windows = telemetryGaugeTracker.currentTripSlotWindows()
                        )
                        enqueueTelemetryBucketsPersist(t1, t2)
                    }
                }
            }
        }
    }

    private fun observeSharedStateFlows() {
        serviceScope.launch {
            RadarAppState.navStepPreview.collect { step ->
                notificationHelper.updateNavigationNotification(step)
            }
        }
        serviceScope.launch {
            RadarAppState.activeNavigationState.collect { navState ->
                if (isSimulationIsolationActive() && !RadarAppState.isSimulationLoopActive.value) {
                    return@collect
                }
                val nowMs = System.currentTimeMillis()
                reconcileActiveNavStepTransitionIfNeeded(
                    location = RadarAppState.currentLocation.value,
                    speedMph = RadarAppState.currentSpeedMph.value,
                    nowMs = nowMs,
                    navState = navState,
                    triggerRoadControlRecompute = true
                )
            }
        }
        serviceScope.launch {
            RadarAppState.activeDestination.collect { dest ->
                if (dest != null && dest.lat.isFinite() && dest.lng.isFinite()) {
                    lastActiveOrArrivedDestinationPoint = LatLngPoint(dest.lat, dest.lng)
                }
                syncPostVehicleDisconnectNavigationState()
            }
        }
        serviceScope.launch(Dispatchers.IO) {
            var lastPersistedProfileId: String? = null
            var lastPersistedSoc: Float? = null
            var lastPersistedRolling: Double? = null
            var lastPersistedAtMs = 0L
            RadarAppState.evTelemetryState.collect { evState ->
                if (!evState.isElectricSourceActive) return@collect
                if (RadarAppState.isSimulationLoopActive.value ||
                    SelfModeDriveReplayEngine.isSyntheticReplayActive()
                ) {
                    return@collect
                }
                val profile = RadarAppState.activeVehicleProfile.value
                val hwIsElectric = RadarAppState.carHardwareIsElectric.value
                if (!profile.isResolvedElectricVehicle(hwIsElectric)) return@collect

                val liveSoc = evState.batteryPercent?.takeIf { it.isFinite() && it in 0f..100f }
                val liveRangeMiles = evState.currentRangeMiles?.takeIf { it.isFinite() && it > 0.0 }
                val observedRolling = if (liveSoc != null && liveSoc >= 1f && liveRangeMiles != null) {
                    com.example.state.EvRangeEstimator.blendRollingMilesPerPercent(
                        previousRolling = profile.evRollingMilesPerPercent,
                        observedMilesPerPercent = liveRangeMiles / liveSoc.toDouble()
                    )
                } else {
                    null
                }
                if (liveSoc == null && observedRolling == null) return@collect

                val nowMs = System.currentTimeMillis()
                val profileChanged = profile.id != lastPersistedProfileId
                val socChangedSignificantly = liveSoc != null &&
                    (lastPersistedSoc == null || kotlin.math.abs(liveSoc - lastPersistedSoc!!) >= 1.0f)
                val rollingChangedSignificantly = observedRolling != null &&
                    (lastPersistedRolling == null || kotlin.math.abs(observedRolling - lastPersistedRolling!!) >= 0.05)
                val intervalElapsed = (nowMs - lastPersistedAtMs) >= 60_000L
                if (!profileChanged && !socChangedSignificantly && !rollingChangedSignificantly && !intervalElapsed) {
                    return@collect
                }

                runCatching {
                    settingsStore.updateVehicleEvLearningState(
                        profileId = profile.id,
                        rollingMilesPerPercent = observedRolling,
                        lastKnownBatteryPercent = liveSoc,
                        updatedAtMs = nowMs,
                        carHardwareIsElectric = hwIsElectric
                    )
                }
                lastPersistedProfileId = profile.id
                if (liveSoc != null) lastPersistedSoc = liveSoc
                if (observedRolling != null) lastPersistedRolling = observedRolling
                lastPersistedAtMs = nowMs
            }
        }
        serviceScope.launch {
            var prevSimActive = RadarAppState.isSimulationLoopActive.value
            RadarAppState.isSimulationLoopActive.collect { simActive ->
                if (simActive) {
                    telemetryGaugeTracker.stopSensors()
                    telemetryGaugeTracker.clearLiveMotionState()
                    com.example.state.TelemetryRenderDataHub.clearLiveGForceMotion()
                } else if (prevSimActive) {
                    telemetryGaugeTracker.clearLiveMotionState()
                    com.example.state.TelemetryRenderDataHub.clearLiveGForceMotion()
                    RadarAppState.updateTelemetryGaugeState(telemetryGaugeTracker.snapshot())
                    evaluateTelemetrySensorLifecycle()
                }
                prevSimActive = simActive
            }
        }
        serviceScope.launch {
            var prevReplayRunning = SelfModeDriveReplayEngine.isRunning.value
            SelfModeDriveReplayEngine.isRunning.collect { replayRunning ->
                if (replayRunning) {
                    telemetryGaugeTracker.stopSensors()
                    telemetryGaugeTracker.clearLiveMotionState()
                    com.example.state.TelemetryRenderDataHub.clearLiveGForceMotion()
                } else if (prevReplayRunning) {
                    telemetryGaugeTracker.clearLiveMotionState()
                    com.example.state.TelemetryRenderDataHub.clearLiveGForceMotion()
                    RadarAppState.updateTelemetryGaugeState(telemetryGaugeTracker.snapshot())
                    evaluateTelemetrySensorLifecycle()
                }
                prevReplayRunning = replayRunning
            }
        }
        serviceScope.launch {
            RadarAppState.settings.collect { settings ->
                val prev = lastSettingsSnapshot
                lastSettingsSnapshot = settings
                val sLat = settings.lastValidGpsLat
                val sLng = settings.lastValidGpsLng
                if (sLat != null && sLng != null && sLat.isFinite() && sLng.isFinite()) {
                    synchronized(gpsPersistLock) {
                        if (lastPersistedGpsLat == null || lastPersistedGpsLng == null) {
                            lastPersistedGpsLat = sLat
                            lastPersistedGpsLng = sLng
                        }
                        if (lastDiskPersistedGpsLat == null || lastDiskPersistedGpsLng == null) {
                            lastDiskPersistedGpsLat = sLat
                            lastDiskPersistedGpsLng = sLng
                            lastDiskPersistElapsedMs = SystemClock.elapsedRealtime()
                        }
                    }
                }
                pollingCoordinator.onSettingsChanged(settings.enabledPoiCategories)
                if (settings.autoLockoutsEnabled != prev.autoLockoutsEnabled ||
                    settings.preferredR8Address != prev.preferredR8Address ||
                    settings.lastPairedBleUuid != prev.lastPairedBleUuid
                ) {
                    evaluateAndPublishStandaloneLockoutCue()
                }
                if (settings.wazeAlertFilters != prev.wazeAlertFilters) {
                    val loc = RadarAppState.currentLocation.value
                    if (loc != null) {
                        applyAheadFilterAndCheckAlerts(loc, lastUnfilteredSabreAlerts)
                    } else {
                        val filteredRaw = RadarAppState.rawSabreAlerts.value.filter {
                            settings.wazeAlertFilters.matches(it)
                        }
                        val filteredAhead = RadarAppState.filteredSabreAlerts.value.filter {
                            settings.wazeAlertFilters.matches(it)
                        }
                        RadarAppState.updateSabreAlerts(
                            raw = filteredRaw,
                            filtered = filteredAhead,
                            mode = RadarAppState.filterMode.value
                        )
                    }
                    refreshEnforcementRiskState()
                    refreshThreatSegmentsIfNeeded()
                }
                if (settings.riskScoreEnabled != prev.riskScoreEnabled) {
                    refreshEnforcementRiskState()
                    refreshThreatSegmentsIfNeeded()
                }
                if (settings.averageSpeedZonesEnabled != prev.averageSpeedZonesEnabled && !settings.averageSpeedZonesEnabled) {
                    avgSpeedTracker.clearZone()
                    lastAvgSpeedWarningZoneId = null
                    RadarAppState.updateAverageSpeedZone(com.example.state.AverageSpeedZoneState(active = false))
                }
                if (settings.autoR8ModeEnabled != prev.autoR8ModeEnabled) {
                    unidenCoordinator.syncAutomationState()
                }
                if (settings.adaptivePollingEnabled != prev.adaptivePollingEnabled ||
                    settings.sabrePollingIntervalSec != prev.sabrePollingIntervalSec
                ) {
                    val refreshed = pollingPolicy.onSpeedSample(
                        speedMph = RadarAppState.currentSpeedMph.value,
                        settings = settings
                    )
                    currentPollingState = refreshed
                    RadarAppState.updatePollingModeState(refreshed)
                    pollingCoordinator.wakeLoops()
                }
                if ((settings.showAircraftLayer && !prev.showAircraftLayer) ||
                    (settings.showTrafficLayer && !prev.showTrafficLayer)
                ) {
                    pollingCoordinator.wakeLoops()
                }
                if (settings.useMetricUnits != prev.useMetricUnits) {
                    performanceEngine.setUseMetricUnits(settings.useMetricUnits)
                    RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
                }
                if (settings.telemetrySlotMode != prev.telemetrySlotMode ||
                    settings.activeTelemetryGauge != prev.activeTelemetryGauge ||
                    settings.telemetryTripMode != prev.telemetryTripMode ||
                    settings.showTelemetryGaugeOnAuto != prev.showTelemetryGaugeOnAuto ||
                    settings.gForceCometTailSeconds != prev.gForceCometTailSeconds ||
                    settings.gForceCalibrationLatOffset != prev.gForceCalibrationLatOffset ||
                    settings.gForceCalibrationLongOffset != prev.gForceCalibrationLongOffset
                ) {
                    telemetryGaugeTracker.syncSettings(
                        slotMode = settings.telemetrySlotMode,
                        activeGauge = settings.activeTelemetryGauge,
                        tripMode = settings.telemetryTripMode,
                        showOnAndroidAuto = settings.showTelemetryGaugeOnAuto,
                        cometTailSeconds = settings.gForceCometTailSeconds,
                        calibrationLatOffsetG = settings.gForceCalibrationLatOffset,
                        calibrationLongOffsetG = settings.gForceCalibrationLongOffset
                    )
                    evaluateTelemetrySensorLifecycle()
                }
                if (settings.showRoadControlsEnabled != prev.showRoadControlsEnabled) {
                    if (!settings.showRoadControlsEnabled) {
                        RadarAppState.updateUpcomingRoadControls(emptyList())
                    } else {
                        recomputeUpcomingRoadControlsNow()
                        RadarAppState.currentLocation.value?.let { loc ->
                            maybeRefreshOsmRoadControlsAsync(loc, settings, System.currentTimeMillis())
                        }
                    }
                }
                if (settings.showBreadcrumbs7Day != prev.showBreadcrumbs7Day) {
                    clearPendingBreadcrumbQueue()
                    breadcrumbRepository.resetAnchor()
                    if (settings.showBreadcrumbs7Day) {
                        serviceScope.launch(Dispatchers.IO) {
                            runCatching {
                                val nowMs = System.currentTimeMillis()
                                val (trail, count) = breadcrumbRepository.loadAggregated7DayTrailWithCount(nowMs)
                                RadarAppState.updateBreadcrumbs7Day(trail, count)
                            }
                        }
                    }
                }
            }
        }
        serviceScope.launch {
            RadarAppState.routePoints.collect { points ->
                pollingCoordinator.onRoutePointsChanged(points)
                refreshThreatSegmentsIfNeeded()
                refreshEnforcementRiskState()
            }
        }
        serviceScope.launch {
            RadarAppState.favoriteDestinations.collect { favs ->
                val sig = favs.fold(favs.size) { acc, f -> 31 * acc + f.id.hashCode() }
                pollingCoordinator.onFavoritesChanged(sig)
            }
        }
        serviceScope.launch {
            RadarAppState.carHardwareSpeedSample.collect { sample ->
                applyCarHardwareSpeedSample(sample)
            }
        }
        serviceScope.launch {
            RadarAppState.carHardwareLocationSample.collect { sample ->
                if (isSimulationIsolationActive()) return@collect
                val receivedAtMs = System.currentTimeMillis()
                if (sample == null) {
                    lastHealthyCarHardwareLocAtMs = 0L
                    lastRawCarLocFixAtMs = 0L
                    lastRawCarLocAccuracyMeters = Float.NaN
                    carLocSolidLockStreak = GpsSignalLossMonitor.updateSolidLockSourceStreak(
                        previous = carLocSolidLockStreak,
                        isSolidNow = false,
                        nowMs = receivedAtMs
                    )
                    gpsSignalLossMonitor.recordSolidLockSourceTick(
                        source = GpsSignalLossMonitor.Companion.SolidLockSource.CAR_LOC,
                        rawIsSolid = false,
                        nowMs = receivedAtMs
                    )
                    return@collect
                }
                val loc = sample.location
                if (!loc.latitude.isFinite() || !loc.longitude.isFinite() ||
                    (loc.latitude == 0.0 && loc.longitude == 0.0)
                ) {
                    lastHealthyCarHardwareLocAtMs = 0L
                    lastRawCarLocFixAtMs = 0L
                    lastRawCarLocAccuracyMeters = Float.NaN
                    carLocSolidLockStreak = GpsSignalLossMonitor.updateSolidLockSourceStreak(
                        previous = carLocSolidLockStreak,
                        isSolidNow = false,
                        nowMs = receivedAtMs
                    )
                    gpsSignalLossMonitor.recordSolidLockSourceTick(
                        source = GpsSignalLossMonitor.Companion.SolidLockSource.CAR_LOC,
                        rawIsSolid = false,
                        nowMs = receivedAtMs
                    )
                    return@collect
                }
                if (loc.hasAccuracy() && !loc.accuracy.isFinite()) {
                    lastHealthyCarHardwareLocAtMs = 0L
                    lastRawCarLocFixAtMs = 0L
                    lastRawCarLocAccuracyMeters = Float.NaN
                    carLocSolidLockStreak = GpsSignalLossMonitor.updateSolidLockSourceStreak(
                        previous = carLocSolidLockStreak,
                        isSolidNow = false,
                        nowMs = receivedAtMs
                    )
                    gpsSignalLossMonitor.recordSolidLockSourceTick(
                        source = GpsSignalLossMonitor.Companion.SolidLockSource.CAR_LOC,
                        rawIsSolid = false,
                        nowMs = receivedAtMs
                    )
                    return@collect
                }
                val sampleTs = sample.updatedAtMs.takeIf { it in 1L..receivedAtMs } ?: receivedAtMs
                // Inspect raw pre-normalization CAR_LOC accuracy BEFORE normalizeCarLocAccuracyMeters
                // converts missing/0f accuracy to 12f so indoor INS 0f pings never qualify as solid.
                val rawCarLocIsSolid = loc.hasAccuracy() &&
                    loc.accuracy.isFinite() &&
                    loc.accuracy > 0f &&
                    loc.accuracy <= GpsSignalLossMonitor.GARAGE_SOLID_LOCK_MAX_ACCURACY_METERS
                val normalizedCarAccuracy = normalizeCarLocAccuracyMeters(
                    hasAccuracy = loc.hasAccuracy(),
                    accuracyMeters = if (loc.hasAccuracy()) loc.accuracy else null
                )
                val accuracyValid = isCarLocValidAccuracy(
                    hasAccuracy = true,
                    accuracyMeters = normalizedCarAccuracy
                )
                if (!accuracyValid) {
                    lastHealthyCarHardwareLocAtMs = 0L
                    lastRawCarLocFixAtMs = 0L
                    lastRawCarLocAccuracyMeters = Float.NaN
                    carLocSolidLockStreak = GpsSignalLossMonitor.updateSolidLockSourceStreak(
                        previous = carLocSolidLockStreak,
                        isSolidNow = false,
                        nowMs = sampleTs
                    )
                    gpsSignalLossMonitor.recordSolidLockSourceTick(
                        source = GpsSignalLossMonitor.Companion.SolidLockSource.CAR_LOC,
                        rawIsSolid = false,
                        nowMs = sampleTs
                    )
                    return@collect
                }
                lastRawCarLocFixAtMs = sampleTs
                lastRawCarLocAccuracyMeters = if (loc.hasAccuracy() &&
                    loc.accuracy.isFinite() &&
                    loc.accuracy > 0f
                ) {
                    loc.accuracy
                } else {
                    Float.NaN
                }
                val carHwMphNow = resolveCarHardwareSpeedMph(sampleTs)
                val liveGnssMphNow = resolveLiveGnssLockSpeedMph(sampleTs)
                val effectiveCarSpeedMph = listOfNotNull(
                    carHwMphNow?.takeIf { it.isFinite() },
                    liveGnssMphNow?.takeIf { it.isFinite() },
                    if (loc.hasSpeed() && loc.speed.isFinite() && loc.speed >= 0f) {
                        loc.speed * SpeedSourceArbitrator.MPS_TO_MPH
                    } else {
                        null
                    },
                    RadarAppState.currentSpeedMph.value.takeIf { it.isFinite() }
                ).maxOrNull()
                val alreadyLatchedNow = GpsSignalLossMonitor.isSavedGarageMuteActive(
                    RadarAppState.gpsLossMuteState.value
                )
                val inSavedGarageAtGarageSpeed = findMatchingSavedGarageZoneAtGarageSpeed(
                    lat = loc.latitude,
                    lng = loc.longitude,
                    effectiveSpeedMph = effectiveCarSpeedMph,
                    isAlreadyLatched = alreadyLatchedNow
                ) != null
                val rawDetectorLostInSavedGarage = inSavedGarageAtGarageSpeed &&
                    isRawDetectorGpsLostAtGarageSpeed(effectiveCarSpeedMph)
                val indoorSatLossInSavedGarage = inSavedGarageAtGarageSpeed &&
                    isIndoorPhoneGnssSatelliteLossActive(sampleTs, alreadyLatchedNow)
                val hasConfirmedOutdoorLock = computeHasConfirmedOutdoorSkyOrDepartureLock(sampleTs)
                val qualifiedCarLocSolid = GpsSignalLossMonitor.canQualifyOutdoorSolidLockTick(
                    source = GpsSignalLossMonitor.Companion.SolidLockSource.CAR_LOC,
                    rawIsSolid = rawCarLocIsSolid,
                    isDetectorGpsLostInSavedGarageZone = rawDetectorLostInSavedGarage,
                    isIndoorPhoneGnssSatelliteLossInSavedGarageZone = indoorSatLossInSavedGarage,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorLock
                )
                carLocSolidLockStreak = GpsSignalLossMonitor.updateSolidLockSourceStreak(
                    previous = carLocSolidLockStreak,
                    isSolidNow = qualifiedCarLocSolid,
                    nowMs = sampleTs
                )
                gpsSignalLossMonitor.recordSolidLockSourceTick(
                    source = GpsSignalLossMonitor.Companion.SolidLockSource.CAR_LOC,
                    rawIsSolid = rawCarLocIsSolid,
                    nowMs = sampleTs,
                    isDetectorGpsLostInSavedGarageZone = rawDetectorLostInSavedGarage,
                    isIndoorPhoneGnssSatelliteLossInSavedGarageZone = indoorSatLossInSavedGarage,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorLock
                )
                maybeReleaseGarageMuteForPerSourceSolidLock(sampleTs, hasConfirmedOutdoorLock)
                if (!deadReckoningEngine.isColdStartParkedPinActive()) {
                    lastHealthyCarHardwareLocAtMs = sampleTs
                }
                val promotedLoc = Location(loc).apply {
                    provider = CAR_HARDWARE_LOCATION_PROVIDER
                    accuracy = normalizedCarAccuracy
                }
                handleLocationUpdate(promotedLoc, fromSimulation = false)
            }
        }
        serviceScope.launch {
            var lastEvaluatedLimit: Int? = RadarAppState.speedLimitMph.value
            RadarAppState.speedLimitMph.collect { nextLimit ->
                if (nextLimit == lastEvaluatedLimit) return@collect
                lastEvaluatedLimit = nextLimit
                if (isSimulationIsolationActive()) return@collect
                val evalNowMs = System.currentTimeMillis()
                unidenCoordinator.reevaluateActiveAlertForSpeedOrLimitChange(
                    speedMph = RadarAppState.currentSpeedMph.value,
                    speedLimitMph = nextLimit,
                    cachedAutoMuteZones = cachedAutoMuteZones,
                    cachedLockoutRules = cachedLockoutRules,
                    nowMs = evalNowMs
                )
                syncCoordinatorMuteReasonLatch(evalNowMs)
            }
        }
        adapterCoordinator.startStateCollectors()
        serviceScope.launch {
            var previouslyActive = RadarAppState.carSessionActive.value
            if (previouslyActive) {
                onActiveVehicleSessionStarted(source = "ANDROID_AUTO_INITIAL")
                applyCarHardwareSpeedSample(RadarAppState.carHardwareSpeedSample.value)
            }
            syncPostVehicleDisconnectNavigationState()
            RadarAppState.carSessionActive.collect { active ->
                if (active && !previouslyActive) {
                    onActiveVehicleSessionStarted(source = "ANDROID_AUTO")
                    applyCarHardwareSpeedSample(RadarAppState.carHardwareSpeedSample.value)
                    vehicleProfileMonitor.refreshNow()
                    val connState = RadarAppState.unidenConnectionState.value
                    if (connState !is UnidenConnectionState.Connected &&
                        connState !is UnidenConnectionState.Connecting &&
                        connState !is UnidenConnectionState.Scanning
                    ) {
                        bleManager.startSessionDiscoveryScan(
                            preferredAddress = RadarAppState.settings.value.preferredR8Address,
                            resetSessionConnectedFlag = !bleManager.wasDetectorConnectedThisSession()
                        )
                    }
                } else if (!active && previouslyActive) {
                    onActiveVehicleSessionEnded(
                        reason = "ANDROID_AUTO_DISCONNECT",
                        closeSessionIfNoOtherTransport = RadarAppState.connectedVehicleIdentity.value == null
                    )
                    lastHealthyCarHardwareLocAtMs = 0L
                    lastRawCarLocFixAtMs = 0L
                    lastRawCarLocAccuracyMeters = Float.NaN
                    carLocSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
                    RadarAppState.updateCarHardwareLocation(null)
                    vehicleProfileMonitor.refreshNow()
                }
                previouslyActive = active
                syncPostVehicleDisconnectNavigationState()
                evaluateTelemetrySensorLifecycle()
            }
        }
        serviceScope.launch {
            var prevIdentity = RadarAppState.connectedVehicleIdentity.value
            if (prevIdentity != null) {
                onActiveVehicleSessionStarted(source = "TRUSTED_VEHICLE_BT_INITIAL")
            }
            syncPostVehicleDisconnectNavigationState()
            RadarAppState.connectedVehicleIdentity.collect { identity ->
                if (identity != null && prevIdentity == null) {
                    onActiveVehicleSessionStarted(source = "TRUSTED_VEHICLE_BT")
                } else if (identity == null && prevIdentity != null) {
                    onActiveVehicleSessionEnded(
                        reason = "TRUSTED_VEHICLE_BT_DISCONNECT",
                        closeSessionIfNoOtherTransport = !RadarAppState.carSessionActive.value
                    )
                }
                prevIdentity = identity
                syncPostVehicleDisconnectNavigationState()
                evaluateTelemetrySensorLifecycle()
            }
        }
        serviceScope.launch {
            RadarAppState.activeVehicleProfile.collect { profile ->
                if (activeVehicleSessionOpen && !profile.isStandaloneDefault) {
                    activeVehicleSessionProfileId = profile.id
                    if (!sessionHadSolidGpsLock && coldStartEvaluatedForSessionVehicleId != profile.id) {
                        maybeEnterColdStartParkedPinMode(profile)
                    }
                }
            }
        }
        serviceScope.launch {
            RadarAppState.unidenConnectionState.collect { connState ->
                if (connState !is UnidenConnectionState.Connected) {
                    detectorGpsSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
                    detectorGpsLostSinceMs = 0L
                    gpsSignalLossMonitor.recordSolidLockSourceTick(
                        source = GpsSignalLossMonitor.Companion.SolidLockSource.R8W_GPS,
                        rawIsSolid = false,
                        nowMs = System.currentTimeMillis()
                    )
                } else if (RadarAppState.detectorGpsLocked.value == false && detectorGpsLostSinceMs == 0L) {
                    detectorGpsLostSinceMs = System.currentTimeMillis()
                }
            }
        }
        serviceScope.launch {
            var prevDetectorGpsLocked: Boolean? = RadarAppState.detectorGpsLocked.value
            RadarAppState.detectorGpsLocked.collect { nextLocked ->
                if (nextLocked == prevDetectorGpsLocked) return@collect
                val prevLocked = prevDetectorGpsLocked
                prevDetectorGpsLocked = nextLocked
                val lockNowMs = System.currentTimeMillis()
                when (nextLocked) {
                    false -> if (detectorGpsLostSinceMs <= 0L) detectorGpsLostSinceMs = lockNowMs
                    true, null -> detectorGpsLostSinceMs = 0L
                }
                if (isSimulationIsolationActive()) return@collect
                if (nextLocked != null &&
                    RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected &&
                    RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps
                ) {
                    val spdNow = resolveEffectiveGarageVehicleSpeedMph(lockNowMs)
                    val spdText = spdNow?.let { String.format(Locale.US, "%.1f mph", it) } ?: "-- mph"
                    val (zLat, zLng) = resolveGarageFallbackCoordinates()
                    val matchedZone = findMatchingSavedGarageZoneAtGarageSpeed(
                        lat = zLat,
                        lng = zLng,
                        effectiveSpeedMph = spdNow,
                        isAlreadyLatched = GpsSignalLossMonitor.isSavedGarageMuteActive(
                            RadarAppState.gpsLossMuteState.value
                        )
                    )
                    val zoneSuffix = matchedZone?.label?.let { " | zone='$it'" }.orEmpty()
                    RadarAppState.appendLog(
                        "R8 GPS",
                        "State flip -> ${if (nextLocked) "GPS:LOCK" else "GPS:LOST"} (spd=$spdText$zoneSuffix)"
                    )
                }
                val hasConfirmedOutdoorLock = computeHasConfirmedOutdoorSkyOrDepartureLock(lockNowMs)
                syncDetectorGpsSolidLockStreak(lockNowMs, hasConfirmedOutdoorLock)
                if (shouldResetSpeedLimitJumpDebouncerOnGpsTransition(
                        previousGpsLost = false,
                        nextGpsLost = false,
                        previousDetectorGpsLocked = prevLocked,
                        nextDetectorGpsLocked = nextLocked
                    )
                ) {
                    resetSpeedLimitJumpDebouncerForProvider(speedLimitProvider)
                }
                val skipOutdoorDetectorLostRearm = nextLocked == false &&
                    hasConfirmedOutdoorLock &&
                    !RadarAppState.gpsLossMuteState.value.isMutedForGpsLoss
                if (!maybeReleaseGarageMuteForPerSourceSolidLock(lockNowMs, hasConfirmedOutdoorLock) &&
                    nextLocked != null &&
                    !skipOutdoorDetectorLostRearm &&
                    (cachedGpsLossZones.any { it.enabled } || RadarAppState.gpsLossMuteState.value.isMutedForGpsLoss)
                ) {
                    reevaluateGeofenceGarageMuteNow(lockNowMs, hasConfirmedOutdoorLock)
                }
            }
        }
        serviceScope.launch {
            RadarAppState.cachedOsmRoadControls.collect {
                scheduleIdea01PromotedRlcRecompute()
            }
        }
        serviceScope.launch {
            RadarAppState.demotedRlcPromotions.collect {
                scheduleIdea01PromotedRlcRecompute()
            }
        }
        serviceScope.launch {
            RadarAppState.activeRadarAlert.collect {
                syncLiveMrcdRfTrackingAndCorroboratedPill()
            }
        }
        serviceScope.launch {
            RadarAppState.activeTrackedBogeys.collect {
                syncLiveMrcdRfTrackingAndCorroboratedPill()
            }
        }
    }

    private fun applyCarHardwareSpeedSample(
        sample: CarHardwareSpeedSample?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (isSimulationIsolationActive()) return
        if (sample == null) {
            speedSourceArbitrator.clearCarHardwareSpeed()
            return
        }
        val speedMps = sample.speedMps
        if (!speedMps.isFinite() || speedMps < 0.0) return

        val sampleTs = sample.updatedAtMs.takeIf { it > 0L } ?: nowMs
        deadReckoningEngine.onCarHardwareSpeed(speedMps, sampleTs)
        speedSourceArbitrator.onCarHardwareSpeedMps(speedMps, sampleTs)

        val inColdStartPinMode = deadReckoningEngine.isColdStartParkedPinActive()
        val currentLoc = RadarAppState.currentLocation.value
        val currentAccuracy = if (inColdStartPinMode) {
            null
        } else {
            currentLoc?.takeIf { it.hasAccuracy() }?.accuracy
        }
        val isGpsLost = inColdStartPinMode || RadarAppState.gpsLossMuteState.value.isGpsLost
        val r8ConnectedNow = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
        val resolved = speedSourceArbitrator.resolve(
            r8Connected = r8ConnectedNow,
            nowMs = nowMs,
            supportsDetectorGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps,
            gpsAccuracyMeters = currentAccuracy,
            isGpsLost = isGpsLost
        )
        RadarAppState.updateResolvedSpeedAndLimit(
            speedMph = resolved.speedMph,
            speedLimitMph = resolved.speedLimitMph,
            snapshot = resolved.snapshot
        )
        syncTelemetryPeakGateContext(resolved.speedMph)
        unidenCoordinator.reevaluateActiveAlertForSpeedOrLimitChange(
            speedMph = resolved.speedMph,
            speedLimitMph = resolved.speedLimitMph,
            cachedAutoMuteZones = cachedAutoMuteZones,
            cachedLockoutRules = cachedLockoutRules,
            nowMs = nowMs
        )
        syncCoordinatorMuteReasonLatch(nowMs)
        val hwSpeedMph = sample.speedMph
        if (inColdStartPinMode && hwSpeedMph > TunnelDeadReckoningEngine.HOME_BACKED_IN_MIN_CAR_SPEED_MPH) {
            if (deadReckoningEngine.isAnyColdStartDrActive()) {
                updateImuSensorRegistration(needImu = true, nowMs = nowMs)
            }
            locationController.wakeFromExternalSpeed(
                speedMph = hwSpeedMph,
                isNavigating = RadarAppState.activeDestination.value != null,
                nowMs = nowMs
            )
        }
        if (hwSpeedMph >= GpsSignalLossMonitor.MOVING_FALSE_GARAGE_GUARD_MPH) {
            val clearedLossState = gpsSignalLossMonitor.clearFalseGarageIfMoving(
                liveGnssSpeedMph = resolveLiveGnssLockSpeedMph(nowMs),
                carHardwareSpeedMph = hwSpeedMph,
                inExplicitTunnel = isInExplicitSavedTunnel(nowMs),
                nowMs = nowMs
            )
            if (clearedLossState != RadarAppState.gpsLossMuteState.value) {
                handleGpsLossStateTransition(clearedLossState, null, nowMs)
            }
        }
        val detectorGpsLostForSample = resolveDetectorGpsLostForGarageMode(
            effectiveSpeedMph = hwSpeedMph
        )
        if (hwSpeedMph <= GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH &&
            (RadarAppState.gpsLossMuteState.value.isGpsLost || detectorGpsLostForSample) &&
            !RadarAppState.isGpsLossRadarMuteActive() &&
            cachedGpsLossZones.any { it.enabled }
        ) {
            reevaluateGeofenceGarageMuteNow(nowMs)
        }
        if (hwSpeedMph >= LocationTrackingController.STATIONARY_THRESHOLD_MPH) {
            locationController.wakeFromExternalSpeed(
                speedMph = hwSpeedMph,
                isNavigating = RadarAppState.activeDestination.value != null,
                nowMs = nowMs
            )
        }
    }

    private fun onActiveVehicleSessionStarted(
        source: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (isSimulationIsolationActive()) return
        val wasOpen = activeVehicleSessionOpen
        activeVehicleSessionOpen = true
        if (!wasOpen) {
            sessionHadSolidGpsLock = false
            lastSolidLockExitGatePassedAtMs = 0L
            coldStartEvaluatedForSessionVehicleId = null
        }
        val activeProfile = RadarAppState.activeVehicleProfile.value
        if (!activeProfile.isStandaloneDefault) {
            activeVehicleSessionProfileId = activeProfile.id
            if (!sessionHadSolidGpsLock && coldStartEvaluatedForSessionVehicleId != activeProfile.id) {
                maybeEnterColdStartParkedPinMode(activeProfile, nowMs)
            }
        } else if (activeVehicleSessionProfileId == null) {
            activeVehicleSessionProfileId = activeProfile.id
        }
        RadarAppState.appendLog("VEHICLE", "Active vehicle session started ($source)")
    }

    private fun onActiveVehicleSessionEnded(
        reason: String,
        closeSessionIfNoOtherTransport: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val savedPin = if (activeVehicleSessionOpen) {
            saveParkedVehiclePinForActiveSession(reason = reason, nowMs = nowMs)
        } else {
            null
        }
        enqueueFreeDriveReturnRoutePrefetchIfApplicable(
            reason = reason,
            savedParkedPin = savedPin
        )
        if (closeSessionIfNoOtherTransport) {
            activeVehicleSessionOpen = false
            activeVehicleSessionProfileId = null
            coldStartEvaluatedForSessionVehicleId = null
            sessionHadSolidGpsLock = false
            lastSolidLockExitGatePassedAtMs = 0L
            if (deadReckoningEngine.isColdStartParkedPinActive()) {
                deadReckoningEngine.exitColdStartParkedPinMode()
                locationController.setColdStartParkedPinActive(false)
                RadarAppState.updateDeadReckoningState(deadReckoningEngine.currentStateSnapshot(nowMs))
            }
        }
    }

    private fun isValidPostDisconnectReferenceLocation(location: Location?): Boolean =
        location != null &&
            location.latitude.isFinite() &&
            location.longitude.isFinite() &&
            !(location.latitude == 0.0 && location.longitude == 0.0)

    private fun resolvePostDisconnectDistanceToDestinationMeters(
        destination: RouteDestination,
        locationOverride: Location? = null
    ): Double? {
        val refLocation = RadarAppState.currentLocation.value
            ?.takeIf { isValidPostDisconnectReferenceLocation(it) }
            ?: lastSolidGpsLocation?.takeIf { isValidPostDisconnectReferenceLocation(it) }
            ?: locationOverride?.takeIf { isValidPostDisconnectReferenceLocation(it) }
        if (refLocation != null &&
            destination.lat.isFinite() &&
            destination.lng.isFinite() &&
            !(destination.lat == 0.0 && destination.lng == 0.0)
        ) {
            val directMeters = AheadFilter.haversineMeters(
                LatLngPoint(refLocation.latitude, refLocation.longitude),
                LatLngPoint(destination.lat, destination.lng)
            )
            if (directMeters.isFinite() && directMeters >= 0.0) {
                return directMeters
            }
        }
        val activeNav = RadarAppState.activeNavigationState.value
        if (activeNav.isActive &&
            (activeNav.destination == null || activeNav.destination.placeId == destination.placeId) &&
            (activeNav.hasSteps || activeNav.activeStepPreview != null || activeNav.destinationRemainingMeters > 0) &&
            activeNav.destinationRemainingMeters >= 0
        ) {
            return activeNav.destinationRemainingMeters.toDouble()
        }
        return RadarAppState.navStepPreview.value
            ?.remainingMeters
            ?.takeIf { it >= 0 }
            ?.toDouble()
    }

    private fun syncPostVehicleDisconnectNavigationState(
        nowMs: Long = System.currentTimeMillis()
    ) {
        var nextDisconnectedState = false
        var scheduleTimerForDisconnectMs: Long? = null
        var scheduleTimerForPlaceId: String? = null

        synchronized(postVehicleDisconnectLock) {
            val dest = RadarAppState.activeDestination.value
            if (dest == null || isShuttingDown) {
                trackedPostDisconnectRoutePlaceId = null
                hadVehicleTransportForActiveRoute = false
                postVehicleDisconnectSinceMs = null
                hasAutoEndedCurrentPostDisconnectWindow = false
                postVehicleDisconnectAutoEndJob?.cancel()
                postVehicleDisconnectAutoEndJob = null
                nextDisconnectedState = false
            } else {
                if (trackedPostDisconnectRoutePlaceId != dest.placeId) {
                    trackedPostDisconnectRoutePlaceId = dest.placeId
                    hadVehicleTransportForActiveRoute = false
                    postVehicleDisconnectSinceMs = null
                    hasAutoEndedCurrentPostDisconnectWindow = false
                    postVehicleDisconnectAutoEndJob?.cancel()
                    postVehicleDisconnectAutoEndJob = null
                }
                val carActive = RadarAppState.carSessionActive.value
                val connectedIdentity = RadarAppState.connectedVehicleIdentity.value
                if (carActive || hasActiveTrustedVehicleBluetoothLink(connectedIdentity)) {
                    hadVehicleTransportForActiveRoute = true
                }
                val disconnectedNow = isPostVehicleSessionDisconnected(
                    hadVehicleTransportInRoute = hadVehicleTransportForActiveRoute,
                    carSessionActive = carActive,
                    connectedIdentity = connectedIdentity
                )
                nextDisconnectedState = disconnectedNow
                if (disconnectedNow) {
                    if (postVehicleDisconnectSinceMs == null) {
                        postVehicleDisconnectSinceMs = nowMs
                        hasAutoEndedCurrentPostDisconnectWindow = false
                        postVehicleDisconnectAutoEndJob?.cancel()
                        postVehicleDisconnectAutoEndJob = null
                        scheduleTimerForDisconnectMs = nowMs
                        scheduleTimerForPlaceId = dest.placeId
                    }
                } else {
                    postVehicleDisconnectSinceMs = null
                    hasAutoEndedCurrentPostDisconnectWindow = false
                    postVehicleDisconnectAutoEndJob?.cancel()
                    postVehicleDisconnectAutoEndJob = null
                }
            }
        }

        NavigatorHolder.updatePostVehicleDisconnectState(nextDisconnectedState)

        val timerDisconnectMs = scheduleTimerForDisconnectMs
        val timerPlaceId = scheduleTimerForPlaceId
        if (timerDisconnectMs != null && timerPlaceId != null && !isShuttingDown) {
            val launchedJob = serviceScope.launch {
                delay(NavigatorHolder.POST_DISCONNECT_AUTO_END_TIMEOUT_MS)
                val wakeNowMs = maxOf(
                    System.currentTimeMillis(),
                    timerDisconnectMs + NavigatorHolder.POST_DISCONNECT_AUTO_END_TIMEOUT_MS
                )
                evaluatePostVehicleDisconnectCampusAutoEnd(
                    nowMs = wakeNowMs,
                    expectedDisconnectSinceMs = timerDisconnectMs,
                    expectedPlaceId = timerPlaceId
                )
            }
            synchronized(postVehicleDisconnectLock) {
                if (!isShuttingDown &&
                    trackedPostDisconnectRoutePlaceId == timerPlaceId &&
                    postVehicleDisconnectSinceMs == timerDisconnectMs &&
                    !hasAutoEndedCurrentPostDisconnectWindow
                ) {
                    postVehicleDisconnectAutoEndJob?.cancel()
                    postVehicleDisconnectAutoEndJob = launchedJob
                } else {
                    launchedJob.cancel()
                }
            }
        }
    }

    private fun evaluatePostVehicleDisconnectCampusAutoEnd(
        nowMs: Long = System.currentTimeMillis(),
        locationOverride: Location? = null,
        fromSimulation: Boolean = false,
        expectedDisconnectSinceMs: Long? = null,
        expectedPlaceId: String? = null
    ): Boolean {
        val simulationActive = fromSimulation || isSimulationIsolationActive()
        val dest = RadarAppState.activeDestination.value
        if (dest == null) {
            syncPostVehicleDisconnectNavigationState(nowMs)
            return false
        }
        syncPostVehicleDisconnectNavigationState(nowMs)
        val distanceMeters = resolvePostDisconnectDistanceToDestinationMeters(
            destination = dest,
            locationOverride = locationOverride
        )
        val destToAutoEnd: RouteDestination? = synchronized(postVehicleDisconnectLock) {
            val currentDest = RadarAppState.activeDestination.value ?: return@synchronized null
            if (expectedPlaceId != null && currentDest.placeId != expectedPlaceId) {
                return@synchronized null
            }
            val disconnectSince = postVehicleDisconnectSinceMs
            if (expectedDisconnectSinceMs != null && disconnectSince != expectedDisconnectSinceMs) {
                return@synchronized null
            }
            val disconnectedNow = isPostVehicleSessionDisconnected(
                hadVehicleTransportInRoute = hadVehicleTransportForActiveRoute,
                carSessionActive = RadarAppState.carSessionActive.value,
                connectedIdentity = RadarAppState.connectedVehicleIdentity.value
            )
            if (hasAutoEndedCurrentPostDisconnectWindow) {
                return@synchronized null
            }
            if (!shouldAutoEndDisconnectedCampusGuidance(
                    isDisconnectedAfterVehicleSession = disconnectedNow,
                    disconnectedSinceMs = disconnectSince,
                    nowMs = nowMs,
                    distanceToDestinationMeters = distanceMeters,
                    isSimulationActive = simulationActive
                )
            ) {
                return@synchronized null
            }
            hasAutoEndedCurrentPostDisconnectWindow = true
            postVehicleDisconnectAutoEndJob?.cancel()
            postVehicleDisconnectAutoEndJob = null
            currentDest
        }
        if (destToAutoEnd == null) return false
        RadarAppState.appendLog(
            "NAV",
            "Auto-ended guidance after 3m post-vehicle disconnect near ${destToAutoEnd.name}"
        )
        RadarAppState.stopNavigation(markTripEnded = true)
        syncPostVehicleDisconnectNavigationState(nowMs)
        return true
    }

    private fun enqueueFreeDriveReturnRoutePrefetchIfApplicable(
        reason: String,
        savedParkedPin: ParkedVehiclePin? = null,
        tripOriginOverride: LatLngPoint? = null
    ) {
        if (isSimulationIsolationActive()) return
        if (RadarAppState.activeDestination.value != null) return

        val favorites = RadarAppState.favoriteDestinations.value
        val candidateOrigin = resolveFreeDriveReturnOrigin(
            savedParkedPin = savedParkedPin,
            favorites = favorites
        ) ?: return
        val lastTripOrigin = tripOriginOverride
            ?: tripTracker.snapshot().completedRoutePoints.firstOrNull()

        NavigatorHolder.enqueueReturnRoutePrefetch(
            origin = candidateOrigin,
            lastTripOrigin = lastTripOrigin,
            favorites = favorites,
            sourceTag = "free_drive_end:$reason"
        )
    }

    private fun resolveFreeDriveReturnOrigin(
        savedParkedPin: ParkedVehiclePin?,
        favorites: List<FavoriteDestination>
    ): LatLngPoint? {
        if (savedParkedPin != null && savedParkedPin.isValid()) {
            return LatLngPoint(savedParkedPin.lat, savedParkedPin.lon)
        }
        val solidLoc = lastSolidGpsLocation?.takeIf { isSolidGpsFixForParkedPin(it) }
        val fallbackCurrent = RadarAppState.currentLocation.value?.takeIf {
            it.provider != TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING &&
                it.latitude.isFinite() && it.longitude.isFinite() &&
                !(it.latitude == 0.0 && it.longitude == 0.0)
        }
        val refPt = solidLoc?.let { LatLngPoint(it.latitude, it.longitude) }
            ?: fallbackCurrent?.let { LatLngPoint(it.latitude, it.longitude) }
            ?: return null

        val matchingEntranceFav = favorites
            .filter { it.hasEntrancePin }
            .minByOrNull { fav ->
                minOf(
                    AheadFilter.haversineMeters(refPt, LatLngPoint(fav.entranceLat!!, fav.entranceLon!!)),
                    AheadFilter.haversineMeters(refPt, LatLngPoint(fav.destination.lat, fav.destination.lng))
                )
            }
            ?.takeIf { fav ->
                minOf(
                    AheadFilter.haversineMeters(refPt, LatLngPoint(fav.entranceLat!!, fav.entranceLon!!)),
                    AheadFilter.haversineMeters(refPt, LatLngPoint(fav.destination.lat, fav.destination.lng))
                ) <= FAVORITE_ENTRANCE_MATCH_RADIUS_METERS
            }

        return if (matchingEntranceFav != null) {
            LatLngPoint(matchingEntranceFav.entranceLat!!, matchingEntranceFav.entranceLon!!)
        } else {
            refPt
        }
    }

    internal fun maybeEnterColdStartParkedPinMode(
        profile: VehicleProfile = RadarAppState.activeVehicleProfile.value,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (isSimulationIsolationActive() || !activeVehicleSessionOpen) return
        val vehicleId = profile.id.trim()
        if (vehicleId.isEmpty() || profile.isStandaloneDefault) return
        if (sessionHadSolidGpsLock) return

        val existingPin = RadarAppState.getParkedVehiclePin(vehicleId)
        if (existingPin == null && !RadarAppState.isParkedVehiclePinsHydrated()) {
            serviceScope.launch(Dispatchers.IO) {
                val hydratedPin = runCatching { settingsStore.getParkedVehiclePin(vehicleId) }
                    .onFailure { err -> if (err is CancellationException) throw err }
                    .getOrNull()
                withContext(Dispatchers.Main.immediate) {
                    if (!shouldApplyHydratedColdStartPin(
                            requestedVehicleId = vehicleId,
                            activeVehicleId = RadarAppState.activeVehicleProfile.value.id,
                            activeVehicleSessionOpen = activeVehicleSessionOpen,
                            sessionHadSolidGpsLock = sessionHadSolidGpsLock
                        )
                    ) {
                        return@withContext
                    }
                    coldStartEvaluatedForSessionVehicleId = vehicleId
                    if (hydratedPin != null) {
                        applyColdStartParkedPinEntry(profile, hydratedPin, System.currentTimeMillis())
                    }
                }
            }
            return
        }
        coldStartEvaluatedForSessionVehicleId = vehicleId
        if (existingPin != null) {
            applyColdStartParkedPinEntry(profile, existingPin, nowMs)
        }
    }

    private fun applyColdStartParkedPinEntry(
        profile: VehicleProfile,
        pin: ParkedVehiclePin,
        nowMs: Long
    ) {
        if (RadarAppState.activeVehicleProfile.value.id.trim() != profile.id.trim()) return
        if (!TunnelDeadReckoningEngine.isParkedPinFresh(pin, nowMs)) return
        coldStartEvaluatedForSessionVehicleId = profile.id
        val tickResult = deadReckoningEngine.enterColdStartParkedPinMode(
            pin = pin,
            orientation = profile.homeGarageParkingOrientation,
            nowMs = nowMs
        ) ?: return

        locationController.setColdStartParkedPinActive(true)
        val coldStartFavRes = resolveFavoriteZoneStreetOverride(
            lat = pin.lat,
            lng = pin.lon,
            candidateStreet = null,
            speedMph = 0.0,
            favorites = RadarAppState.favoriteDestinations.value,
            nowMs = nowMs,
            previousState = favoriteStreetLockState,
            lockRadiusMeters = maxOf(FAVORITE_STREET_LOCK_RADIUS_METERS, COLD_START_PIN_HOLD_RADIUS_METERS),
            activeGarageMuteZoneLabel = RadarAppState.gpsLossMuteState.value.matchedZoneLabel,
            isGarageMuteActive = RadarAppState.gpsLossMuteState.value.isMutedForGpsLoss,
            isNoGpsParkingZone = pin.isNoGpsParkingSpot,
            savedGarageZones = cachedGpsLossZones
        )
        if (coldStartFavRes.isLocked && !coldStartFavRes.resolvedStreet.isNullOrBlank()) {
            favoriteStreetLockState = coldStartFavRes.nextState
            val seededStreet = coldStartFavRes.resolvedStreet
            garageLockedRoadName = seededStreet
            val seededKey = AddressDisplayFormatter.normalizeStreetNameForComparison(seededStreet)
            if (seededKey.isNotEmpty()) {
                lastActiveSnappedStreetKey = seededKey
            }
            RadarAppState.updateCurrentRoadName(seededStreet)
            lastKnownStreet = seededStreet
            publishFreeDriveLocationInfo(nowMs)
        }
        val seededPinAltMeters = if (pin.isNoGpsParkingSpot) {
            pin.altitudeMeters?.takeIf {
                it.isFinite() &&
                    it in TelemetryGaugeTracker.PARKED_PIN_ALTITUDE_MIN_METERS..TelemetryGaugeTracker.PARKED_PIN_ALTITUDE_MAX_METERS
            }
        } else {
            null
        }
        var didSeedBarometer = false
        if (seededPinAltMeters != null) {
            hasAltitudeAccuracyLock = true
            lastAltitudeFeet = (seededPinAltMeters * 3.2808399).roundToInt()
            didSeedBarometer = telemetryGaugeTracker.seedBarometerAltitudeFromParkedPin(
                altitudeMeters = seededPinAltMeters,
                nowMs = nowMs
            )
            RadarAppState.updateCanonicalAltitudeMsl(seededPinAltMeters)
            publishFreeDriveLocationInfo(nowMs)
            evaluateTelemetrySensorLifecycle(nowMs)
        } else {
            suppressColdStartHudAltitude(nowMs)
        }
        RadarAppState.updateDeadReckoningState(tickResult.state)
        RadarAppState.updateLocation(tickResult.location)
        NavigatorHolder.onLocationUpdated(tickResult.location)

        if (deadReckoningEngine.isAnyColdStartDrActive()) {
            updateImuSensorRegistration(needImu = true, nowMs = nowMs)
        }
        applyCarHardwareSpeedSample(RadarAppState.carHardwareSpeedSample.value, nowMs)

        val branchDesc = when {
            deadReckoningEngine.isHomeBackedInColdStartDrActive() -> {
                val exitDeg = TunnelDeadReckoningEngine.computeBackedInExitBearingDeg(pin.entryBearingDeg).roundToInt()
                "Home Backed-In DR (exit heading $exitDeg°, cap 150m/30s)"
            }
            deadReckoningEngine.isNoGpsGarageExitColdStartDrActive() -> {
                val altSummary = if (seededPinAltMeters != null) {
                    val seededFt = (seededPinAltMeters * 3.2808399).roundToInt()
                    val lockSuffix = if (didSeedBarometer) "" else " [existing lock]"
                    "seeded alt ${seededFt}ft / ${seededPinAltMeters.roundToInt()}m$lockSuffix"
                } else {
                    "no pin alt"
                }
                "No-GPS Garage Exit DR ($altSummary, cap 350m/300s)"
            }
            else -> {
                "Pin-Hold (zero drift until 3-fix Solid-Lock)"
            }
        }
        val noGpsSuffix = if (pin.isNoGpsParkingSpot) " [No-GPS Spot]" else ""
        RadarAppState.appendLog(
            "PARKED PIN",
            "Cold-start anchored ${profile.displayName}$noGpsSuffix — $branchDesc"
        )
    }

    internal fun saveParkedVehiclePinForActiveSession(
        reason: String,
        useNonCancellableScope: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): ParkedVehiclePin? {
        // Strictly ignore standalone phone-only app opens/closes and synthetic simulation sessions
        if (!activeVehicleSessionOpen || isSimulationIsolationActive()) return null

        val activeProfile = RadarAppState.activeVehicleProfile.value
        val targetVehicleId = when {
            !activeProfile.isStandaloneDefault -> activeProfile.id
            !activeVehicleSessionProfileId.isNullOrBlank() -> activeVehicleSessionProfileId!!
            else -> activeProfile.id
        }.trim()
        if (targetVehicleId.isEmpty() || targetVehicleId == VehicleProfile.DEFAULT_STANDALONE_ID) {
            return null
        }

        if (lastSavedPinVehicleId == targetVehicleId &&
            (nowMs - lastSavedPinAtMs) in 0L..PARKED_PIN_SAVE_DEBOUNCE_MS
        ) {
            return RadarAppState.getParkedVehiclePin(targetVehicleId)
        }

        val gpsMuteState = RadarAppState.gpsLossMuteState.value
        val matchedZone = gpsMuteState.matchedZoneId?.let { zoneId ->
            cachedGpsLossZones.firstOrNull { it.id == zoneId }
        }
        val isInDeadZoneOrGarage = gpsMuteState.isGpsLost ||
            gpsMuteState.isMutedForGpsLoss ||
            matchedZone != null ||
            deadReckoningEngine.isColdStartParkedPinActive()

        val parkedAltMeters = RadarAppState.canonicalAltitudeMslMeters.value
            ?: telemetryGaugeTracker.snapshot().currentAltitudeMeters
            ?: lastAltitudeFeet?.let { it / 3.2808399 }

        val pin = resolveParkedVehiclePinCandidate(
            vehicleId = targetVehicleId,
            lastSolidGpsLocation = lastSolidGpsLocation,
            currentLocation = RadarAppState.currentLocation.value,
            entryBearingDeg = lastSteadyApproachBearingDeg,
            isInGpsDeadZoneOrGarage = isInDeadZoneOrGarage,
            matchedGarageZone = matchedZone,
            favorites = RadarAppState.favoriteDestinations.value,
            savedGpsLossZones = cachedGpsLossZones,
            nowMs = nowMs,
            parkedAltitudeMeters = parkedAltMeters
        ) ?: return null

        lastSavedPinVehicleId = pin.vehicleId
        lastSavedPinAtMs = nowMs
        RadarAppState.saveParkedVehiclePin(pin)

        val ioScope = if (useNonCancellableScope) {
            CoroutineScope(NonCancellable + Dispatchers.IO)
        } else {
            serviceScope
        }
        ioScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveParkedVehiclePin(pin) }
                .onFailure { err -> if (err is CancellationException) throw err }
        }

        val homeTag = if (pin.isAtHomeGarage) " [Home Garage]" else ""
        val noGpsTag = if (pin.isNoGpsParkingSpot) " [No-GPS Spot]" else ""
        val altTag = pin.altitudeMeters?.let { " alt=${it.roundToInt()}m" }.orEmpty()
        val bearingTag = pin.entryBearingDeg?.let { " bearing=${it.roundToInt()}°" }.orEmpty()
        RadarAppState.appendLog(
            "PARKED PIN",
            "Saved parked pin for ${pin.vehicleId}$homeTag$noGpsTag$altTag$bearingTag ($reason)"
        )
        return pin
    }

    private fun suppressColdStartHudAltitude(nowMs: Long) {
        hasAltitudeAccuracyLock = false
        RadarAppState.updateCanonicalAltitudeMsl(null)
        if (lastAltitudeFeet != null) {
            lastAltitudeFeet = null
            publishFreeDriveLocationInfo(nowMs)
        }
    }

    private fun updateSteadyApproachTracking(location: Location, speedMph: Double) {
        if (!isSolidGpsFixForParkedPin(location)) return
        val prevSolid = lastSolidGpsLocation
        val candidateBearingDeg: Float? = when {
            location.hasBearing() && location.bearing.isFinite() -> {
                val mod = location.bearing % 360f
                if (mod < 0f) mod + 360f else mod
            }
            prevSolid != null -> {
                val movedMeters = AheadFilter.haversineMeters(
                    LatLngPoint(prevSolid.latitude, prevSolid.longitude),
                    LatLngPoint(location.latitude, location.longitude)
                )
                if (movedMeters >= 3.0) {
                    AheadFilter.bearingDegrees(
                        LatLngPoint(prevSolid.latitude, prevSolid.longitude),
                        LatLngPoint(location.latitude, location.longitude)
                    ).toFloat()
                } else {
                    null
                }
            }
            else -> null
        }
        lastSolidGpsLocation = Location(location)
        if (speedMph > PARKED_PIN_STEADY_SPEED_MIN_MPH && candidateBearingDeg != null && candidateBearingDeg.isFinite()) {
            val normalized = ((candidateBearingDeg % 360f) + 360f) % 360f
            lastSteadyApproachBearingDeg = normalized
        }
    }

    private fun updateAutoLockoutOdometer(location: Location, speedMph: Double) {
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return
        if (location.latitude == 0.0 && location.longitude == 0.0) return
        if (location.hasAccuracy() && (!location.accuracy.isFinite() || location.accuracy <= 0f || location.accuracy > 50f)) {
            return
        }
        val pt = LatLngPoint(location.latitude, location.longitude)
        val prev = lastAutoLockoutOdometerPoint
        if (prev == null) {
            lastAutoLockoutOdometerPoint = pt
            return
        }
        val stepMeters = AheadFilter.haversineMeters(prev, pt)
        if (stepMeters < AUTO_LOCKOUT_ODOMETER_MIN_STEP_METERS) return
        if (speedMph.isFinite() && speedMph >= AUTO_LOCKOUT_MIN_MOVEMENT_SPEED_MPH) {
            if (shouldAccumulateAutoLockoutOdometerStep(speedMph, stepMeters)) {
                autoLockoutOdometerMeters += stepMeters
            }
            lastAutoLockoutOdometerPoint = pt
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                lastHealthyCarHardwareLocAtMs = 0L
                RadarAppState.markServiceUserStopped(true)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_MUTE_R8 -> {
                RadarAppState.sendR8Mute()
            }
        }

        if (!promoteToForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        locationController.start()
        registerGnssStatusMonitorIfPermitted()
        vehicleProfileMonitor.refreshNow()

        // Ephemeral 6-second passive BLE detector discovery at session startup
        val connState = RadarAppState.unidenConnectionState.value
        if (connState !is UnidenConnectionState.Connected &&
            connState !is UnidenConnectionState.Connecting &&
            connState !is UnidenConnectionState.Scanning
        ) {
            bleManager.startSessionDiscoveryScan(
                preferredAddress = RadarAppState.settings.value.preferredR8Address,
                resetSessionConnectedFlag = !bleManager.wasDetectorConnectedThisSession()
            )
        }

        return START_NOT_STICKY
    }

    private fun promoteToForeground(): Boolean {
        var fgsType = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (locationController.hasLocationPermission()) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (bleManager.hasBluetoothPermissions()) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            if (fgsType == 0) {
                RadarAppState.appendLog(
                    "SERVICE",
                    "Cannot promote Foreground Service without Location or Bluetooth permission on Android 14+",
                    isWarning = true
                )
                return false
            }
        }
        return runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notificationHelper.buildNotification("Monitoring route, R8 telemetry & SABRE"),
                fgsType
            )
            true
        }.onFailure { err ->
            RadarAppState.appendLog(
                "SERVICE",
                "Foreground promotion blocked: ${err.javaClass.simpleName}",
                isWarning = true
            )
        }.getOrDefault(false)
    }

    private fun startCommandCollector() {
        commandCollectorJob?.cancel()
        commandCollectorJob = serviceScope.launch {
            RadarAppState.commands.collect { command ->
                handleRadarCommand(command)
            }
        }
    }

    private fun drainPendingStartupNavigationCommands() {
        val pending = RadarAppState.drainPendingColdStartCommands()
        if (pending.isNotEmpty()) {
            RadarAppState.appendLog(
                "SERVICE",
                "Draining ${pending.size} queued cold-start command(s)"
            )
            pending.forEach { command ->
                handleRadarCommand(command)
            }
        }
    }

    private fun handleRadarCommand(command: RadarCommand) {
        if (command is RadarCommand.MuteR8 && command.targetMuted == false) {
            unidenCoordinator.resetMuteReasonLatch()
            RadarAppState.updateLatchedMuteReason(null)
        }
        if (adapterCoordinator.handleDetectorCommand(command)) {
            if (command is RadarCommand.MuteR8) {
                syncCoordinatorMuteReasonLatch()
            }
            return
        }
        when (command) {
            is RadarCommand.EvaluateTimedMuteExpiry -> {
                unidenCoordinator.handleTimedMuteExpired(
                    cachedAutoMuteZones = cachedAutoMuteZones,
                    cachedLockoutRules = cachedLockoutRules,
                    nowMs = command.nowMs,
                    gpsLossState = RadarAppState.gpsLossMuteState.value,
                    settings = RadarAppState.settings.value
                )
                syncCoordinatorMuteReasonLatch(command.nowMs)
            }
            is RadarCommand.NavigateToDestination -> {
                val dest = command.destination
                // Starting a new navigated trip resets held last-trip Performance and trip metrics cleanly
                currentTripSessionId = UUID.randomUUID().toString()
                explicitTripEndPending = false
                arrivalBreadcrumbCutoffJob?.cancel()
                arrivalBreadcrumbCutoffJob = null
                clearPendingBreadcrumbQueue()
                breadcrumbRepository.markTripExplicitlyEnded()
                breadcrumbTripSessionId = currentTripSessionId
                performanceEngine.startNewTrip(currentTripSessionId)
                RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
                if (tripTracker.isHoldingLastTripMetrics) {
                    tripTracker.startSession(destination = dest.name)
                } else {
                    tripTracker.updateDestination(dest.name)
                }
                RadarAppState.updateActiveTrip(tripTracker.snapshot())
                syncPostVehicleDisconnectNavigationState()
                NavigatorHolder.startRoute(dest)
            }
            is RadarCommand.SaveSelectedDestination -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { recentDestinationsStore.saveDestination(command.destination) }
                }
            }
            RadarCommand.StopGuidance -> {
                val preStopLoc = RadarAppState.currentLocation.value
                val preStopDestDistMeters = resolveDistanceToActiveOrRecentDestinationMeters(preStopLoc)
                if (activeVehicleSessionOpen) {
                    saveParkedVehiclePinForActiveSession(reason = "STOP_GUIDANCE")
                }
                explicitTripEndPending = true
                arrivalBreadcrumbCutoffJob?.cancel()
                arrivalBreadcrumbCutoffJob = null
                clearPendingBreadcrumbQueue()
                breadcrumbRepository.markTripExplicitlyEnded()
                breadcrumbTripSessionId = UUID.randomUUID().toString()
                performanceEngine.markTripStopped()
                RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
                telemetryGaugeTracker.clearLiveMotionState()
                com.example.state.TelemetryRenderDataHub.clearLiveGForceMotion()
                NavigatorHolder.stopGuidance()
                syncPostVehicleDisconnectNavigationState()
                lastObservedActiveNavStepIndex = null
                lastObservedActiveNavPlanRef = null
                lastDebouncedActiveStepIndex = null
                val nowMs = System.currentTimeMillis()
                val loc = RadarAppState.currentLocation.value ?: preStopLoc
                val speedMph = RadarAppState.currentSpeedMph.value
                if (freeDriveGeocodeAnchorTracker.currentAnchor() == null) {
                    speedLimitProvider.currentGeocodeOriginAnchor()?.let { providerAnchor ->
                        freeDriveGeocodeAnchorTracker.recordAnchor(
                            address = providerAnchor.address,
                            originLat = providerAnchor.originLat,
                            originLon = providerAnchor.originLon,
                            nowMs = providerAnchor.recordedAtMs
                        )
                    }
                }
                val effectiveDestDistMeters = resolveDistanceToActiveOrRecentDestinationMeters(loc)
                    ?: preStopDestDistMeters
                val isNearDestHold = effectiveDestDistMeters != null &&
                    effectiveDestDistMeters.isFinite() &&
                    effectiveDestDistMeters in 0.0..ARRIVAL_NUMBERED_STREET_HOLD_RADIUS_METERS
                val isLockedFavOrGarage = hasActiveFavoriteOrGarageStreetLock(speedMph)
                val cleanup = evaluatePostStopGuidanceRoadCleanup(
                    tracker = freeDriveGeocodeAnchorTracker,
                    lastKnownStreet = lastKnownStreet,
                    currentRoadName = RadarAppState.currentRoadName.value,
                    currentLat = loc?.latitude,
                    currentLon = loc?.longitude,
                    speedMph = speedMph,
                    isLockedFavoriteOrGarage = isLockedFavOrGarage,
                    isNearDestinationArrivalHold = isNearDestHold
                )
                if (cleanup.isOriginInvalidated || cleanup.shouldResetStreetHoldState) {
                    lastKnownStreet = cleanup.updatedLastKnownStreet
                    lastActiveSnappedStreetKey = AddressDisplayFormatter.normalizeStreetNameForComparison(
                        cleanup.updatedLastKnownStreet
                    )
                    RadarAppState.updateCurrentRoadName(cleanup.updatedCurrentRoadName)
                    resetStreetSwitchHoldState(nextCommittedBearingDeg = null)
                    if (cleanup.shouldForceFreshLookupOnStop && loc != null) {
                        freeDriveGeocodeAnchorTracker.consumePendingStopLookup()
                    }
                    lastResidentialGeocodeAtMs = 0L
                    lastResidentialGeocodeLocation = null
                    speedLimitProvider.resetQueryThrottleOnStreetUnlock()
                    publishFreeDriveLocationInfo(nowMs)
                    if (loc != null) {
                        maybeRefreshResidentialHouseNumber(
                            location = loc,
                            speedMph = speedMph,
                            activeSnappedStreet = cleanup.updatedLastKnownStreet.takeIf { it.isNotBlank() },
                            streetChanged = true,
                            speedDroppedBelow25 = false,
                            nowMs = nowMs,
                            forceFreshStopLookup = true
                        )
                        pollingCoordinator.refreshSpeedLimitIfNeeded(loc, 1)
                    }
                }
            }
            RadarCommand.DetourRoute -> NavigatorHolder.requestDetourRoute()
            is RadarCommand.SelectRouteAlternative -> {
                NavigatorHolder.selectRouteAlternative(command.index)
            }
            is RadarCommand.AcceptFasterRoute -> {
                NavigatorHolder.acceptFasterRouteOffer(command.offer)
            }
            RadarCommand.AutoDriveSimulation -> {
                telemetryGaugeTracker.stopSensors()
                telemetryGaugeTracker.clearLiveMotionState()
                com.example.state.TelemetryRenderDataHub.clearLiveGForceMotion()
                NavigatorHolder.enableAutoDriveSimulation()
            }
            is RadarCommand.RefreshFavoriteEtas -> {
                pollingCoordinator.refreshFavoriteEtasIfNeeded(force = command.force)
            }
            RadarCommand.PollSabreNow -> {
                serviceScope.launch { pollSabreOnce(forcePluginRefresh = true) }
            }
            is RadarCommand.CrowdVote -> {
                sabreClient.submitAlertFeedback(command.alertId, command.vote)
            }
            is RadarCommand.ReportTrap -> {
                val loc = RadarAppState.currentLocation.value
                if (loc != null) {
                    val roadName = RadarAppState.navStepPreview.value?.roadName.orEmpty()
                    val isEphemeralSim = RadarAppState.isSimulationLoopActive.value ||
                        SelfModeDriveReplayEngine.isSyntheticReplayActive()
                    val reported = if (isEphemeralSim) {
                        RoadAlert(
                            id = "sim_report_${UUID.randomUUID()}",
                            type = command.alertType,
                            label = "${command.alertType.label} (Driver Report)",
                            description = "Driver reported ${command.alertType.label.lowercase()}",
                            lat = loc.latitude,
                            lng = loc.longitude,
                            timestampSec = System.currentTimeMillis() / 1000L,
                            confidenceThumbs = 1,
                            distanceMiles = 0.0,
                            roadName = roadName.ifBlank { "Simulated Route" },
                            source = "DRIVER",
                            bearingDeg = if (loc.hasBearing()) loc.bearing.toDouble() else 0.0
                        )
                    } else {
                        sabreClient.reportNewAlert(command.alertType, loc, roadName)
                    }
                    RadarAppState.addDriverReportedAlert(reported)
                    if (!isEphemeralSim) {
                        serviceScope.launch(Dispatchers.IO) {
                            runCatching { alertDbRepository.recordSabreAlerts(listOf(reported)) }
                        }
                    }
                    RadarAppState.appendLog(
                        "REPORT",
                        if (isEphemeralSim) "Logged ephemeral ${reported.label} (Simulation Loop)"
                        else "Logged ${reported.label} at current position"
                    )
                } else {
                    RadarAppState.appendLog("REPORT", "GPS fix required to report hazard", isWarning = true)
                }
            }
            RadarCommand.LockoutActiveAlert -> lockoutCurrentAlertManually()
            RadarCommand.AiTagEncounters -> triggerAiEncounterTagging(forceAll = true)
            RadarCommand.RefreshAircraft -> {
                serviceScope.launch { pollingCoordinator.refreshAircraftOnce() }
            }
            RadarCommand.ToggleAverageSpeedSimulator -> {
                val zoneState = avgSpeedTracker.toggleSimulator(
                    location = RadarAppState.currentLocation.value,
                    postedLimitMph = RadarAppState.speedLimitMph.value
                )
                RadarAppState.updateAverageSpeedZone(zoneState)
                RadarAppState.appendLog(
                    "AVG ZONE",
                    if (zoneState.active) {
                        "Simulated Average Speed Zone started (Limit ${zoneState.speedLimitMph} mph, Avg ${zoneState.currentAverageMph.toInt()} mph)"
                    } else {
                        "Stopped simulated Average Speed Zone"
                    }
                )
            }
            RadarCommand.ClearBreadcrumbs -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        breadcrumbRepository.clearAll()
                        RadarAppState.updateBreadcrumbs7Day(emptyList(), 0)
                        RadarAppState.appendLog("TRAIL", "Cleared 7-day map breadcrumbs")
                    }
                }
            }
            RadarCommand.SilenceAudio -> audioManager.silenceRadarSpeech()
            is RadarCommand.SpeakTts -> audioManager.speak(
                message = command.message,
                queueFlush = command.queueFlush,
                isThreatAlert = command.isThreatAlert
            )
            is RadarCommand.PreviewBandTone -> {
                audioManager.previewBandTone(command.band, command.isInstantOn)
            }
            RadarCommand.TestCbAudio -> {
                audioManager.speakTestCbAudio()
            }
            RadarCommand.TestPitRadioAudio -> {
                audioManager.speakTestPitRadio()
            }
            RadarCommand.TestThemeAudio -> {
                audioManager.speakTestThemeAudio()
            }
            RadarCommand.StartVoiceRecognition -> voiceCoordinator.startListening()
            RadarCommand.StopVoiceRecognition -> voiceCoordinator.stopListening()
            is RadarCommand.ProcessVoiceTranscript -> voiceCoordinator.handleTranscript(command.transcript)
            is RadarCommand.ConfirmSaveGpsLossZone -> {
                val nowMs = System.currentTimeMillis()
                val (nextState, savedZone) = gpsSignalLossMonitor.confirmMuteAndBuildZone(command.customLabel)
                RadarAppState.updateGpsLossMuteState(nextState)
                if (savedZone != null) {
                    lastGpsLossMuteAnnouncedZoneId = savedZone.id
                    if (!RadarAppState.isSimulationLoopActive.value &&
                        !SelfModeDriveReplayEngine.isSyntheticReplayActive()
                    ) {
                        serviceScope.launch(Dispatchers.IO) {
                            runCatching {
                                radarDb.gpsLossMuteZoneDao().upsertZone(GpsLossMuteZoneEntity.fromModel(savedZone))
                            }
                        }
                    }
                    val activeBand = RadarAppState.activeRadarAlert.value?.band
                    val policyState = if (nextState.matchedZoneId.isNullOrBlank()) {
                        nextState.copy(matchedZoneId = savedZone.id)
                    } else {
                        nextState
                    }
                    val shouldMuteActiveAlert = activeBand == null ||
                        GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                            state = policyState,
                            band = activeBand,
                            settings = RadarAppState.settings.value
                        )
                    if (shouldMuteActiveAlert) {
                        if (shouldEmitGarageMuteBleTx(
                                lastTxMs = lastGarageMuteBleTxAtMs,
                                lastZoneId = lastGarageMuteBleTxZoneId,
                                nextZoneId = savedZone.id,
                                nowMs = nowMs
                            )
                        ) {
                            adapterCoordinator.sendMuteCommand()
                            lastGarageMuteBleTxAtMs = nowMs
                            lastGarageMuteBleTxZoneId = savedZone.id
                        }
                        RadarAppState.updateActiveRadarAlert(null)
                    }
                    syncCoordinatorMuteReasonLatch(nowMs)
                    RadarAppState.appendLog(
                        "GPS-LOSS MUTE",
                        "Saved dead zone '${savedZone.label}' — radar muted until GPS lock returns"
                    )
                }
            }
            RadarCommand.DismissGpsLossPrompt -> {
                val nextState = gpsSignalLossMonitor.dismissSavePrompt()
                RadarAppState.updateGpsLossMuteState(nextState)
            }
            is RadarCommand.ToggleGpsLossZone -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { radarDb.gpsLossMuteZoneDao().setZoneEnabled(command.zoneId, command.enabled) }
                }
            }
            is RadarCommand.DeleteGpsLossZone -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { radarDb.gpsLossMuteZoneDao().deleteZone(command.zoneId) }
                }
            }
            is RadarCommand.ToggleFavoriteGarageMuteZone -> {
                val nowMs = System.currentTimeMillis()
                val radiusMeters = command.radiusMeters.takeIf { it.isFinite() && it > 0.0 }
                    ?: GpsSignalLossMonitor.DEFAULT_ZONE_RADIUS_METERS
                val anchorPt = LatLngPoint(command.lat, command.lng)
                val deterministicId = RadarAppState.favoriteGarageMuteZoneId(command.favoriteId)
                val favoriteSnapshot = RadarAppState.favoriteDestinations.value
                    .firstOrNull { it.id == command.favoriteId }
                val basePt = favoriteSnapshot?.let {
                    if (it.destination.lat.isFinite() && it.destination.lng.isFinite()) {
                        LatLngPoint(it.destination.lat, it.destination.lng)
                    } else {
                        null
                    }
                }
                serviceScope.launch(Dispatchers.IO) {
                    val dao = radarDb.gpsLossMuteZoneDao()
                    val existingZones = runCatching { dao.getAllZones().map { it.toModel() } }
                        .getOrDefault(cachedGpsLossZones)
                    val matchingZones = existingZones.filter { zone ->
                        if (zone.id == deterministicId) return@filter true
                        if (!zone.entryLat.isFinite() || !zone.entryLng.isFinite()) return@filter false
                        val zonePt = LatLngPoint(zone.entryLat, zone.entryLng)
                        val zoneRadius = zone.radiusMeters.takeIf { it.isFinite() && it > 0.0 } ?: radiusMeters
                        AheadFilter.haversineMeters(anchorPt, zonePt) <= zoneRadius ||
                            (basePt != null && AheadFilter.haversineMeters(basePt, zonePt) <= zoneRadius)
                    }

                    if (command.enabled) {
                        val existingZone = matchingZones.firstOrNull { it.id == deterministicId }
                            ?: matchingZones.firstOrNull()
                        if (existingZone != null) {
                            if (existingZone.id == deterministicId) {
                                val updated = existingZone.copy(
                                    label = "${command.label} Garage Mute",
                                    entryLat = command.lat,
                                    entryLng = command.lng,
                                    radiusMeters = radiusMeters,
                                    enabled = true
                                )
                                runCatching { dao.upsertZone(GpsLossMuteZoneEntity.fromModel(updated)) }
                            } else if (!existingZone.enabled) {
                                runCatching { dao.setZoneEnabled(existingZone.id, true) }
                            }
                        } else {
                            val newZone = GpsLossZone(
                                id = deterministicId,
                                label = "${command.label} Garage Mute",
                                entryLat = command.lat,
                                entryLng = command.lng,
                                radiusMeters = radiusMeters,
                                hitCount = 0,
                                enabled = true,
                                createdAtMs = nowMs,
                                lastTriggeredAtMs = 0L
                            )
                            runCatching { dao.upsertZone(GpsLossMuteZoneEntity.fromModel(newZone)) }
                        }
                        RadarAppState.appendLog(
                            "GARAGE MUTE",
                            "Enabled ${radiusMeters.roundToInt()} m Garage Mute Zone for '${command.label}'"
                        )
                    } else {
                        matchingZones.forEach { zone ->
                            runCatching { dao.deleteZone(zone.id) }
                        }
                        RadarAppState.appendLog(
                            "GARAGE MUTE",
                            "Removed Garage Mute Zone for '${command.label}'"
                        )
                    }

                    val refreshedZones = runCatching { dao.getAllZones().map { it.toModel() } }
                        .getOrNull()
                    if (refreshedZones != null) {
                        withContext(Dispatchers.Main) {
                            cachedGpsLossZones = refreshedZones
                            RadarAppState.updateGpsLossZones(refreshedZones)
                            reevaluateGeofenceGarageMuteNow(System.currentTimeMillis())
                        }
                    }
                }
            }
            RadarCommand.SaveAndResetTrip -> {
                val tripOrigin = tripTracker.snapshot().completedRoutePoints.firstOrNull()
                val savedPin = if (activeVehicleSessionOpen) {
                    saveParkedVehiclePinForActiveSession(reason = "TRIP_SAVED")
                } else {
                    null
                }
                enqueueFreeDriveReturnRoutePrefetchIfApplicable(
                    reason = "TRIP_SAVED",
                    savedParkedPin = savedPin,
                    tripOriginOverride = tripOrigin
                )
                saveCurrentTripAndRestart(forceSave = true)
            }
            RadarCommand.ResetPerformanceTrip -> {
                currentTripSessionId = UUID.randomUUID().toString()
                performanceEngine.startNewTrip(currentTripSessionId)
                RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { settingsStore.saveLastPerformanceTripSessionId(null) }
                }
                RadarAppState.appendLog("PERF", "Reset current trip performance bests")
            }
            is RadarCommand.ResetPerformanceMetric -> {
                val scopedVehicleId = command.vehicleId
                performanceEngine.resetMetric(command.metricType, scopedVehicleId)
                RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
                val persistedKeys = command.metricType.persistedKeys()
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        if (scopedVehicleId != null) {
                            radarDb.performanceRunDao().deleteByMetricTypesAndVehicle(
                                metricNames = persistedKeys,
                                vehicleId = scopedVehicleId
                            )
                        } else {
                            radarDb.performanceRunDao().deleteByMetricTypes(persistedKeys)
                        }
                    }
                }
                val scopeSuffix = scopedVehicleId?.let { " ($it)" }.orEmpty()
                RadarAppState.appendLog("PERF", "Reset ${command.metricType.label} high score$scopeSuffix")
            }
            is RadarCommand.ClearPerformanceRecords -> {
                val scopedIds = command.vehicleIds
                if (scopedIds != null) {
                    performanceEngine.clearRecordsForVehicles(scopedIds)
                    RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
                    serviceScope.launch(Dispatchers.IO) {
                        runCatching {
                            if (scopedIds.isNotEmpty()) {
                                radarDb.performanceRunDao().deleteByVehicleIds(scopedIds.toList())
                            }
                        }
                    }
                    RadarAppState.appendLog("PERF", "Cleared performance records for ${scopedIds.size} vehicle(s)")
                } else {
                    performanceEngine.clearAllRecords()
                    RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
                    serviceScope.launch(Dispatchers.IO) {
                        runCatching {
                            radarDb.performanceRunDao().deleteAll()
                            settingsStore.saveLastPerformanceTripSessionId(null)
                        }
                    }
                    RadarAppState.appendLog("PERF", "Cleared all performance telemetry records")
                }
            }
            is RadarCommand.DeleteVehiclePerformanceRuns -> {
                if (command.vehicleIds.isNotEmpty()) {
                    performanceEngine.clearRecordsForVehicles(command.vehicleIds)
                    RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
                    serviceScope.launch(Dispatchers.IO) {
                        runCatching {
                            radarDb.performanceRunDao().deleteByVehicleIds(command.vehicleIds.toList())
                        }
                    }
                    RadarAppState.appendLog(
                        "PERF",
                        "Removed performance runs for deleted guest vehicle(s)"
                    )
                }
            }
            is RadarCommand.ResetTelemetryTripBucket -> {
                val updated = telemetryGaugeTracker.resetTripBucket(command.mode)
                telemetryGaugeTracker.consumeBucketsToPersist(force = true)?.let { (t1, t2) ->
                    telemetryLogRepository.enqueueTripPeakMetadata(
                        trip1 = t1,
                        trip2 = t2,
                        windows = telemetryGaugeTracker.currentTripSlotWindows()
                    )
                    enqueueTelemetryBucketsPersist(t1, t2)
                }
                RadarAppState.appendLog(
                    "GAUGE",
                    updated.lastResetFeedback ?: "Reset telemetry trip ${command.mode.code}"
                )
            }
            is RadarCommand.NotifyTelemetryTripEnded -> {
                val tripOrigin = tripTracker.snapshot().completedRoutePoints.firstOrNull()
                val savedPin = if (activeVehicleSessionOpen) {
                    saveParkedVehiclePinForActiveSession(reason = "TELEMETRY_TRIP_ENDED:${command.reason.name}")
                } else {
                    null
                }
                enqueueFreeDriveReturnRoutePrefetchIfApplicable(
                    reason = "TELEMETRY_TRIP_ENDED:${command.reason.name}",
                    savedParkedPin = savedPin,
                    tripOriginOverride = tripOrigin
                )
                performanceEngine.markTripStopped()
                RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
                com.example.state.TelemetryRenderDataHub.clearLiveGForceMotion()
                val endedState = telemetryGaugeTracker.onTripEnded(command.reason)
                if (!RadarAppState.isSimulationLoopActive.value && !SelfModeDriveReplayEngine.isSyntheticReplayActive()) {
                    RadarAppState.updateTelemetryGaugeState(endedState)
                }
                telemetryGaugeTracker.consumeBucketsToPersist(force = true)?.let { (t1, t2) ->
                    telemetryLogRepository.enqueueTripPeakMetadata(
                        trip1 = t1,
                        trip2 = t2,
                        windows = telemetryGaugeTracker.currentTripSlotWindows()
                    )
                    enqueueTelemetryBucketsPersist(t1, t2)
                }
            }
            RadarCommand.NotifyTelemetryTripResumed -> {
                telemetryGaugeTracker.onTripResumed()
                evaluateTelemetrySensorLifecycle()
            }
            RadarCommand.CalibrateGForceZero -> {
                val calResult = telemetryGaugeTracker.calibrateZeroWhileParked(
                    currentSpeedMph = RadarAppState.currentSpeedMph.value
                )
                if (calResult != null) {
                    val (latOff, longOff, feedback) = calResult
                    val updatedSettings = RadarAppState.settings.value.copy(
                        gForceCalibrationLatOffset = latOff,
                        gForceCalibrationLongOffset = longOff
                    )
                    RadarAppState.applyGForceCalibrationFeedback(latOff, longOff, feedback)
                    serviceScope.launch(Dispatchers.IO) {
                        runCatching { settingsStore.saveSettings(updatedSettings) }
                    }
                    RadarAppState.appendLog("GAUGE", feedback)
                }
            }
            is RadarCommand.ConfirmRoadControl -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        alertDbRepository.confirmAndLockRoadControl(
                            id = command.id,
                            fallbackControlType = command.controlType?.name,
                            fallbackLatitude = command.latitude,
                            fallbackLongitude = command.longitude,
                            fallbackRoadName = command.roadName
                        )
                    }
                }
            }
            is RadarCommand.DismissRoadControl -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        val existing = alertDbRepository.getLearnedRoadControlsSnapshot()
                            .firstOrNull { it.id == command.id }
                        alertDbRepository.updateRoadControlStatus(
                            command.id,
                            com.example.db.LearnedRoadControlEntity.STATUS_DISMISSED
                        )
                        if (existing != null) {
                            cleanupOrphanedRlcLockoutsAt(existing.latitude, existing.longitude)
                        }
                    }
                }
            }
            is RadarCommand.ToggleRoadControlType -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        val existing = alertDbRepository.getLearnedRoadControlsSnapshot()
                            .firstOrNull { it.id == command.id }
                        if (existing != null) {
                            val nextType = if (existing.controlType.equals(
                                    com.example.db.LearnedRoadControlEntity.TYPE_STOP_SIGN,
                                    ignoreCase = true
                                )
                            ) {
                                com.example.db.LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT
                            } else {
                                com.example.db.LearnedRoadControlEntity.TYPE_STOP_SIGN
                            }
                            alertDbRepository.updateRoadControlType(command.id, nextType)
                            if (nextType == com.example.db.LearnedRoadControlEntity.TYPE_STOP_SIGN) {
                                cleanupOrphanedRlcLockoutsAt(existing.latitude, existing.longitude)
                            }
                        }
                    }
                }
            }
            is RadarCommand.SwitchRoadControlType -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        val existing = if (command.latitude == null || command.longitude == null) {
                            alertDbRepository.getLearnedRoadControlsSnapshot()
                                .firstOrNull { it.id == command.id }
                        } else {
                            null
                        }
                        alertDbRepository.switchRoadControlTypeAndLock(
                            id = command.id,
                            targetControlType = command.targetType.name,
                            fallbackLatitude = command.latitude,
                            fallbackLongitude = command.longitude,
                            fallbackRoadName = command.roadName
                        )
                        if (command.targetType == com.example.state.RoadControlType.STOP_SIGN) {
                            val lat = command.latitude ?: existing?.latitude
                            val lng = command.longitude ?: existing?.longitude
                            if (lat != null && lng != null) {
                                cleanupOrphanedRlcLockoutsAt(lat, lng)
                            }
                        }
                    }
                }
            }
            is RadarCommand.TombstoneRoadControl -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        val existing = if (command.latitude == null || command.longitude == null) {
                            alertDbRepository.getLearnedRoadControlsSnapshot()
                                .firstOrNull { it.id == command.id }
                        } else {
                            null
                        }
                        alertDbRepository.tombstoneRoadControl(
                            id = command.id,
                            fallbackControlType = command.controlType?.name,
                            fallbackLatitude = command.latitude,
                            fallbackLongitude = command.longitude,
                            fallbackRoadName = command.roadName
                        )
                        val lat = command.latitude ?: existing?.latitude
                        val lng = command.longitude ?: existing?.longitude
                        if (lat != null && lng != null) {
                            cleanupOrphanedRlcLockoutsAt(lat, lng)
                        }
                    }
                }
            }
            is RadarCommand.DeleteRoadControl -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        val existing = alertDbRepository.getLearnedRoadControlsSnapshot()
                            .firstOrNull { it.id == command.id }
                        alertDbRepository.deleteRoadControl(command.id)
                        if (existing != null) {
                            cleanupOrphanedRlcLockoutsAt(existing.latitude, existing.longitude)
                        }
                    }
                }
            }
            is RadarCommand.SetTrafficLightRlcMrcdLockout -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        alertDbRepository.setTrafficLightRlcMrcdLockout(
                            pin = command.pin,
                            camera = command.camera,
                            enabled = command.enabled,
                            approachHeadingDeg = command.approachHeadingDeg
                        )
                    }
                }
            }
            is RadarCommand.InsertManualRoadControl -> {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        val resolution = alertDbRepository.insertOrResolveManualRoadControl(
                            controlType = command.controlType,
                            latitude = command.latitude,
                            longitude = command.longitude,
                            roadName = command.roadName,
                            headingDeg = command.headingDeg
                        )
                        if (resolution != null) {
                            val refreshed = alertDbRepository.getLearnedRoadControlsSnapshot()
                            cachedLearnedRoadControlEntities = refreshed
                            roadControlLearningEngine.updateCachedLearnedControls(refreshed)
                            scheduleIdea01PromotedRlcRecompute()
                            recomputeUpcomingRoadControlsNow()
                        }
                    }
                }
            }
            is RadarCommand.SyncOsmRoadControlsNow -> {
                syncOsmRoadControlsNowAsync(forceRefresh = command.forceRefresh)
            }
            RadarCommand.ClearOsmRoadControlsCache -> {
                roadControlOsmRefreshJob?.cancel()
                roadControlOsmRefreshJob = null
                roadControlOsmRefreshIsManual = false
                val inFlightIgnoredWrite = dropPendingIgnoredStopSignsPersist()
                roadControlLearningEngine.clearIgnoredStopSignsInMemory()
                roadControlLearningEngine.updateCachedExternalNodes(emptyList())
                roadControlLearningEngine.resetOsmRefreshThrottle()
                lastWeeklyRoadControlAttemptAtMs = 0L
                SettingsStore.updateRoadControlCacheSyncState { current ->
                    current.copy(
                        isSyncing = false,
                        cachedTrafficLightCount = 0,
                        cachedStopSignCount = 0,
                        lastSyncEpochMs = 0L,
                        lastError = null
                    )
                }
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        val cacheFile = roadControlDiskCacheFile()
                        val cleared = RoadControlLearningEngine.clearPersistedExternalNodes(cacheFile)
                        if (cleared || !cacheFile.exists()) {
                            roadControlLearningEngine.markExternalDiskCacheHydrated(true)
                        }
                    }
                    runCatching {
                        inFlightIgnoredWrite?.join()
                        RoadControlLearningEngine.clearIgnoredStopSigns(ignoredStopSignsFile())
                    }
                    runCatching { settingsStore.setRoadControlLastSyncEpochMs(0L) }
                }
                scheduleIdea01PromotedRlcRecompute()
                recomputeUpcomingRoadControlsNow()
                RadarAppState.appendLog(
                    "ROAD CTRL",
                    "Cleared cached OSM road controls & ignored stop signs (local overrides & lockouts preserved)"
                )
            }
            RadarCommand.ClearLearnedRoadControls -> {
                roadControlLearningEngine.clearPendingStops()
                lastRoadControlEvalAtMs = 0L
                RadarAppState.updateUpcomingRoadControls(emptyList())
                val remainingOsmLights = roadControlLearningEngine
                    .currentCachedExternalNodes()
                    .map { it.toCachedOsmRoadControl() }
                    .ifEmpty { RadarAppState.cachedOsmRoadControls.value }
                val mergedCameras = resolveMergedTrafficCamerasSnapshot()
                serviceScope.launch(Dispatchers.IO) {
                    try {
                        val removedCount = alertDbRepository.clearAllLearnedRoadControls(
                            remainingOsmTrafficLights = remainingOsmLights,
                            mergedCameras = mergedCameras
                        )
                        if (removedCount > 0) {
                            RadarAppState.appendLog(
                                "LOCKOUT",
                                "Cleaned up $removedCount orphaned RLC/MRCD lockout rule(s) after clearing road-control overrides"
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Non-fatal database reset error; keep service running cleanly.
                    }
                }
                RadarAppState.appendLog("ROAD CTRL", "Cleared all learned stop signs & traffic lights")
            }
            RadarCommand.RefreshRegionalCamerasNow -> {
                refreshRegionalCamerasNowAsync()
            }
            RadarCommand.DisconnectAndExit -> disconnectAndExitService()
            RadarCommand.FinishCarApp -> {
                // Handled directly by RadarCarAppService's session-bound command collector
            }
            else -> Unit
        }
    }

    private fun startInstantMuteExpiryWatcher() {
        instantMuteTimerJob?.cancel()
        instantMuteTimerJob = serviceScope.launch {
            RadarAppState.instantMuteUntilMs.collect { deadlineMs ->
                if (deadlineMs != null) {
                    val waitMs = deadlineMs - System.currentTimeMillis()
                    if (waitMs > 0L) {
                        delay(waitMs)
                    }
                    if (RadarAppState.instantMuteUntilMs.value == deadlineMs) {
                        val expiryNowMs = System.currentTimeMillis()
                        RadarAppState.cancelInstantMute()
                        unidenCoordinator.handleTimedMuteExpired(
                            cachedAutoMuteZones = cachedAutoMuteZones,
                            cachedLockoutRules = cachedLockoutRules,
                            nowMs = expiryNowMs,
                            gpsLossState = RadarAppState.gpsLossMuteState.value,
                            settings = RadarAppState.settings.value
                        )
                        syncCoordinatorMuteReasonLatch(expiryNowMs)
                    }
                }
            }
        }
    }

    private fun disconnectAndExitService() {
        if (isShuttingDown) return
        isShuttingDown = true
        lastHealthyCarHardwareLocAtMs = 0L
        if (activeVehicleSessionOpen) {
            saveParkedVehiclePinForActiveSession(
                reason = "DISCONNECT_AND_EXIT",
                useNonCancellableScope = true
            )
            activeVehicleSessionOpen = false
            activeVehicleSessionProfileId = null
        }
        if (deadReckoningEngine.isColdStartParkedPinActive()) {
            deadReckoningEngine.exitColdStartParkedPinMode()
            locationController.setColdStartParkedPinActive(false)
        }
        explicitTripEndPending = true
        arrivalBreadcrumbCutoffJob?.cancel()
        arrivalBreadcrumbCutoffJob = null
        clearPendingBreadcrumbQueue()
        breadcrumbRepository.markTripExplicitlyEnded()
        RadarAppState.markServiceUserStopped(true)
        RadarAppState.appendLog("SERVICE", "Trip complete & Android Auto disconnected — disconnecting and exiting")
        runCatching { voiceCoordinator.stopListening() }
        runCatching { NavigatorHolder.stopGuidance() }
        runCatching { adapterCoordinator.teardown() }
        stopSelf()
    }

    private fun isSimulationIsolationActive(): Boolean =
        RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isRunning.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()

    private fun isHealthyCarHardwareLocationActive(
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val sample = RadarAppState.carHardwareLocationSample.value
        if (sample == null) {
            lastHealthyCarHardwareLocAtMs = 0L
            return false
        }
        val loc = sample.location
        if (!loc.latitude.isFinite() || !loc.longitude.isFinite() ||
            (loc.latitude == 0.0 && loc.longitude == 0.0)
        ) {
            lastHealthyCarHardwareLocAtMs = 0L
            return false
        }
        if (loc.hasAccuracy() && !loc.accuracy.isFinite()) {
            lastHealthyCarHardwareLocAtMs = 0L
            return false
        }
        val normalizedCarAccuracy = normalizeCarLocAccuracyMeters(
            hasAccuracy = loc.hasAccuracy(),
            accuracyMeters = if (loc.hasAccuracy()) loc.accuracy else null
        )
        val active = shouldSuppressPhoneGnssForActiveCarLoc(
            lastHealthyCarLocAtMs = lastHealthyCarHardwareLocAtMs,
            nowMs = nowMs,
            carLocAccuracyMeters = normalizedCarAccuracy,
            carLocHasAccuracy = true,
            freshnessWindowMs = CAR_LOC_EXCLUSIVE_FRESHNESS_MS
        )
        if (!active && lastHealthyCarHardwareLocAtMs > 0L) {
            lastHealthyCarHardwareLocAtMs = 0L
        }
        return active
    }

    private fun handleLocationUpdate(location: Location, fromSimulation: Boolean = false) {
        val nowMs = System.currentTimeMillis()
        val isCarHardwareLoc = !fromSimulation && location.provider == CAR_HARDWARE_LOCATION_PROVIDER
        if (!fromSimulation && !isCarHardwareLoc && !isSimulationIsolationActive()) {
            val isSyntheticProvider =
                location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING ||
                    location.provider == SelfModeDriveReplayEngine.PROVIDER_SIMULATION_REPLAY
            val hasValidRawAcc = location.hasAccuracy() &&
                location.accuracy.isFinite() &&
                location.accuracy > 0f
            val acc = if (hasValidRawAcc) location.accuracy else Float.NaN
            if (!isSyntheticProvider && hasValidRawAcc) {
                lastRawPhoneGnssFixAtMs = nowMs
                lastRawPhoneGnssAccuracyMeters = acc
                if (location.latitude.isFinite() &&
                    location.longitude.isFinite() &&
                    !(location.latitude == 0.0 && location.longitude == 0.0)
                ) {
                    lastRawPhoneGnssLat = location.latitude
                    lastRawPhoneGnssLng = location.longitude
                }
                lastRawPhoneGnssSpeedMph = if (location.hasSpeed() &&
                    location.speed.isFinite() &&
                    location.speed >= 0f
                ) {
                    location.speed * SpeedSourceArbitrator.MPS_TO_MPH
                } else {
                    Double.NaN
                }
            }
            // Advance phoneGnssSolidLockStreak on hardware GPS_PROVIDER fixes or FUSED fixes
            // corroborated by an explicit fresh GnssStatus callback (>= 4 satellites usedInFix
            // and raw accuracy <= 15.0m; never permissive 0L fallback or coarse Wi-Fi FLP).
            val hasExplicitOutdoorPhoneSkyLock = lastGnssStatusAtMs > 0L &&
                (nowMs - lastGnssStatusAtMs) in 0L..GpsSignalLossMonitor.GNSS_STATUS_FRESHNESS_MS &&
                lastGnssSatellitesUsedInFix >= GpsSignalLossMonitor.OUTDOOR_SKY_LOCK_MIN_SATELLITES_USED &&
                hasValidRawAcc &&
                acc in 0.01f..GpsSignalLossMonitor.OUTDOOR_SKY_LOCK_MAX_ACCURACY_METERS
            val isTrueSatelliteSolidFix = !isSyntheticProvider &&
                GpsSignalLossMonitor.isEligiblePhoneGnssProviderForSolidLock(
                    provider = location.provider,
                    hasExplicitOutdoorPhoneSkyLock = hasExplicitOutdoorPhoneSkyLock
                ) &&
                hasValidRawAcc &&
                acc <= GpsSignalLossMonitor.GARAGE_SOLID_LOCK_MAX_ACCURACY_METERS
            val effSpeedNow = resolveEffectiveGarageVehicleSpeedMph(nowMs)
            val alreadyLatchedNow = GpsSignalLossMonitor.isSavedGarageMuteActive(
                RadarAppState.gpsLossMuteState.value
            )
            val inSavedGarageNow = findMatchingSavedGarageZoneAtGarageSpeed(
                lat = location.latitude,
                lng = location.longitude,
                effectiveSpeedMph = effSpeedNow,
                isAlreadyLatched = alreadyLatchedNow
            ) != null
            val rawR8LostInSavedGarage = inSavedGarageNow &&
                isRawDetectorGpsLostAtGarageSpeed(effSpeedNow)
            val indoorSatLossInSavedGarage = inSavedGarageNow &&
                isIndoorPhoneGnssSatelliteLossActive(nowMs, alreadyLatchedNow)
            val hasConfirmedOutdoorLock = computeHasConfirmedOutdoorSkyOrDepartureLock(nowMs)
            val hasSkyLock = hasExplicitOutdoorPhoneSkyLock || hasRealOutdoorPhoneSatelliteSkyLock(nowMs)
            val qualifiedPhoneSolid = GpsSignalLossMonitor.canQualifyOutdoorSolidLockTick(
                source = GpsSignalLossMonitor.Companion.SolidLockSource.PHONE_GNSS,
                rawIsSolid = isTrueSatelliteSolidFix,
                isDetectorGpsLostInSavedGarageZone = rawR8LostInSavedGarage,
                isIndoorPhoneGnssSatelliteLossInSavedGarageZone = indoorSatLossInSavedGarage,
                hasRealPhoneSatelliteSkyLock = hasSkyLock,
                hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorLock
            )
            phoneGnssSolidLockStreak = GpsSignalLossMonitor.updateSolidLockSourceStreak(
                previous = phoneGnssSolidLockStreak,
                isSolidNow = qualifiedPhoneSolid,
                nowMs = nowMs
            )
            gpsSignalLossMonitor.recordSolidLockSourceTick(
                source = GpsSignalLossMonitor.Companion.SolidLockSource.PHONE_GNSS,
                rawIsSolid = isTrueSatelliteSolidFix,
                nowMs = nowMs,
                isDetectorGpsLostInSavedGarageZone = rawR8LostInSavedGarage,
                isIndoorPhoneGnssSatelliteLossInSavedGarageZone = indoorSatLossInSavedGarage,
                hasRealPhoneSatelliteSkyLock = hasSkyLock,
                hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorLock
            )
            maybeReleaseGarageMuteForPerSourceSolidLock(nowMs, hasConfirmedOutdoorLock)
        }
        if (!fromSimulation &&
            !isCarHardwareLoc &&
            !deadReckoningEngine.isColdStartParkedPinActive() &&
            isHealthyCarHardwareLocationActive(nowMs)
        ) {
            RadarAppState.recordLivePhoneGnssFix(location, nowMs)
            return
        }
        val enrichedLocation = enrichLocationSpeed(location).apply {
            if (isCarHardwareLoc && (!hasAccuracy() || !accuracy.isFinite() || accuracy <= 0f)) {
                accuracy = CAR_LOC_DEFAULT_ACCURACY_METERS
            }
        }
        if (!fromSimulation) {
            SelfModeDriveReplayEngine.onLiveDeviceGnssLocation(enrichedLocation)
            if (isSimulationIsolationActive()) {
                return
            }
            maybeReleaseGarageMuteForPerSourceSolidLock(nowMs)
            syncPostVehicleDisconnectNavigationState(nowMs)
        }
        var passedColdStartSolidLock = false
        if (!fromSimulation && deadReckoningEngine.isColdStartParkedPinActive()) {
            val accuracyMeters = if (enrichedLocation.hasAccuracy()) enrichedLocation.accuracy else null
            speedSourceArbitrator.onGpsCondition(
                accuracyMeters = accuracyMeters,
                isGpsLost = true
            )
            val r8ConnectedNow = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
            val arbitratedColdStart = speedSourceArbitrator.resolve(
                r8Connected = r8ConnectedNow,
                nowMs = nowMs,
                supportsDetectorGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps,
                gpsAccuracyMeters = accuracyMeters,
                isGpsLost = true
            )
            RadarAppState.updateResolvedSpeedAndLimit(
                speedMph = arbitratedColdStart.speedMph,
                speedLimitMph = arbitratedColdStart.speedLimitMph,
                snapshot = arbitratedColdStart.snapshot
            )
            syncTelemetryPeakGateContext(arbitratedColdStart.speedMph)
            unidenCoordinator.reevaluateActiveAlertForSpeedOrLimitChange(
                speedMph = arbitratedColdStart.speedMph,
                speedLimitMph = arbitratedColdStart.speedLimitMph,
                cachedAutoMuteZones = cachedAutoMuteZones,
                cachedLockoutRules = cachedLockoutRules,
                nowMs = nowMs
            )
            syncCoordinatorMuteReasonLatch(nowMs)
            val activeColdStartPinPt = deadReckoningEngine.activeColdStartPinPoint()
            val coldStartFixPt = LatLngPoint(enrichedLocation.latitude, enrichedLocation.longitude)
            val rawPinDistBeforeGate = activeColdStartPinPt?.let { pinPt ->
                AheadFilter.haversineMeters(pinPt, coldStartFixPt)
            }
            val homeOrWorkFavDistBeforeGate = RadarAppState.favoriteDestinations.value
                .asSequence()
                .filter { fav ->
                    fav.slotType == FavoriteSlotType.HOME ||
                        fav.slotType == FavoriteSlotType.WORK ||
                        fav.id == favoriteStreetLockState.lockedFavoriteId
                }
                .map { fav -> distanceToFavoriteOrDrivewayMeters(coldStartFixPt, fav) }
                .filter { it.isFinite() }
                .minOrNull()
            val drivewayCreepSpeedMph = maxOf(
                arbitratedColdStart.speedMph,
                resolveCarHardwareSpeedMph(nowMs) ?: 0.0,
                if (enrichedLocation.hasSpeed() && enrichedLocation.speed.isFinite()) {
                    enrichedLocation.speed * SpeedSourceArbitrator.MPS_TO_MPH
                } else {
                    0.0
                }
            )
            val drivewayAnchorDistMeters = if (homeOrWorkFavDistBeforeGate != null) {
                listOfNotNull(homeOrWorkFavDistBeforeGate, rawPinDistBeforeGate).minOrNull()
            } else if (!favoriteStreetLockState.lockedStreet.isNullOrBlank()) {
                rawPinDistBeforeGate
            } else {
                null
            }
            val holdPinForDrivewayCreep = shouldHoldColdStartPinDuringDrivewayCreep(
                speedMph = drivewayCreepSpeedMph,
                distanceFromPinMeters = drivewayAnchorDistMeters,
                isNoGpsGarageExitDr = deadReckoningEngine.isNoGpsGarageExitColdStartDrActive()
            )
            val gateResult = if (holdPinForDrivewayCreep) {
                null
            } else {
                deadReckoningEngine.evaluateColdStartSolidLockFix(
                    location = enrichedLocation,
                    arbitratedSpeedMph = arbitratedColdStart.speedMph,
                    nowMs = nowMs
                )
            }
            if (gateResult != null) {
                RadarAppState.updateDeadReckoningState(gateResult.state)
            }
            if (holdPinForDrivewayCreep || gateResult?.suppressedFix == true) {
                val hasConfirmedOutdoorLockNow = computeHasConfirmedOutdoorSkyOrDepartureLock(nowMs)
                if (isCarHardwareLoc || hasConfirmedOutdoorLockNow) {
                    val activeRoadForMonitor = RadarAppState.currentRoadName.value
                        ?: RadarAppState.navStepPreview.value?.roadName
                        ?: lastKnownStreet
                    val carHwMph = resolveCarHardwareSpeedMph(nowMs)
                    val isDetectorGpsLost = resolveDetectorGpsLostForGarageMode(
                        effectiveSpeedMph = listOfNotNull(
                            carHwMph?.takeIf { it.isFinite() },
                            arbitratedColdStart.speedMph.takeIf { it.isFinite() }
                        ).maxOrNull(),
                        nowMs = nowMs
                    )
                    val hasSolidReleaseNow = computeHasPerSourceSolidLockRelease(
                        nowMs = nowMs,
                        hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorLockNow
                    )
                    val (carLossState, carMatchedZone) = gpsSignalLossMonitor.onLocationUpdate(
                        location = enrichedLocation,
                        roadName = activeRoadForMonitor,
                        savedZones = cachedGpsLossZones,
                        nowMs = nowMs,
                        speedMph = arbitratedColdStart.speedMph,
                        carHardwareSpeedMph = carHwMph,
                        isDetectorGpsLost = isDetectorGpsLost,
                        hasPerSourceSolidLockRelease = hasSolidReleaseNow,
                        hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorLockNow
                    )
                    handleGpsLossStateTransition(carLossState, carMatchedZone, nowMs, hasSolidReleaseNow)
                }
                if (!(deadReckoningEngine.isAnyColdStartDrActive() && hasAltitudeAccuracyLock)) {
                    suppressColdStartHudAltitude(nowMs)
                }
                val wakeMph = maxOf(
                    resolveCarHardwareSpeedMph(nowMs) ?: 0.0,
                    arbitratedColdStart.speedMph
                )
                if (wakeMph >= LocationTrackingController.COLD_START_WAKE_SPEED_MPH) {
                    locationController.wakeFromExternalSpeed(
                        speedMph = wakeMph,
                        isNavigating = RadarAppState.activeDestination.value != null,
                        nowMs = nowMs
                    )
                }
                return
            }
            passedColdStartSolidLock = gateResult?.solidLockPassed == true
            if (passedColdStartSolidLock) {
                sessionHadSolidGpsLock = true
                lastSolidLockExitGatePassedAtMs = nowMs
                resetSpeedLimitJumpDebouncerForProvider(speedLimitProvider)
                locationController.setColdStartParkedPinActive(false)
                if (isCarHardwareLoc) {
                    lastHealthyCarHardwareLocAtMs = nowMs
                }
                val rawPinDist = rawPinDistBeforeGate
                val lockedFavDist = computeDistanceFromLockedFavoriteMeters(
                    enrichedLocation,
                    favoriteStreetLockState.lockedFavoriteId
                )
                val departureDistFromPin = listOfNotNull(rawPinDist, lockedFavDist, homeOrWorkFavDistBeforeGate)
                    .filter { it.isFinite() }
                    .minOrNull()
                val departureSpeedMph = drivewayCreepSpeedMph
                val activeGarageMuteAtExit = RadarAppState.gpsLossMuteState.value.isMutedForGpsLoss
                if (shouldClearGarageLockOnColdStartExit(
                        previousLockedStreet = favoriteStreetLockState.lockedStreet ?: garageLockedRoadName,
                        departureSpeedMph = departureSpeedMph,
                        departureDistanceFromPinMeters = departureDistFromPin,
                        isGarageMuteActive = activeGarageMuteAtExit
                    )
                ) {
                    clearStaleGarageLockedStreet(
                        nowMs = nowMs,
                        releasedFavoriteId = favoriteStreetLockState.lockedFavoriteId
                    )
                    speedLimitProvider.resetQueryThrottleOnStreetUnlock()
                }
                RadarAppState.appendLog(
                    "PARKED PIN",
                    "Solid-Lock Exit Gate passed (acc=${accuracyMeters?.roundToInt() ?: -1}m) — handing over to live GPS"
                )
            }
        }
        if (!fromSimulation && !isCarHardwareLoc) {
            RadarAppState.recordLivePhoneGnssFix(enrichedLocation, nowMs)
        }
        val isDegradedFix = !fromSimulation &&
            !passedColdStartSolidLock &&
            deadReckoningEngine.isDegradedAccuracyFix(enrichedLocation, nowMs)
        if (isDegradedFix) {
            updateImuSensorRegistration(needImu = true, nowMs = nowMs)
        }
        val drState = if (passedColdStartSolidLock) {
            deadReckoningEngine.currentStateSnapshot(nowMs)
        } else {
            deadReckoningEngine.onLiveGnssFix(enrichedLocation, nowMs)
        }
        RadarAppState.updateDeadReckoningState(drState)
        if (isDegradedFix) {
            // Even while holding marker steady during a > 35m fix, keep HUD speed live from
            // CarHardware wheel speed (or R8 GPS) and allow external speed signals >= 2.0 mph
            // to wake GPS polling out of 4s stationary cadence.
            val accuracyMeters = if (enrichedLocation.hasAccuracy()) enrichedLocation.accuracy else null
            val isGpsLostNow = RadarAppState.gpsLossMuteState.value.isGpsLost
            speedSourceArbitrator.onGpsCondition(
                accuracyMeters = accuracyMeters,
                isGpsLost = isGpsLostNow
            )
            val carHwMph = RadarAppState.carHardwareSpeedMps.value
                ?.takeIf { it.isFinite() && it >= 0.0 }
                ?.times(SpeedSourceArbitrator.MPS_TO_MPH)
                ?: 0.0
            val r8ConnectedNow = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
            val arbitratedNow = speedSourceArbitrator.resolve(
                r8Connected = r8ConnectedNow,
                nowMs = nowMs,
                supportsDetectorGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps,
                gpsAccuracyMeters = accuracyMeters,
                isGpsLost = isGpsLostNow
            )
            RadarAppState.updateResolvedSpeedAndLimit(
                speedMph = arbitratedNow.speedMph,
                speedLimitMph = arbitratedNow.speedLimitMph,
                snapshot = arbitratedNow.snapshot
            )
            syncTelemetryPeakGateContext(arbitratedNow.speedMph)
            unidenCoordinator.reevaluateActiveAlertForSpeedOrLimitChange(
                speedMph = arbitratedNow.speedMph,
                speedLimitMph = arbitratedNow.speedLimitMph,
                cachedAutoMuteZones = cachedAutoMuteZones,
                cachedLockoutRules = cachedLockoutRules,
                nowMs = nowMs
            )
            syncCoordinatorMuteReasonLatch(nowMs)
            // Keep phone GNSS health monitor updated on live 35m..85m fixes so exiting a garage
            // with active phone GNSS never starves the 6.5s watchdog into a false GPS LOST banner.
            val activeRoadForMonitor = RadarAppState.currentRoadName.value
                ?: RadarAppState.navStepPreview.value?.roadName
                ?: lastKnownStreet
            val carHwSpeedNow = resolveCarHardwareSpeedMph(nowMs)
            val isDetectorGpsLost = resolveDetectorGpsLostForGarageMode(
                effectiveSpeedMph = listOfNotNull(
                    carHwSpeedNow?.takeIf { it.isFinite() },
                    arbitratedNow.speedMph.takeIf { it.isFinite() }
                ).maxOrNull()
            )
            val hasConfirmedOutdoorLockNow = computeHasConfirmedOutdoorSkyOrDepartureLock(nowMs)
            val hasSolidReleaseNow = computeHasPerSourceSolidLockRelease(
                nowMs = nowMs,
                hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorLockNow
            )
            val (degradedLossState, degradedMatchedZone) = gpsSignalLossMonitor.onLocationUpdate(
                location = enrichedLocation,
                roadName = activeRoadForMonitor,
                savedZones = cachedGpsLossZones,
                nowMs = nowMs,
                speedMph = arbitratedNow.speedMph,
                carHardwareSpeedMph = carHwSpeedNow,
                isDetectorGpsLost = isDetectorGpsLost,
                hasPerSourceSolidLockRelease = hasSolidReleaseNow,
                hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorLockNow
            )
            handleGpsLossStateTransition(degradedLossState, degradedMatchedZone, nowMs, hasSolidReleaseNow)
            val externalWakeMph = maxOf(carHwMph, arbitratedNow.speedMph)
            if (externalWakeMph >= LocationTrackingController.STATIONARY_THRESHOLD_MPH) {
                locationController.wakeFromExternalSpeed(
                    speedMph = externalWakeMph,
                    isNavigating = RadarAppState.activeDestination.value != null,
                    nowMs = nowMs
                )
            }
            // Forward live urban/pocket GNSS fixes up to 85m accuracy to NavigatorHolder (and RadarAppState
            // when dead-reckoning is not actively projecting) so turns under tree cover or buildings
            // never starve off-route detection, while strictly gating persistent breadcrumbs to <= 35m.
            if (shouldForwardUrbanGnssToNavigator(enrichedLocation)) {
                if (!drState.isActive && !drState.isReconciling) {
                    RadarAppState.updateLocation(enrichedLocation)
                }
                NavigatorHolder.onLocationUpdated(enrichedLocation)
                reconcileActiveNavStepTransitionIfNeeded(
                    location = enrichedLocation,
                    speedMph = arbitratedNow.speedMph,
                    nowMs = nowMs,
                    triggerRoadControlRecompute = true
                )
                if (!fromSimulation &&
                    !RadarAppState.gpsLossMuteState.value.isMutedForGpsLoss &&
                    arbitratedNow.speedMph.isFinite() &&
                    arbitratedNow.speedMph >= AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH
                ) {
                    pollingCoordinator.refreshSpeedLimitIfNeeded(
                        enrichedLocation,
                        currentPollingState.speedLimitIntervalSec
                    )
                    syncActiveStreetAndRefreshResidentialAddress(
                        location = enrichedLocation,
                        speedMph = arbitratedNow.speedMph,
                        nowMs = nowMs
                    )
                }
            }
            evaluatePostArrivalBreadcrumbCutoff(arbitratedNow.speedMph, nowMs)
            if (isAccurateEnoughForBreadcrumbRecording(enrichedLocation)) {
                recordBreadcrumbIfMoved(enrichedLocation, arbitratedNow.speedMph, nowMs)
            }
            evaluatePostVehicleDisconnectCampusAutoEnd(
                nowMs = nowMs,
                locationOverride = enrichedLocation,
                fromSimulation = fromSimulation
            )
            return
        }
        val currentPt = LatLngPoint(enrichedLocation.latitude, enrichedLocation.longitude)
        val inTunnelOrGarage = TunnelDeadReckoningEngine.isPointInTomTomTunnel(
            point = currentPt,
            routePoints = RadarAppState.routePoints.value,
            tunnelPointRanges = RadarAppState.routeTunnelPointRanges.value
        ) || TunnelDeadReckoningEngine.isWithinParkingGarageProximity(
            point = currentPt,
            activeDestination = RadarAppState.activeDestination.value,
            routePois = RadarAppState.routePois.value
        )
        updateImuSensorRegistration(
            needImu = drState.isActive || drState.isReconciling || inTunnelOrGarage,
            nowMs = nowMs
        )
        if (drState.isReconciling) {
            startGnssRecoveryReconciliation()
        } else {
            drReconcileJob?.cancel()
            if (!fromSimulation) {
                RadarAppState.updateLocation(enrichedLocation, applyRawSpeed = false)
                NavigatorHolder.onLocationUpdated(enrichedLocation)
                maybePersistValidGpsFix(enrichedLocation)
            }
        }
        evaluatePostVehicleDisconnectCampusAutoEnd(
            nowMs = nowMs,
            locationOverride = enrichedLocation,
            fromSimulation = fromSimulation
        )
        reconcileActiveNavStepTransitionIfNeeded(
            location = enrichedLocation,
            speedMph = RadarAppState.currentSpeedMph.value,
            nowMs = nowMs,
            triggerRoadControlRecompute = false
        )
        if (!fromSimulation) {
            val lat = enrichedLocation.latitude
            val lng = enrichedLocation.longitude
            val existingWeather = RadarAppState.ambientWeather.value
            if (AmbientWeatherRepository.shouldRefresh(existingWeather, lat, lng, nowMs)) {
                serviceScope.launch {
                    val fetched = ambientWeatherRepository.fetchIfNeeded(
                        currentSnapshot = RadarAppState.ambientWeather.value,
                        latitude = lat,
                        longitude = lng,
                        nowMs = nowMs
                    )
                    if (fetched != null) {
                        RadarAppState.updateAmbientWeather(fetched)
                    }
                }
            }
        }

        RadarAppState.enforceMuteExpirations(nowMs)
        val settings = RadarAppState.settings.value
        val r8Connected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
        val fixAccuracyMeters = if (enrichedLocation.hasAccuracy()) enrichedLocation.accuracy else null
        val isGpsLostNow = RadarAppState.gpsLossMuteState.value.isGpsLost
        if (isCarHardwareLoc && location.hasSpeed()) {
            speedSourceArbitrator.onGpsCondition(
                accuracyMeters = fixAccuracyMeters,
                isGpsLost = false
            )
        } else if (enrichedLocation.hasSpeed()) {
            speedSourceArbitrator.onGpsSpeed(
                speedMph = enrichedLocation.speed * SpeedSourceArbitrator.MPS_TO_MPH,
                nowMs = nowMs,
                accuracyMeters = fixAccuracyMeters,
                isGpsLost = isGpsLostNow
            )
        } else {
            speedSourceArbitrator.onGpsCondition(
                accuracyMeters = fixAccuracyMeters,
                isGpsLost = if (isCarHardwareLoc) false else isGpsLostNow
            )
        }
        val supportsDetectorGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps
        val resolvedSpeedTelemetry = speedSourceArbitrator.resolve(
            r8Connected = r8Connected,
            nowMs = nowMs,
            supportsDetectorGps = supportsDetectorGps,
            gpsAccuracyMeters = fixAccuracyMeters,
            isGpsLost = isGpsLostNow
        )
        RadarAppState.updateResolvedSpeedAndLimit(
            speedMph = resolvedSpeedTelemetry.speedMph,
            speedLimitMph = resolvedSpeedTelemetry.speedLimitMph,
            snapshot = resolvedSpeedTelemetry.snapshot
        )
        val speedMph = resolvedSpeedTelemetry.speedMph
        syncTelemetryPeakGateContext(speedMph)
        updateAutoLockoutOdometer(enrichedLocation, speedMph)
        if (!fromSimulation) {
            updateSteadyApproachTracking(enrichedLocation, speedMph)
        }
        if (speedMph >= LockoutEngine.LOW_SPEED_HEADING_GUARD_MPH &&
            enrichedLocation.hasBearing() &&
            enrichedLocation.bearing.isFinite()
        ) {
            lastValidHeadingDeg = enrichedLocation.bearing.toDouble()
        }
        unidenCoordinator.reevaluateActiveAlertForSpeedOrLimitChange(
            speedMph = speedMph,
            speedLimitMph = resolvedSpeedTelemetry.speedLimitMph,
            cachedAutoMuteZones = cachedAutoMuteZones,
            cachedLockoutRules = cachedLockoutRules,
            nowMs = nowMs
        )
        syncCoordinatorMuteReasonLatch(nowMs)

        // Convert raw WGS84 ellipsoidal Location.altitude to Mean Sea Level (MSL) orthometric
        // altitude before feeding TelemetryGaugeTracker's barometer + GPS complementary filter,
        // keeping HUD altitude suppressed ("ALT --") while in Cold-Start Parked-Pin Mode or
        // until horizontal GPS accuracy settles strictly below 15m.
        val meetsAltitudeAccuracyLock = enrichedLocation.hasAccuracy() &&
            enrichedLocation.accuracy.isFinite() &&
            enrichedLocation.accuracy > 0f &&
            enrichedLocation.accuracy < ALTITUDE_LOCK_ACCURACY_METERS
        val allowColdStartBaroAltitude = deadReckoningEngine.isAnyColdStartDrActive() && hasAltitudeAccuracyLock
        val suppressAltitudeNow = (deadReckoningEngine.isColdStartParkedPinActive() && !allowColdStartBaroAltitude) ||
            (!hasAltitudeAccuracyLock && !meetsAltitudeAccuracyLock)
        if (suppressAltitudeNow) {
            suppressColdStartHudAltitude(nowMs)
        } else {
            val mslAltitudeMeters = MslAltitudeConverter.toMslAltitudeMeters(enrichedLocation)
            val gaugeSnapshot = telemetryGaugeTracker.onGpsAltitudeFix(
                hasAltitude = mslAltitudeMeters != null,
                altitudeMeters = mslAltitudeMeters ?: Double.NaN,
                hasAccuracy = enrichedLocation.hasAccuracy(),
                accuracyMeters = if (enrichedLocation.hasAccuracy()) enrichedLocation.accuracy else Float.MAX_VALUE,
                nowMs = nowMs,
                speedMph = speedMph
            )
            val fusedMslMeters = gaugeSnapshot.takeIf { it.isAltitudeLocked }?.currentAltitudeMeters
            val (resolvedAltFeet, nextAltLock) = if (fusedMslMeters != null && fusedMslMeters.isFinite()) {
                (fusedMslMeters * 3.2808399).roundToInt() to true
            } else {
                resolveLockedAltitudeFeet(
                    hasAltitude = mslAltitudeMeters != null,
                    altitudeMeters = mslAltitudeMeters ?: Double.NaN,
                    hasAccuracy = enrichedLocation.hasAccuracy(),
                    accuracyMeters = enrichedLocation.accuracy,
                    hasEverLocked = hasAltitudeAccuracyLock,
                    previousAltitudeFeet = lastAltitudeFeet,
                    suppressForColdStart = deadReckoningEngine.isColdStartParkedPinActive() && !allowColdStartBaroAltitude
                )
            }
            hasAltitudeAccuracyLock = nextAltLock
            val canonicalMeters = if (nextAltLock) {
                fusedMslMeters ?: resolvedAltFeet?.let { it / 3.2808399 }
            } else {
                null
            }
            RadarAppState.updateCanonicalAltitudeMsl(canonicalMeters)
            val nextAltFeet = if (nextAltLock) resolvedAltFeet else null
            if (nextAltFeet != lastAltitudeFeet) {
                lastAltitudeFeet = nextAltFeet
                publishFreeDriveLocationInfo(nowMs)
            }
        }
        evaluateTelemetrySensorLifecycle(nowMs)

        // Monitor GPS signal health for parking garage / dead-zone radar auto-mute
        val activeRoadName = RadarAppState.currentRoadName.value
            ?: RadarAppState.navStepPreview.value?.roadName
            ?: lastKnownStreet
        val carHwSpeedForMonitor = resolveCarHardwareSpeedMph(nowMs)
        val isDetectorGpsLost = resolveDetectorGpsLostForGarageMode(
            effectiveSpeedMph = listOfNotNull(
                carHwSpeedForMonitor?.takeIf { it.isFinite() },
                speedMph.takeIf { it.isFinite() }
            ).maxOrNull(),
            nowMs = nowMs
        )
        val hasConfirmedOutdoorSkyOrDepartureLock = if (fromSimulation) {
            false
        } else {
            computeHasConfirmedOutdoorSkyOrDepartureLock(nowMs)
        }
        val hasPerSourceSolidLockRelease = if (fromSimulation) {
            false
        } else {
            computeHasPerSourceSolidLockRelease(
                nowMs = nowMs,
                hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
            )
        }
        val (gpsLossState, matchedLossZone) = gpsSignalLossMonitor.onLocationUpdate(
            location = enrichedLocation,
            roadName = activeRoadName,
            savedZones = cachedGpsLossZones,
            nowMs = nowMs,
            speedMph = speedMph,
            carHardwareSpeedMph = carHwSpeedForMonitor,
            isDetectorGpsLost = isDetectorGpsLost,
            hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
            hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
        )
        handleGpsLossStateTransition(gpsLossState, matchedLossZone, nowMs, hasPerSourceSolidLockRelease)
        val corroboratedCarSpeedMph = if (fromSimulation) null else carHwSpeedForMonitor
        val isTripSpeedRecovering = !fromSimulation && (
            RadarAppState.gpsLossMuteState.value.isGpsLost ||
                drState.isActive ||
                drState.isReconciling
            )
        RadarAppState.updateActiveTrip(
            tripTracker.onLocationSample(
                location = enrichedLocation,
                nowMs = nowMs,
                corroboratedCarSpeedMph = corroboratedCarSpeedMph,
                isGpsLostOrRecovering = isTripSpeedRecovering
            )
        )
        evaluateAndPublishStandaloneLockoutCue(enrichedLocation)

        // Feed real-time Performance Statistics telemetry engine
        feedPerformanceSample(speedMph = speedMph, nowMs = nowMs)

        // Record 7-day map breadcrumbs asynchronously (both Free Drive & Active Navigation)
        evaluatePostArrivalBreadcrumbCutoff(speedMph, nowMs)
        recordBreadcrumbIfMoved(enrichedLocation, speedMph, nowMs)

        locationController.updateMotionState(
            speedMph = speedMph,
            isNavigating = RadarAppState.activeDestination.value != null,
            nowMs = nowMs
        )

        // Location-based Highway vs City mode classification (use current road only, never next turn street)
        val prevEnvMode = currentDrivingProfile.mode
        val roadNameForMode = RadarAppState.currentRoadName.value
            ?: RadarAppState.activeNavigationState.value.takeIf { it.isActive }?.let { nav ->
                resolveCurrentEnteredLegRoadForNav(nav)
                    ?: nav.currentRoad.takeIf { it.isNotBlank() }
                    ?: nav.activeStep?.roadName?.takeIf { it.isNotBlank() }
            }
            ?: lastKnownStreet.takeIf { it.isNotBlank() }
        val envProfile = locationDrivingModeClassifier.evaluate(
            roadName = roadNameForMode,
            roadUseTags = RadarAppState.currentRoadUseTags.value,
            speedLimitMph = RadarAppState.speedLimitMph.value,
            speedMph = speedMph,
            nowMs = nowMs
        )
        currentDrivingProfile = envProfile
        RadarAppState.updateDrivingEnvironmentMode(envProfile.mode)
        val envModeChanged = envProfile.mode != prevEnvMode
        if (envModeChanged) {
            RadarAppState.appendLog(
                "DRIVE MODE",
                "Switched to ${envProfile.mode.displayName} (${envProfile.reason})"
            )
            val rawNow = RadarAppState.rawSabreAlerts.value
            applyAheadFilterAndCheckAlerts(enrichedLocation, rawNow)
            pollingCoordinator.wakeLoops()
        }

        val prevPolling = currentPollingState
        val nextPolling = pollingPolicy.onSpeedSample(speedMph, settings, nowMs)
        currentPollingState = nextPolling
        RadarAppState.updatePollingModeState(nextPolling)
        if (nextPolling.tier != prevPolling.tier) {
            val transitionSummary = nextPolling.lastTransitionReason.ifBlank {
                "${prevPolling.tier.label} -> ${nextPolling.tier.label}"
            }
            RadarAppState.appendLog("POLLING", "WzSabre cadence: $transitionSummary")
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.TX,
                "Adaptive polling: $transitionSummary"
            )
            if (!nextPolling.isSabrePaused &&
                (prevPolling.isSabrePaused ||
                    nextPolling.sabreIntervalSec < prevPolling.sabreIntervalSec ||
                    nextPolling.trafficIntervalSec != prevPolling.trafficIntervalSec)
            ) {
                pollingCoordinator.wakeLoops()
            }
        }

        unidenCoordinator.evaluateSpeedMode(
            location = enrichedLocation,
            isConnected = r8Connected,
            settings = settings,
            nowMs = nowMs,
            drivingMode = envProfile.mode
        )

        pollingCoordinator.refreshSpeedLimitIfNeeded(enrichedLocation, nextPolling.speedLimitIntervalSec)
        if (!fromSimulation) {
            syncActiveStreetAndRefreshResidentialAddress(
                location = enrichedLocation,
                speedMph = speedMph,
                nowMs = nowMs
            )
        }

        if (nowMs - lastSpatialEvalAtMs >= 1_200L) {
            lastSpatialEvalAtMs = nowMs
            val raw = RadarAppState.rawSabreAlerts.value
            if (!envModeChanged && raw.isNotEmpty()) {
                applyAheadFilterAndCheckAlerts(
                    location = enrichedLocation,
                    rawAlerts = raw,
                    refreshRiskImmediately = false
                )
            }
            evaluatePredictiveHotspots(enrichedLocation)
            val zoneState = avgSpeedTracker.onLocationAndAlerts(
                location = enrichedLocation,
                speedMph = speedMph,
                postedLimitMph = RadarAppState.speedLimitMph.value,
                alertsAhead = RadarAppState.filteredSabreAlerts.value,
                enabled = settings.averageSpeedZonesEnabled,
                nowMs = nowMs
            )
            RadarAppState.updateAverageSpeedZone(zoneState)
            if (zoneState.active && zoneState.isOverLimit && zoneState.zoneId != lastAvgSpeedWarningZoneId) {
                lastAvgSpeedWarningZoneId = zoneState.zoneId
                val speedQuiet = VoiceAlertPolicy.shouldSuppressVoiceForSpeed(
                    currentSpeedMph = speedMph,
                    speedLimitMph = RadarAppState.speedLimitMph.value,
                    settings = settings
                )
                if (!speedQuiet &&
                    !RadarAppState.isManualMuteActive(nowMs) &&
                    !RadarAppState.isInstantMuteActive(nowMs) &&
                    RadarAppState.activeStandaloneLockoutCue.value == null
                ) {
                    val recMph = (zoneState.recommendedExitSpeedMph ?: zoneState.speedLimitMph.toDouble()).toInt()
                    audioManager.speak(
                        message = "Average speed zone, cruise at $recMph miles per hour.",
                        queueFlush = false,
                        isThreatAlert = true
                    )
                }
            } else if (!zoneState.active) {
                lastAvgSpeedWarningZoneId = null
            }

            refreshEnforcementRiskState()
            refreshThreatSegmentsIfNeeded()
            evaluateTrafficCamerasAhead(enrichedLocation, speedMph, settings, nowMs)
            maybeRunWeeklyWifiCameraRefreshAsync(enrichedLocation, nowMs)
            if (settings.showRoadControlsEnabled) {
                maybeRefreshOsmRoadControlsAsync(enrichedLocation, settings, nowMs)
                maybeRunWeeklyWifiRoadControlRefreshAsync(enrichedLocation, nowMs)
            }

            unidenCoordinator.flushIfIdle(nowMs) { completed ->
                handleCompletedEncounter(completed)
            }
            pollingCoordinator.refreshRoutePoisIfNeeded(force = false)
            pollingCoordinator.refreshFavoriteEtasIfNeeded(force = false)
        }

        if (settings.showRoadControlsEnabled) {
            val liveRoadForControls = RadarAppState.currentRoadName.value
                ?.takeIf { it.isNotBlank() }
                ?: roadNameForMode
                ?: activeRoadName
            processRoadControlTickAsync(
                location = enrichedLocation,
                speedMph = speedMph,
                settings = settings,
                roadName = liveRoadForControls,
                nowMs = nowMs
            )
        } else {
            lastRoadControlEvalAtMs = 0L
            if (RadarAppState.upcomingRoadControls.value.isNotEmpty()) {
                RadarAppState.updateUpcomingRoadControls(emptyList())
            }
        }
    }

    private fun startGpsSignalWatchdog() {
        gpsWatchdogJob?.cancel()
        gpsWatchdogJob = serviceScope.launch {
            while (isActive) {
                delay(1_000L)
                if (isSimulationIsolationActive()) {
                    continue
                }
                val nowMs = System.currentTimeMillis()
                val hasConfirmedOutdoorSkyOrDepartureLock =
                    computeHasConfirmedOutdoorSkyOrDepartureLock(nowMs)
                if (maybeReleaseGarageMuteForPerSourceSolidLock(
                        nowMs = nowMs,
                        hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                    )
                ) {
                    continue
                }
                val hasPerSourceSolidLockRelease = computeHasPerSourceSolidLockRelease(
                    nowMs = nowMs,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                )
                val liveGnssMph = resolveLiveGnssLockSpeedMph(nowMs)
                val carHwMph = resolveCarHardwareSpeedMph(nowMs)
                val effectiveSpeedMph = listOfNotNull(
                    carHwMph?.takeIf { it.isFinite() },
                    liveGnssMph?.takeIf { it.isFinite() },
                    RadarAppState.currentSpeedMph.value.takeIf { it.isFinite() }
                ).maxOrNull()
                val isDetectorGpsLost = resolveDetectorGpsLostForGarageMode(
                    effectiveSpeedMph = effectiveSpeedMph,
                    nowMs = nowMs
                )
                val (fallbackLat, fallbackLng) = resolveGarageFallbackCoordinates()
                val (nextState, matchedZone) = gpsSignalLossMonitor.onWatchdogTick(
                    savedZones = cachedGpsLossZones,
                    nowMs = nowMs,
                    liveGnssSpeedMph = liveGnssMph,
                    carHardwareSpeedMph = carHwMph,
                    inExplicitTunnel = isInExplicitSavedTunnel(nowMs),
                    isDetectorGpsLost = isDetectorGpsLost,
                    fallbackLat = fallbackLat,
                    fallbackLng = fallbackLng,
                    hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                )
                handleGpsLossStateTransition(nextState, matchedZone, nowMs, hasPerSourceSolidLockRelease)
                maybeLogGarageMuteHoldoffDiagnostic(
                    effectiveSpeedMph = effectiveSpeedMph,
                    fallbackLat = fallbackLat,
                    fallbackLng = fallbackLng,
                    hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock,
                    nowMs = nowMs
                )
            }
        }
    }

    private fun startDeadReckoningLoop() {
        deadReckoningJob?.cancel()
        deadReckoningJob = serviceScope.launch {
            while (isActive) {
                delay(TunnelDeadReckoningEngine.TICK_INTERVAL_MS)
                if (isSimulationIsolationActive()) {
                    continue
                }
                val nowMs = System.currentTimeMillis()
                val routePts = RadarAppState.routePoints.value
                val lastLoc = RadarAppState.currentLocation.value
                val currentPt = lastLoc?.let { LatLngPoint(it.latitude, it.longitude) }
                val gpsMuteState = RadarAppState.gpsLossMuteState.value
                val drContext = TunnelDeadReckoningEngine.DeadReckoningContext(
                    isInTomTomTunnel = TunnelDeadReckoningEngine.isPointInTomTomTunnel(
                        point = currentPt,
                        routePoints = routePts,
                        tunnelPointRanges = RadarAppState.routeTunnelPointRanges.value
                    ),
                    isNearDestinationParkingGarage = TunnelDeadReckoningEngine.isWithinParkingGarageProximity(
                        point = currentPt,
                        activeDestination = RadarAppState.activeDestination.value,
                        routePois = RadarAppState.routePois.value
                    ),
                    isGarageMuteActive = gpsMuteState.isMutedForGpsLoss || gpsMuteState.matchedZoneId != null
                )
                val needImu = drContext.isInTomTomTunnel ||
                    drContext.isNearDestinationParkingGarage ||
                    deadReckoningEngine.isPotentiallyInDropout(nowMs)
                updateImuSensorRegistration(needImu = needImu, nowMs = nowMs)
                val tick = deadReckoningEngine.tick(
                    nowMs = nowMs,
                    activeRoutePoints = routePts,
                    context = drContext
                ) ?: continue

                RadarAppState.updateDeadReckoningState(tick.state)
                RadarAppState.updateLocation(tick.location)
                NavigatorHolder.onLocationUpdated(tick.location)

                val isNoGpsGarageExitDr = deadReckoningEngine.isNoGpsGarageExitColdStartDrActive()
                val drSpeedMph = (tick.state.speedMps * 2.23693629).coerceAtLeast(0.0)
                if (isNoGpsGarageExitDr) {
                    if (tick.location.hasBearing() && tick.location.bearing.isFinite()) {
                        lastValidHeadingDeg = tick.location.bearing.toDouble()
                    }
                    if (resolveCarHardwareSpeedMph(nowMs) == null) {
                        RadarAppState.updateResolvedSpeedAndLimit(
                            speedMph = drSpeedMph,
                            speedLimitMph = RadarAppState.speedLimitMph.value,
                            snapshot = RadarAppState.speedSourceSnapshot.value,
                            nowMs = nowMs
                        )
                    }
                }

                if ((isNoGpsGarageExitDr || !deadReckoningEngine.isColdStartParkedPinActive()) &&
                    tick.state.isActive &&
                    !tick.state.isHoldingGracePeriod &&
                    !tick.state.isImuStopped
                ) {
                    recordBreadcrumbIfMoved(
                        location = tick.location,
                        speedMph = drSpeedMph,
                        nowMs = nowMs,
                        isDeadReckoned = true,
                        allowDeadReckoningPose = isNoGpsGarageExitDr
                    )
                }

                val rawAlerts = RadarAppState.rawSabreAlerts.value
                if (rawAlerts.isNotEmpty()) {
                    applyAheadFilterAndCheckAlerts(tick.location, rawAlerts)
                }
            }
        }
    }

    private fun updateImuSensorRegistration(needImu: Boolean, nowMs: Long) {
        if (needImu) {
            imuHealthyGnssSinceMs = 0L
            if (!imuMotionTracker.isSensorRegistered()) {
                imuMotionTracker.start(this)
            }
        } else if (imuMotionTracker.isSensorRegistered()) {
            if (imuHealthyGnssSinceMs == 0L) {
                imuHealthyGnssSinceMs = nowMs
            } else if ((nowMs - imuHealthyGnssSinceMs) >= IMU_IDLE_UNREGISTER_GRACE_MS) {
                imuHealthyGnssSinceMs = 0L
                imuMotionTracker.stop()
            }
        }
    }

    private fun startGnssRecoveryReconciliation() {
        if (drReconcileJob?.isActive == true) return
        drReconcileJob = serviceScope.launch {
            while (isActive && deadReckoningEngine.isReconciling()) {
                if (isSimulationIsolationActive()) break
                val frame = deadReckoningEngine.sampleReconciliation(System.currentTimeMillis()) ?: break
                RadarAppState.updateDeadReckoningState(frame.state)
                RadarAppState.updateLocation(frame.location)
                NavigatorHolder.onLocationUpdated(frame.location)
                if (!frame.state.isReconciling) break
                delay(50L)
            }
        }
    }

    private fun resolveCarHardwareSpeedMph(nowMs: Long = System.currentTimeMillis()): Double? {
        val sample = RadarAppState.carHardwareSpeedSample.value ?: return null
        val ageMs = (nowMs - sample.updatedAtMs).coerceAtLeast(0L)
        if (ageMs > TunnelDeadReckoningEngine.CAR_SPEED_STALE_MS) return null
        return sample.speedMph.takeIf { it.isFinite() && it >= 0.0 }
    }

    private fun resolveLiveGnssLockSpeedMph(nowMs: Long = System.currentTimeMillis()): Double? {
        if (!RadarAppState.hasLivePhoneGnssFix(nowMs)) return null
        val loc = RadarAppState.currentLocation.value ?: return null
        if (loc.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING ||
            loc.provider == SelfModeDriveReplayEngine.PROVIDER_SIMULATION_REPLAY
        ) {
            return null
        }
        if (!loc.hasSpeed() || !loc.speed.isFinite() || loc.speed < 0f) return null
        return loc.speed * SpeedSourceArbitrator.MPS_TO_MPH
    }

    private fun isInExplicitSavedTunnel(nowMs: Long = System.currentTimeMillis()): Boolean {
        val loc = RadarAppState.currentLocation.value ?: return false
        return TunnelDeadReckoningEngine.isPointInTomTomTunnel(
            point = LatLngPoint(loc.latitude, loc.longitude),
            routePoints = RadarAppState.routePoints.value,
            tunnelPointRanges = RadarAppState.routeTunnelPointRanges.value
        )
    }

    private fun syncCoordinatorMuteReasonLatch(nowMs: Long = System.currentTimeMillis()) {
        val latched = unidenCoordinator.currentLatchedMuteReason()
        val effective = latched ?: if (RadarAppState.isGpsLossRadarMuteActive()) {
            com.example.state.RadarMuteReason.GPS_LOSS
        } else {
            null
        }
        RadarAppState.updateLatchedMuteReason(effective)
    }

    @Suppress("MissingPermission")
    private fun registerGnssStatusMonitorIfPermitted() {
        if (gnssStatusRegistered) return
        val fineGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                lm.registerGnssStatusCallback(ContextCompat.getMainExecutor(this), gnssStatusCallback)
            } else {
                @Suppress("DEPRECATION")
                lm.registerGnssStatusCallback(gnssStatusCallback, Handler(Looper.getMainLooper()))
            }
            gnssStatusRegistered = true
        }
    }

    private fun unregisterGnssStatusMonitor() {
        if (!gnssStatusRegistered) return
        gnssStatusRegistered = false
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        runCatching { lm?.unregisterGnssStatusCallback(gnssStatusCallback) }
        lastGnssSatellitesUsedInFix = 0
        lastGnssStatusAtMs = 0L
        indoorGnssSatelliteLossSinceMs = 0L
    }

    private fun hasExplicitFreshGnssStatusSample(nowMs: Long = System.currentTimeMillis()): Boolean {
        val statusAtMs = lastGnssStatusAtMs
        if (statusAtMs <= 0L) return false
        val ageMs = nowMs - statusAtMs
        return ageMs in 0L..GpsSignalLossMonitor.GNSS_STATUS_FRESHNESS_MS
    }

    private fun hasRealOutdoorPhoneSatelliteSkyLock(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (lastGnssStatusAtMs <= 0L) return true
        val ageMs = nowMs - lastGnssStatusAtMs
        if (ageMs < 0L || ageMs > GpsSignalLossMonitor.GNSS_STATUS_FRESHNESS_MS) return false
        return lastGnssSatellitesUsedInFix >= GpsSignalLossMonitor.GNSS_MIN_SATELLITES_FOR_OUTDOOR_LOCK
    }

    private fun resolveGarageAnchorPointForDeparture(): LatLngPoint? {
        activeGarageMuteAnchorPoint?.let { return it }
        deadReckoningEngine.activeColdStartPinPoint()
            ?.takeIf { it.lat.isFinite() && it.lng.isFinite() && !(it.lat == 0.0 && it.lng == 0.0) }
            ?.let { return it }
        val lossState = RadarAppState.gpsLossMuteState.value
        val entryLat = lossState.entryLat
        val entryLng = lossState.entryLng
        if (entryLat != null && entryLng != null &&
            entryLat.isFinite() && entryLng.isFinite() &&
            !(entryLat == 0.0 && entryLng == 0.0)
        ) {
            return LatLngPoint(entryLat, entryLng)
        }
        val monitorLoss = gpsSignalLossMonitor.currentState()
        val monLat = monitorLoss.entryLat
        val monLng = monitorLoss.entryLng
        if (monLat != null && monLng != null &&
            monLat.isFinite() && monLng.isFinite() &&
            !(monLat == 0.0 && monLng == 0.0)
        ) {
            return LatLngPoint(monLat, monLng)
        }
        val parkedPin = RadarAppState.parkedVehiclePin.value?.takeIf { it.isValid() }
        if (parkedPin != null) {
            val pinPt = LatLngPoint(parkedPin.lat, parkedPin.lon)
            val matchesSavedZone = cachedGpsLossZones.any { zone ->
                zone.enabled &&
                    zone.radiusMeters.isFinite() &&
                    zone.radiusMeters > 0.0 &&
                    zone.entryLat.isFinite() &&
                    zone.entryLng.isFinite() &&
                    AheadFilter.haversineMeters(pinPt, LatLngPoint(zone.entryLat, zone.entryLng)) <=
                    zone.radiusMeters + GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS
            }
            if (matchesSavedZone) return pinPt
        }
        val matchedZoneId = lossState.matchedZoneId ?: monitorLoss.matchedZoneId
        if (!matchedZoneId.isNullOrBlank()) {
            cachedGpsLossZones.firstOrNull {
                it.id == matchedZoneId && it.entryLat.isFinite() && it.entryLng.isFinite()
            }?.let { return LatLngPoint(it.entryLat, it.entryLng) }
        }
        return null
    }

    private fun computeHasConfirmedOutdoorSkyOrDepartureLock(
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (isSimulationIsolationActive()) return false
        val hasExplicitFreshGnss = hasExplicitFreshGnssStatusSample(nowMs)
        val satsUsed = if (hasExplicitFreshGnss) lastGnssSatellitesUsedInFix else 0
        val isIndoorSatLoss = isIndoorPhoneGnssSatelliteLossActive(
            nowMs = nowMs,
            isAlreadyLatched = true
        )
        val phoneFixAtMs = lastRawPhoneGnssFixAtMs
        val isPhoneStale = phoneFixAtMs <= 0L ||
            nowMs < phoneFixAtMs ||
            (nowMs - phoneFixAtMs) > GpsSignalLossMonitor.GPS_LOSS_TIMEOUT_MS
        val phoneAcc = if (!isPhoneStale &&
            lastRawPhoneGnssAccuracyMeters.isFinite() &&
            lastRawPhoneGnssAccuracyMeters > 0f
        ) {
            lastRawPhoneGnssAccuracyMeters
        } else {
            Float.NaN
        }

        val carSample = RadarAppState.carHardwareLocationSample.value
        val carSampleFixAtMs = lastRawCarLocFixAtMs.takeIf { it > 0L }
            ?: carSample?.updatedAtMs?.takeIf { it > 0L }
            ?: 0L
        val isCarSampleFresh = carSample != null &&
            carSampleFixAtMs > 0L &&
            (nowMs - carSampleFixAtMs) in 0L..GpsSignalLossMonitor.GPS_LOSS_TIMEOUT_MS &&
            carSample.location.latitude.isFinite() &&
            carSample.location.longitude.isFinite() &&
            !(carSample.location.latitude == 0.0 && carSample.location.longitude == 0.0)
        val carRawAcc = when {
            isCarSampleFresh &&
                lastRawCarLocAccuracyMeters.isFinite() &&
                lastRawCarLocAccuracyMeters > 0f -> lastRawCarLocAccuracyMeters
            isCarSampleFresh &&
                carSample!!.location.hasAccuracy() &&
                carSample.location.accuracy.isFinite() &&
                carSample.location.accuracy > 0f -> carSample.location.accuracy
            else -> Float.NaN
        }

        val bestLiveNonDrAcc = listOf(phoneAcc, carRawAcc)
            .filter { it.isFinite() && it > 0f }
            .minOrNull()
            ?: Float.NaN

        val isActiveTunnelOrDropoutDr = !deadReckoningEngine.isColdStartParkedPinActive() &&
            RadarAppState.deadReckoningState.value.isActive
        val isDeadReckoned = isActiveTunnelOrDropoutDr ||
            (isPhoneStale && !isCarSampleFresh && RadarAppState.deadReckoningState.value.isActive)

        val appLossState = RadarAppState.gpsLossMuteState.value
        val monitorLossState = gpsSignalLossMonitor.currentState()
        val minPostLossSinceMs = maxOf(
            if (appLossState.isGpsLost && appLossState.lostSinceMs > 0L) appLossState.lostSinceMs else 0L,
            if (monitorLossState.isGpsLost && monitorLossState.lostSinceMs > 0L) monitorLossState.lostSinceMs else 0L
        )
        val gatePassedAtMs = lastSolidLockExitGatePassedAtMs
        val passedExitGate = sessionHadSolidGpsLock &&
            !deadReckoningEngine.isColdStartParkedPinActive() &&
            gatePassedAtMs > 0L &&
            (minPostLossSinceMs <= 0L || gatePassedAtMs >= minPostLossSinceMs)

        val carHwSpeedMph = resolveCarHardwareSpeedMph(nowMs)
        val liveGnssSpeedMph = resolveLiveGnssLockSpeedMph(nowMs)
        val rawPhoneSpeedMph = if (!isPhoneStale &&
            lastRawPhoneGnssSpeedMph.isFinite() &&
            lastRawPhoneGnssSpeedMph >= 0.0
        ) {
            lastRawPhoneGnssSpeedMph
        } else {
            null
        }
        val rawCarLocSpeedMph = if (isCarSampleFresh &&
            carSample!!.location.hasSpeed() &&
            carSample.location.speed.isFinite() &&
            carSample.location.speed >= 0f
        ) {
            carSample.location.speed * SpeedSourceArbitrator.MPS_TO_MPH
        } else {
            null
        }
        val liveSpeedMph = listOfNotNull(
            carHwSpeedMph?.takeIf { it.isFinite() && it >= 0.0 },
            liveGnssSpeedMph?.takeIf { it.isFinite() && it >= 0.0 },
            rawPhoneSpeedMph,
            rawCarLocSpeedMph
        ).maxOrNull() ?: 0.0

        val liveNonDrPt = when {
            !isPhoneStale &&
                lastRawPhoneGnssLat.isFinite() &&
                lastRawPhoneGnssLng.isFinite() &&
                !(lastRawPhoneGnssLat == 0.0 && lastRawPhoneGnssLng == 0.0) ->
                LatLngPoint(lastRawPhoneGnssLat, lastRawPhoneGnssLng)
            isCarSampleFresh ->
                LatLngPoint(carSample!!.location.latitude, carSample.location.longitude)
            else -> RadarAppState.currentLocation.value?.takeIf { loc ->
                loc.provider != TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING &&
                    loc.provider != SelfModeDriveReplayEngine.PROVIDER_SIMULATION_REPLAY &&
                    loc.latitude.isFinite() &&
                    loc.longitude.isFinite() &&
                    !(loc.latitude == 0.0 && loc.longitude == 0.0)
            }?.let { LatLngPoint(it.latitude, it.longitude) }
        }
        val garageAnchorPt = resolveGarageAnchorPointForDeparture() ?: liveNonDrPt?.let { pt ->
            cachedGpsLossZones
                .filter { zone ->
                    zone.enabled &&
                        zone.radiusMeters.isFinite() &&
                        zone.radiusMeters > 0.0 &&
                        zone.entryLat.isFinite() &&
                        zone.entryLng.isFinite()
                }
                .minByOrNull { zone ->
                    AheadFilter.haversineMeters(pt, LatLngPoint(zone.entryLat, zone.entryLng))
                }
                ?.takeIf { zone ->
                    AheadFilter.haversineMeters(pt, LatLngPoint(zone.entryLat, zone.entryLng)) <=
                        zone.radiusMeters + GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS
                }
                ?.let { zone -> LatLngPoint(zone.entryLat, zone.entryLng) }
        }
        val displacementMeters = if (liveNonDrPt != null && garageAnchorPt != null) {
            AheadFilter.haversineMeters(liveNonDrPt, garageAnchorPt).takeIf { it.isFinite() } ?: 0.0
        } else {
            0.0
        }

        return GpsSignalLossMonitor.isConfirmedOutdoorSkyOrDepartureLock(
            hasExplicitFreshGnssStatus = hasExplicitFreshGnss,
            satellitesUsedInFix = satsUsed,
            isIndoorSatelliteLoss = isIndoorSatLoss,
            phoneAccuracyMeters = phoneAcc,
            isPhoneFixStale = isPhoneStale,
            bestLiveNonDrAccuracyMeters = bestLiveNonDrAcc,
            isDeadReckoned = isDeadReckoned,
            passedSolidLockExitGate = passedExitGate,
            liveSpeedMph = liveSpeedMph,
            displacementFromGarageAnchorMeters = displacementMeters
        )
    }

    private fun isIndoorPhoneGnssSatelliteLossActive(
        nowMs: Long = System.currentTimeMillis(),
        isAlreadyLatched: Boolean = false
    ): Boolean {
        val r8ConnectedAndLocked = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected &&
            RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps &&
            RadarAppState.detectorGpsLocked.value == true
        if (r8ConnectedAndLocked) return false
        if (lastGnssStatusAtMs <= 0L) return false
        val ageMs = nowMs - lastGnssStatusAtMs
        if (ageMs < 0L || ageMs > GpsSignalLossMonitor.GNSS_STATUS_FRESHNESS_MS * 3L) return false
        if (lastGnssSatellitesUsedInFix >= GpsSignalLossMonitor.GNSS_MIN_SATELLITES_FOR_OUTDOOR_LOCK) return false
        if (isAlreadyLatched) return true
        val lostSince = indoorGnssSatelliteLossSinceMs
        return lostSince > 0L &&
            nowMs >= lostSince &&
            (nowMs - lostSince) >= GpsSignalLossMonitor.DETECTOR_GPS_LOST_GARAGE_ARM_MIN_DURATION_MS
    }

    private fun resolveEffectiveGarageVehicleSpeedMph(nowMs: Long = System.currentTimeMillis()): Double? {
        val carHwMph = resolveCarHardwareSpeedMph(nowMs)
        val liveGnssMph = resolveLiveGnssLockSpeedMph(nowMs)
        return listOfNotNull(
            carHwMph?.takeIf { it.isFinite() },
            liveGnssMph?.takeIf { it.isFinite() },
            RadarAppState.currentSpeedMph.value.takeIf { it.isFinite() }
        ).maxOrNull()
    }

    private fun findMatchingSavedGarageZoneAtGarageSpeed(
        lat: Double?,
        lng: Double?,
        effectiveSpeedMph: Double?,
        isAlreadyLatched: Boolean = GpsSignalLossMonitor.isSavedGarageMuteActive(RadarAppState.gpsLossMuteState.value)
    ): GpsLossZone? {
        val (fbLat, fbLng) = resolveGarageFallbackCoordinates()
        val checkLat = lat?.takeIf { it.isFinite() } ?: fbLat ?: return null
        val checkLng = lng?.takeIf { it.isFinite() } ?: fbLng ?: return null
        if (cachedGpsLossZones.isEmpty()) return null
        val activeZoneId = if (isAlreadyLatched) RadarAppState.gpsLossMuteState.value.matchedZoneId else null
        val eval = GpsSignalLossMonitor.evaluateGeofenceGarageZone(
            lat = checkLat,
            lng = checkLng,
            speedMph = effectiveSpeedMph,
            savedZones = cachedGpsLossZones,
            activeZoneId = activeZoneId,
            isGpsSignalDegradedOrLost = true,
            isDetectorGpsLost = true,
            hasPerSourceSolidLockRelease = false
        )
        return if (eval.isGeofenceGarageMuteActive) eval.matchedZone else null
    }

    private fun isRawDetectorGpsLostAtGarageSpeed(
        effectiveSpeedMph: Double?,
        currentLossState: com.example.state.GpsLossMuteState = RadarAppState.gpsLossMuteState.value
    ): Boolean {
        val isConnected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
        val supportsGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps
        val gpsLocked = RadarAppState.detectorGpsLocked.value
        val alreadyLatched = GpsSignalLossMonitor.isSavedGarageMuteActive(currentLossState)
        return isDetectorGpsLostForGarageMode(
            isDetectorConnected = isConnected,
            supportsDetectorGps = supportsGps,
            detectorGpsLocked = gpsLocked,
            vehicleSpeedMph = effectiveSpeedMph,
            isAlreadyLatched = alreadyLatched
        )
    }

    private fun resolveDetectorGpsLostDurationMs(nowMs: Long): Long {
        val isConnected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
        val supportsGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps
        val gpsLocked = RadarAppState.detectorGpsLocked.value
        if (!isConnected || !supportsGps || gpsLocked != false) {
            detectorGpsLostSinceMs = 0L
            return 0L
        }
        var sinceMs = detectorGpsLostSinceMs
        if (sinceMs <= 0L || nowMs < sinceMs) {
            sinceMs = nowMs
            detectorGpsLostSinceMs = nowMs
        }
        return (nowMs - sinceMs).coerceAtLeast(0L)
    }

    private fun resolveDetectorGpsLostForGarageMode(
        effectiveSpeedMph: Double?,
        currentLossState: com.example.state.GpsLossMuteState = RadarAppState.gpsLossMuteState.value,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val isConnected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
        val supportsGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps
        val gpsLocked = RadarAppState.detectorGpsLocked.value
        val alreadyLatched = GpsSignalLossMonitor.isSavedGarageMuteActive(currentLossState)
        val lostDurationMs = resolveDetectorGpsLostDurationMs(nowMs)
        val detectorSustainedLost = isDetectorGpsLostForGarageMode(
            isDetectorConnected = isConnected,
            supportsDetectorGps = supportsGps,
            detectorGpsLocked = gpsLocked,
            vehicleSpeedMph = effectiveSpeedMph,
            isAlreadyLatched = alreadyLatched,
            detectorGpsLostDurationMs = lostDurationMs
        )
        if (detectorSustainedLost) return true

        // Genuine phone GNSS satellite loss (< 4 satellites usedInFix for >= 2s) strictly inside
        // an enabled saved garage zone at <= 15 mph (<= 17 mph latched) also arms Garage Mode
        // even while indoor CAR_LOC (10m) or FLP Wi-Fi (15m) fixes continue emitting.
        val maxAllowedSpeed = if (alreadyLatched) {
            GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_SPEED_MPH
        } else {
            GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH
        }
        val withinSpeed = effectiveSpeedMph == null ||
            (effectiveSpeedMph.isFinite() && effectiveSpeedMph in 0.0..maxAllowedSpeed)
        if (!withinSpeed) return false
        return isIndoorPhoneGnssSatelliteLossActive(nowMs, alreadyLatched) &&
            findMatchingSavedGarageZoneAtGarageSpeed(
                lat = null,
                lng = null,
                effectiveSpeedMph = effectiveSpeedMph,
                isAlreadyLatched = alreadyLatched
            ) != null
    }

    private fun tryConsumeGarageMuteDiagnosticLogSlot(logKey: String, nowMs: Long): Boolean {
        synchronized(garageMuteDiagnosticLogLock) {
            val allowed = shouldEmitGarageMuteDiagnosticLog(
                previousKey = lastGarageMuteHoldoffReasonKey.takeIf { it.isNotEmpty() },
                previousLoggedAtMs = lastGarageMuteHoldoffLogAtMs,
                nextKey = logKey,
                nowMs = nowMs,
                minRepeatIntervalMs = GARAGE_MUTE_HOLDOFF_LOG_INTERVAL_MS,
                perKeyLastEmitAtMs = garageMuteDiagnosticLastEmitByKey
            )
            if (!allowed) return false
            lastGarageMuteHoldoffReasonKey = logKey
            lastGarageMuteHoldoffLogAtMs = nowMs
            garageMuteDiagnosticLastEmitByKey[logKey] = nowMs
            while (garageMuteDiagnosticLastEmitByKey.size > MAX_GARAGE_MUTE_DIAGNOSTIC_KEYS) {
                val eldestKey = garageMuteDiagnosticLastEmitByKey.entries.iterator().next().key
                garageMuteDiagnosticLastEmitByKey.remove(eldestKey)
            }
            return true
        }
    }

    private fun maybeLogGarageMuteHoldoffDiagnostic(
        effectiveSpeedMph: Double?,
        fallbackLat: Double?,
        fallbackLng: Double?,
        hasPerSourceSolidLockRelease: Boolean,
        hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false,
        nowMs: Long
    ) {
        val currentLoss = RadarAppState.gpsLossMuteState.value
        val isConnected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
        val supportsGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps
        val r8Lost = isConnected && supportsGps && RadarAppState.detectorGpsLocked.value == false
        if (!r8Lost || currentLoss.isMutedForGpsLoss) {
            return
        }
        val lostDurationMs = resolveDetectorGpsLostDurationMs(nowMs)
        val matchedZone = findMatchingSavedGarageZoneAtGarageSpeed(
            lat = fallbackLat,
            lng = fallbackLng,
            effectiveSpeedMph = 0.0,
            isAlreadyLatched = false
        )
        val reasonKey: String
        val reasonDetail: String
        when {
            matchedZone == null -> {
                reasonKey = "OUTSIDE_SAVED_ZONE"
                reasonDetail = "outside saved garage zones"
            }
            effectiveSpeedMph != null &&
                effectiveSpeedMph.isFinite() &&
                effectiveSpeedMph > GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH -> {
                reasonKey = "ABOVE_MAX_SPEED"
                reasonDetail = String.format(
                    Locale.US,
                    "speed %.1f mph > %.0f mph in '%s'",
                    effectiveSpeedMph,
                    GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH,
                    matchedZone.label
                )
            }
            lostDurationMs < GpsSignalLossMonitor.DETECTOR_GPS_LOST_GARAGE_ARM_MIN_DURATION_MS -> {
                reasonKey = "AWAITING_2S_SUSTAIN"
                reasonDetail = "awaiting 2s sustain (${lostDurationMs}ms) in '${matchedZone.label}'"
            }
            hasPerSourceSolidLockRelease || hasConfirmedOutdoorSkyOrDepartureLock -> {
                reasonKey = "SOLID_LOCK_OVERRIDE"
                reasonDetail = "outdoor sky-lock / 2s solid-lock active in '${matchedZone.label}'"
            }
            else -> return
        }
        val holdoffLogKey = "HOLDOFF:$reasonKey:${matchedZone?.id ?: "none"}"
        if (tryConsumeGarageMuteDiagnosticLogSlot(holdoffLogKey, nowMs)) {
            RadarAppState.appendLog("GARAGE MUTE", "Hold-off while R8w GPS:LOST: $reasonDetail")
        }
    }

    private fun resolveGarageFallbackCoordinates(): Pair<Double?, Double?> {
        val currentLoc = RadarAppState.currentLocation.value
        if (currentLoc != null &&
            currentLoc.latitude.isFinite() &&
            currentLoc.longitude.isFinite() &&
            !(currentLoc.latitude == 0.0 && currentLoc.longitude == 0.0)
        ) {
            return currentLoc.latitude to currentLoc.longitude
        }
        val coldStartPin = deadReckoningEngine.activeColdStartPinPoint()
        if (coldStartPin != null && coldStartPin.lat.isFinite() && coldStartPin.lng.isFinite()) {
            return coldStartPin.lat to coldStartPin.lng
        }
        val parkedPin = RadarAppState.parkedVehiclePin.value?.takeIf { it.isValid() }
        if (parkedPin != null) {
            return parkedPin.lat to parkedPin.lon
        }
        val (persistedLat, persistedLng) = synchronized(gpsPersistLock) {
            lastPersistedGpsLat to lastPersistedGpsLng
        }
        if (persistedLat != null && persistedLng != null && persistedLat.isFinite() && persistedLng.isFinite()) {
            return persistedLat to persistedLng
        }
        val entryLat = RadarAppState.gpsLossMuteState.value.entryLat
        val entryLng = RadarAppState.gpsLossMuteState.value.entryLng
        return entryLat to entryLng
    }

    private fun syncDetectorGpsSolidLockStreak(
        nowMs: Long = System.currentTimeMillis(),
        hasConfirmedOutdoorSkyOrDepartureLock: Boolean = computeHasConfirmedOutdoorSkyOrDepartureLock(nowMs)
    ) {
        val isDetectorSolid = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected &&
            RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps &&
            RadarAppState.detectorGpsLocked.value == true
        val effSpeedNow = resolveEffectiveGarageVehicleSpeedMph(nowMs)
        val alreadyLatchedNow = GpsSignalLossMonitor.isSavedGarageMuteActive(
            RadarAppState.gpsLossMuteState.value
        )
        val inSavedGarageNow = findMatchingSavedGarageZoneAtGarageSpeed(
            lat = null,
            lng = null,
            effectiveSpeedMph = effSpeedNow,
            isAlreadyLatched = alreadyLatchedNow
        ) != null
        val rawDetectorLostInSavedGarage = inSavedGarageNow &&
            isRawDetectorGpsLostAtGarageSpeed(effSpeedNow)
        detectorGpsSolidLockStreak = GpsSignalLossMonitor.updateSolidLockSourceStreak(
            previous = detectorGpsSolidLockStreak,
            isSolidNow = isDetectorSolid && !rawDetectorLostInSavedGarage,
            nowMs = nowMs
        )
        gpsSignalLossMonitor.recordSolidLockSourceTick(
            source = GpsSignalLossMonitor.Companion.SolidLockSource.R8W_GPS,
            rawIsSolid = isDetectorSolid,
            nowMs = nowMs,
            isDetectorGpsLostInSavedGarageZone = rawDetectorLostInSavedGarage,
            hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
        )
    }

    private fun computeHasPerSourceSolidLockRelease(
        nowMs: Long = System.currentTimeMillis(),
        hasConfirmedOutdoorSkyOrDepartureLock: Boolean = computeHasConfirmedOutdoorSkyOrDepartureLock(nowMs)
    ): Boolean {
        if (isSimulationIsolationActive()) return false
        syncDetectorGpsSolidLockStreak(nowMs, hasConfirmedOutdoorSkyOrDepartureLock)
        val effSpeedNow = resolveEffectiveGarageVehicleSpeedMph(nowMs)
        val appLossState = RadarAppState.gpsLossMuteState.value
        val monitorLossState = gpsSignalLossMonitor.currentState()
        val alreadyLatchedNow = GpsSignalLossMonitor.isSavedGarageMuteActive(appLossState) ||
            GpsSignalLossMonitor.isSavedGarageMuteActive(monitorLossState)
        val inSavedGarageNow = findMatchingSavedGarageZoneAtGarageSpeed(
            lat = null,
            lng = null,
            effectiveSpeedMph = effSpeedNow,
            isAlreadyLatched = alreadyLatchedNow
        ) != null
        val rawDetectorLostInSavedGarage = inSavedGarageNow &&
            isRawDetectorGpsLostAtGarageSpeed(effSpeedNow)
        val effectiveDetectorLostInSavedGarage =
            rawDetectorLostInSavedGarage && !hasConfirmedOutdoorSkyOrDepartureLock
        val indoorSatLossInSavedGarage = inSavedGarageNow &&
            isIndoorPhoneGnssSatelliteLossActive(nowMs, alreadyLatchedNow)
        if (!hasConfirmedOutdoorSkyOrDepartureLock &&
            (effectiveDetectorLostInSavedGarage || indoorSatLossInSavedGarage)
        ) {
            if (phoneGnssSolidLockStreak.consecutiveTicks > 0) {
                phoneGnssSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
            }
            if (carLocSolidLockStreak.consecutiveTicks > 0) {
                carLocSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
            }
        }
        if (phoneGnssSolidLockStreak.consecutiveTicks > 0 &&
            nowMs > phoneGnssSolidLockStreak.lastSolidTickMs &&
            (nowMs - phoneGnssSolidLockStreak.lastSolidTickMs) > GpsSignalLossMonitor.GARAGE_SOLID_LOCK_MAX_TICK_GAP_MS
        ) {
            phoneGnssSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
        }
        if (carLocSolidLockStreak.consecutiveTicks > 0 &&
            nowMs > carLocSolidLockStreak.lastSolidTickMs &&
            (nowMs - carLocSolidLockStreak.lastSolidTickMs) > GpsSignalLossMonitor.GARAGE_SOLID_LOCK_MAX_TICK_GAP_MS
        ) {
            carLocSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
        }
        val minPostLossSinceMs = maxOf(
            if (appLossState.isGpsLost && appLossState.lostSinceMs > 0L) appLossState.lostSinceMs else 0L,
            if (monitorLossState.isGpsLost && monitorLossState.lostSinceMs > 0L) monitorLossState.lostSinceMs else 0L
        )
        val rawSolidRelease = GpsSignalLossMonitor.shouldReleaseGarageMuteOnPerSourceSolidLock(
            phoneGnss = phoneGnssSolidLockStreak,
            carLoc = carLocSolidLockStreak,
            detectorGps = detectorGpsSolidLockStreak,
            nowMs = nowMs,
            isDetectorGpsLostInSavedGarageZone = effectiveDetectorLostInSavedGarage,
            isIndoorPhoneGnssSatelliteLossInSavedGarageZone = indoorSatLossInSavedGarage,
            minPostLossSinceMs = minPostLossSinceMs,
            hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
        )
        return GpsSignalLossMonitor.shouldHonorPerSourceSolidLockRelease(
            hasPerSourceSolidLockRelease = rawSolidRelease,
            isDetectorGpsLost = effectiveDetectorLostInSavedGarage || indoorSatLossInSavedGarage,
            isInMatchingSavedGarageZoneAtGarageSpeed = inSavedGarageNow,
            hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock && !indoorSatLossInSavedGarage
        )
    }

    private fun maybeReleaseGarageMuteForPerSourceSolidLock(
        nowMs: Long = System.currentTimeMillis(),
        hasConfirmedOutdoorSkyOrDepartureLock: Boolean = computeHasConfirmedOutdoorSkyOrDepartureLock(nowMs)
    ): Boolean {
        if (!computeHasPerSourceSolidLockRelease(nowMs, hasConfirmedOutdoorSkyOrDepartureLock)) return false
        val isMutedOrLostNow = RadarAppState.gpsLossMuteState.value.let {
            it.isMutedForGpsLoss || it.isGpsLost || it.shouldPromptSaveZone
        } || gpsSignalLossMonitor.currentState().let {
            it.isMutedForGpsLoss || it.isGpsLost || it.shouldPromptSaveZone
        }
        if (!isMutedOrLostNow) return false
        val releasedState = gpsSignalLossMonitor.clearActiveMuteForPerSourceSolidLock()
        handleGpsLossStateTransition(
            nextState = releasedState,
            matchedZone = null,
            nowMs = nowMs,
            forcePerSourceSolidLockRelease = true
        )
        return true
    }

    private fun reevaluateGeofenceGarageMuteNow(
        nowMs: Long = System.currentTimeMillis(),
        hasConfirmedOutdoorSkyOrDepartureLock: Boolean = computeHasConfirmedOutdoorSkyOrDepartureLock(nowMs)
    ) {
        if (isSimulationIsolationActive()) return
        if (maybeReleaseGarageMuteForPerSourceSolidLock(nowMs, hasConfirmedOutdoorSkyOrDepartureLock)) return
        val hasPerSourceSolidLockRelease = computeHasPerSourceSolidLockRelease(
            nowMs = nowMs,
            hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
        )
        val loc = RadarAppState.currentLocation.value
        val carHwMph = resolveCarHardwareSpeedMph(nowMs)
        val liveGnssMph = resolveLiveGnssLockSpeedMph(nowMs)
        val effectiveSpeedMph = listOfNotNull(
            carHwMph?.takeIf { it.isFinite() },
            liveGnssMph?.takeIf { it.isFinite() },
            RadarAppState.currentSpeedMph.value.takeIf { it.isFinite() }
        ).maxOrNull()
        val isDetectorGpsLost = resolveDetectorGpsLostForGarageMode(
            effectiveSpeedMph = effectiveSpeedMph,
            nowMs = nowMs
        )
        val activeRoadName = RadarAppState.currentRoadName.value
            ?: RadarAppState.navStepPreview.value?.roadName
            ?: lastKnownStreet
        val hasLivePhoneGnss = RadarAppState.hasLivePhoneGnssFix(nowMs) || hasConfirmedOutdoorSkyOrDepartureLock
        val canEvaluateLiveCoords = loc != null &&
            loc.provider != TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING &&
            (hasLivePhoneGnss || isDetectorGpsLost || loc.provider == CAR_HARDWARE_LOCATION_PROVIDER)
        if (canEvaluateLiveCoords && loc != null) {
            val accuracy = if (loc.hasAccuracy() && loc.accuracy.isFinite() && loc.accuracy > 0f) {
                loc.accuracy
            } else {
                12f
            }
            val (nextState, matchedZone) = gpsSignalLossMonitor.onCoordinatesUpdate(
                lat = loc.latitude,
                lng = loc.longitude,
                accuracyMeters = accuracy,
                roadName = activeRoadName,
                savedZones = cachedGpsLossZones,
                nowMs = nowMs,
                speedMph = effectiveSpeedMph,
                carHardwareSpeedMph = carHwMph,
                isDeadReckoning = false,
                isDetectorGpsLost = isDetectorGpsLost,
                hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
            )
            handleGpsLossStateTransition(nextState, matchedZone, nowMs, hasPerSourceSolidLockRelease)
        } else {
            val currentLoss = RadarAppState.gpsLossMuteState.value
            if (currentLoss.isMutedForGpsLoss && !currentLoss.matchedZoneId.isNullOrBlank()) {
                val (fallbackLat, fallbackLng) = resolveGarageFallbackCoordinates()
                val entryLat = currentLoss.entryLat ?: fallbackLat
                val entryLng = currentLoss.entryLng ?: fallbackLng
                val advanced = GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
                    state = currentLoss,
                    lat = entryLat,
                    lng = entryLng,
                    speedMph = effectiveSpeedMph,
                    savedZones = cachedGpsLossZones,
                    nowMs = nowMs,
                    isGpsSignalDegradedOrLost = currentLoss.isGpsLost,
                    isDetectorGpsLost = isDetectorGpsLost,
                    hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                )
                if (!advanced.isMutedForGpsLoss) {
                    if (hasPerSourceSolidLockRelease) {
                        gpsSignalLossMonitor.clearActiveMuteForPerSourceSolidLock()
                    } else {
                        gpsSignalLossMonitor.reset()
                    }
                    handleGpsLossStateTransition(
                        com.example.state.GpsLossMuteState(),
                        null,
                        nowMs,
                        hasPerSourceSolidLockRelease
                    )
                } else if (advanced != currentLoss) {
                    RadarAppState.updateGpsLossMuteState(advanced)
                }
            } else if ((currentLoss.isGpsLost || isDetectorGpsLost) && !currentLoss.isMutedForGpsLoss) {
                val (fallbackLat, fallbackLng) = resolveGarageFallbackCoordinates()
                val (nextState, matchedZone) = gpsSignalLossMonitor.onWatchdogTick(
                    savedZones = cachedGpsLossZones,
                    nowMs = nowMs,
                    liveGnssSpeedMph = liveGnssMph,
                    carHardwareSpeedMph = carHwMph,
                    inExplicitTunnel = isInExplicitSavedTunnel(nowMs),
                    isDetectorGpsLost = isDetectorGpsLost,
                    fallbackLat = fallbackLat,
                    fallbackLng = fallbackLng,
                    hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                )
                handleGpsLossStateTransition(nextState, matchedZone, nowMs, hasPerSourceSolidLockRelease)
            }
        }
    }

    private fun handleGpsLossStateTransition(
        nextState: com.example.state.GpsLossMuteState,
        matchedZone: GpsLossZone?,
        nowMs: Long,
        forcePerSourceSolidLockRelease: Boolean = false
    ) {
        val prevState = RadarAppState.gpsLossMuteState.value
        val currentLoc = RadarAppState.currentLocation.value
        val liveGnssSpeedMph = resolveLiveGnssLockSpeedMph(nowMs)
        val carHwSpeedMph = resolveCarHardwareSpeedMph(nowMs)
        val effectiveSpeedMph = listOfNotNull(
            carHwSpeedMph?.takeIf { it.isFinite() },
            liveGnssSpeedMph?.takeIf { it.isFinite() },
            RadarAppState.currentSpeedMph.value.takeIf { it.isFinite() }
        ).maxOrNull()
        val isNextGeofenceGarage = GpsSignalLossMonitor.isGeofenceGarageMuteState(nextState)
        val isNextSavedGarage = GpsSignalLossMonitor.isSavedGarageMuteActive(nextState)
        val isDetectorGpsLost = resolveDetectorGpsLostForGarageMode(
            effectiveSpeedMph = effectiveSpeedMph,
            currentLossState = if (isNextSavedGarage) nextState else prevState,
            nowMs = nowMs
        )
        val effectiveZones = if (matchedZone != null && cachedGpsLossZones.none { it.id == matchedZone.id }) {
            cachedGpsLossZones + matchedZone
        } else {
            cachedGpsLossZones
        }
        val (fallbackLat, fallbackLng) = resolveGarageFallbackCoordinates()
        val checkLat = currentLoc?.latitude ?: nextState.entryLat ?: fallbackLat
        val checkLng = currentLoc?.longitude ?: nextState.entryLng ?: fallbackLng
        val hasConfirmedOutdoorSkyOrDepartureLock = computeHasConfirmedOutdoorSkyOrDepartureLock(nowMs)
        val effectiveDetectorGpsLost = isDetectorGpsLost && !hasConfirmedOutdoorSkyOrDepartureLock
        val hasPerSourceSolidLockRelease = forcePerSourceSolidLockRelease ||
            computeHasPerSourceSolidLockRelease(
                nowMs = nowMs,
                hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
            )
        val retainNextSavedZoneMute = GpsSignalLossMonitor.shouldRetainGeofenceGarageMute(
            state = nextState,
            lat = checkLat,
            lng = checkLng,
            speedMph = effectiveSpeedMph,
            savedZones = effectiveZones,
            nowMs = nowMs,
            isGpsSignalDegradedOrLost = nextState.isGpsLost,
            isDetectorGpsLost = effectiveDetectorGpsLost,
            hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
            hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
        )
        val detectorGarageEval = if (effectiveDetectorGpsLost &&
            checkLat != null &&
            checkLng != null &&
            effectiveZones.isNotEmpty()
        ) {
            GpsSignalLossMonitor.evaluateGeofenceGarageZone(
                lat = checkLat,
                lng = checkLng,
                speedMph = effectiveSpeedMph,
                savedZones = effectiveZones,
                activeZoneId = nextState.matchedZoneId ?: prevState.matchedZoneId,
                isGpsSignalDegradedOrLost = nextState.isGpsLost,
                isDetectorGpsLost = true,
                hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
            )
        } else {
            null
        }
        val detectorGpsLostInMatchingGarageZone = effectiveDetectorGpsLost &&
            detectorGarageEval?.isGeofenceGarageMuteActive == true &&
            detectorGarageEval.matchedZone != null
        val movingFalseGarageGuarded = !isInExplicitSavedTunnel(nowMs) &&
            GpsSignalLossMonitor.isMovingFalseGarageGuarded(
                liveGnssSpeedMph = liveGnssSpeedMph,
                carHardwareSpeedMph = carHwSpeedMph
            )
        val effectiveState = resolveEffectiveGpsLossTransitionState(
            nextState = nextState,
            isNextGeofenceGarage = isNextGeofenceGarage,
            isNextSavedGarage = isNextSavedGarage,
            retainNextSavedZoneMute = retainNextSavedZoneMute,
            isSimulationIsolationActive = isSimulationIsolationActive(),
            hasLivePhoneGnssFix = RadarAppState.hasLivePhoneGnssFix(nowMs) || hasConfirmedOutdoorSkyOrDepartureLock,
            movingFalseGarageGuarded = movingFalseGarageGuarded,
            isDetectorGpsLost = effectiveDetectorGpsLost,
            isDetectorGpsLostInMatchingGarageZone = detectorGpsLostInMatchingGarageZone,
            hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease
        )
        if (effectiveState.isMutedForGpsLoss) {
            if (!prevState.isMutedForGpsLoss || activeGarageMuteAnchorPoint == null) {
                activeGarageMuteAnchorPoint = deadReckoningEngine.activeColdStartPinPoint()
                    ?.takeIf { it.lat.isFinite() && it.lng.isFinite() && !(it.lat == 0.0 && it.lng == 0.0) }
                    ?: effectiveState.entryLat?.let { eLat ->
                        effectiveState.entryLng?.let { eLng ->
                            if (eLat.isFinite() && eLng.isFinite() && !(eLat == 0.0 && eLng == 0.0)) {
                                LatLngPoint(eLat, eLng)
                            } else {
                                null
                            }
                        }
                    }
                    ?: matchedZone?.let { zone ->
                        if (zone.entryLat.isFinite() && zone.entryLng.isFinite()) {
                            LatLngPoint(zone.entryLat, zone.entryLng)
                        } else {
                            null
                        }
                    }
                    ?: RadarAppState.parkedVehiclePin.value?.takeIf { it.isValid() }
                        ?.let { LatLngPoint(it.lat, it.lon) }
            }
        } else {
            activeGarageMuteAnchorPoint = null
        }
        RadarAppState.updateGpsLossMuteState(effectiveState)
        if (shouldResetSpeedLimitJumpDebouncerOnGpsTransition(
                previousGpsLost = prevState.isGpsLost,
                nextGpsLost = effectiveState.isGpsLost,
                previousMutedForGpsLoss = prevState.isMutedForGpsLoss,
                nextMutedForGpsLoss = effectiveState.isMutedForGpsLoss
            )
        ) {
            resetSpeedLimitJumpDebouncerForProvider(speedLimitProvider)
        }

        if (effectiveState.isMutedForGpsLoss && !prevState.isMutedForGpsLoss) {
            val activeBand = RadarAppState.activeRadarAlert.value?.band
            val nextZoneId = matchedZone?.id ?: effectiveState.matchedZoneId
            val policyState = if (effectiveState.matchedZoneId.isNullOrBlank() && !nextZoneId.isNullOrBlank()) {
                effectiveState.copy(matchedZoneId = nextZoneId)
            } else {
                effectiveState
            }
            val currentSettings = RadarAppState.settings.value
            val shouldMuteActiveAlert = (effectiveState.isGpsLost || isDetectorGpsLost) && (
                activeBand == null ||
                    GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                        state = policyState,
                        band = activeBand,
                        settings = currentSettings
                    )
                )
            if (shouldMuteActiveAlert) {
                if (shouldAllowGarageMuteBleTxForState(
                        state = policyState,
                        activeBand = activeBand,
                        settings = currentSettings,
                        lastTxMs = lastGarageMuteBleTxAtMs,
                        lastZoneId = lastGarageMuteBleTxZoneId,
                        nextZoneId = nextZoneId,
                        nowMs = nowMs,
                        isDetectorGpsLost = isDetectorGpsLost
                    )
                ) {
                    adapterCoordinator.sendMuteCommand()
                    lastGarageMuteBleTxAtMs = nowMs
                    lastGarageMuteBleTxZoneId = nextZoneId
                }
                RadarAppState.updateActiveRadarAlert(null)
            }
            syncCoordinatorMuteReasonLatch(nowMs)
            val zoneLabel = matchedZone?.label ?: effectiveState.matchedZoneLabel ?: "Saved Dead Zone"
            if (matchedZone != null && matchedZone.id != lastGpsLossMuteAnnouncedZoneId) {
                lastGpsLossMuteAnnouncedZoneId = matchedZone.id
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { radarDb.gpsLossMuteZoneDao().touchZoneTriggered(matchedZone.id, nowMs) }
                }
            }
            if (GpsSignalLossMonitor.isSavedGarageMuteActive(effectiveState)) {
                val entryKey = "GARAGE_ENTER:${matchedZone?.id ?: effectiveState.matchedZoneId ?: zoneLabel}"
                if (tryConsumeGarageMuteDiagnosticLogSlot(entryKey, nowMs)) {
                    RadarAppState.appendLog(
                        "GARAGE MUTE",
                        "GPS lost/degraded in saved garage zone '$zoneLabel' (<= ${GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH.toInt()} mph) — radar alerts muted"
                    )
                }
            } else {
                val gpsLossEntryKey = "GPS_LOSS_ENTER:$zoneLabel"
                if (tryConsumeGarageMuteDiagnosticLogSlot(gpsLossEntryKey, nowMs)) {
                    RadarAppState.appendLog(
                        "GPS-LOSS MUTE",
                        "GPS lost in $zoneLabel — all radar alerts muted until GPS lock recovers"
                    )
                }
            }
            val garageStreetOnEntry = extractFormattedGarageZoneStreet(zoneLabel)
            if (!garageStreetOnEntry.isNullOrBlank() &&
                favoriteStreetLockState.lockedStreet.isNullOrBlank() &&
                (effectiveSpeedMph == null || effectiveSpeedMph <= GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH)
            ) {
                publishFreeDriveLocationInfo(nowMs)
            }
        } else if (!effectiveState.isMutedForGpsLoss && prevState.isMutedForGpsLoss) {
            lastGpsLossMuteAnnouncedZoneId = null
            unidenCoordinator.resetMuteReasonLatch()
            unidenCoordinator.reevaluateActiveAlertForSpeedOrLimitChange(
                speedMph = effectiveSpeedMph ?: RadarAppState.currentSpeedMph.value,
                speedLimitMph = RadarAppState.speedLimitMph.value,
                cachedAutoMuteZones = cachedAutoMuteZones,
                cachedLockoutRules = cachedLockoutRules,
                nowMs = nowMs
            )
            syncCoordinatorMuteReasonLatch(nowMs)
            val wasSavedGarage = GpsSignalLossMonitor.isSavedGarageMuteActive(prevState)
            val wasTwoSecondSolidLockRelease = hasPerSourceSolidLockRelease ||
                gpsSignalLossMonitor.wasLastReleasedByTwoSecondSolidLock()
            val wasCrispLockRelease = GpsSignalLossMonitor.shouldAutoReleaseGarageMuteForCrispLock(
                state = prevState,
                consecutiveCrispFixes = gpsSignalLossMonitor.consecutiveCrispOutdoorFixCount()
            )
            if (wasTwoSecondSolidLockRelease || wasSavedGarage) {
                val hasLockedGarageStreet = !favoriteStreetLockState.lockedStreet.isNullOrBlank() ||
                    !garageLockedRoadName.isNullOrBlank()
                if (wasTwoSecondSolidLockRelease || hasLockedGarageStreet) {
                    clearStaleGarageLockedStreet(
                        nowMs = nowMs,
                        releasedFavoriteId = favoriteStreetLockState.lockedFavoriteId
                    )
                }
                speedLimitProvider.resetQueryThrottleOnStreetUnlock()
                if (::pollingCoordinator.isInitialized) {
                    RadarAppState.currentLocation.value?.let { liveLoc ->
                        pollingCoordinator.refreshSpeedLimitIfNeeded(liveLoc, 1)
                    }
                }
            }
            val exitReasonCode = when {
                wasTwoSecondSolidLockRelease -> "2S_SOLID_LOCK"
                wasSavedGarage && wasCrispLockRelease -> "CRISP_LOCK"
                wasSavedGarage -> "GARAGE_EXIT"
                else -> "GPS_RECOVERED"
            }
            val exitZoneTag = prevState.matchedZoneId ?: prevState.matchedZoneLabel ?: "road"
            val exitLogKey = "${if (wasSavedGarage) "GARAGE_EXIT" else "GPS_LOSS_EXIT"}:$exitReasonCode:$exitZoneTag"
            if (tryConsumeGarageMuteDiagnosticLogSlot(exitLogKey, nowMs)) {
                RadarAppState.appendLog(
                    if (wasSavedGarage) "GARAGE MUTE" else "GPS-LOSS MUTE",
                    when {
                        wasTwoSecondSolidLockRelease ->
                            "2s solid GPS lock confirmed — garage mute auto-released, radar alerts restored"
                        wasSavedGarage && wasCrispLockRelease ->
                            "Crisp outdoor GPS lock confirmed — garage mute auto-released, radar alerts restored"
                        wasSavedGarage ->
                            "Exited garage mute zone / GPS lock recovered — radar alerts restored"
                        else ->
                            "GPS lock recovered — radar alerts restored"
                    }
                )
            }
        }
    }

    private fun handleR8SpeedTelemetry(r8SpeedMph: Double?, r8SpeedLimitMph: Int?) {
        if (isSimulationIsolationActive()) return
        val nowMs = System.currentTimeMillis()
        maybeReleaseGarageMuteForPerSourceSolidLock(nowMs)
        val supportsDetectorGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps
        speedSourceArbitrator.onR8Telemetry(
            speedMph = r8SpeedMph,
            speedLimitMph = r8SpeedLimitMph,
            nowMs = nowMs,
            supportsDetectorGps = supportsDetectorGps
        )
        val r8Connected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
        val resolved = speedSourceArbitrator.resolve(
            r8Connected = r8Connected,
            nowMs = nowMs,
            supportsDetectorGps = supportsDetectorGps
        )
        RadarAppState.updateResolvedSpeedAndLimit(
            speedMph = resolved.speedMph,
            speedLimitMph = resolved.speedLimitMph,
            snapshot = resolved.snapshot
        )
        syncTelemetryPeakGateContext(resolved.speedMph)
        unidenCoordinator.reevaluateActiveAlertForSpeedOrLimitChange(
            speedMph = resolved.speedMph,
            speedLimitMph = resolved.speedLimitMph,
            cachedAutoMuteZones = cachedAutoMuteZones,
            cachedLockoutRules = cachedLockoutRules,
            nowMs = nowMs
        )
        if (r8SpeedMph != null) {
            val externalWakeMph = maxOf(resolved.speedMph, r8SpeedMph)
            if (externalWakeMph >= LocationTrackingController.STATIONARY_THRESHOLD_MPH) {
                locationController.wakeFromExternalSpeed(
                    speedMph = externalWakeMph,
                    isNavigating = RadarAppState.activeDestination.value != null,
                    nowMs = nowMs
                )
            }
            feedPerformanceSample(speedMph = resolved.speedMph, nowMs = nowMs)
            val prevEnvMode = currentDrivingProfile.mode
            val roadNameForMode = RadarAppState.currentRoadName.value
                ?: RadarAppState.activeNavigationState.value.takeIf { it.isActive }?.let { nav ->
                    resolveCurrentEnteredLegRoadForNav(nav)
                        ?: nav.currentRoad.takeIf { it.isNotBlank() }
                        ?: nav.activeStep?.roadName?.takeIf { it.isNotBlank() }
                }
                ?: lastKnownStreet.takeIf { it.isNotBlank() }
            val envProfile = locationDrivingModeClassifier.evaluate(
                roadName = roadNameForMode,
                roadUseTags = RadarAppState.currentRoadUseTags.value,
                speedLimitMph = resolved.speedLimitMph,
                speedMph = resolved.speedMph,
                nowMs = nowMs
            )
            currentDrivingProfile = envProfile
            RadarAppState.updateDrivingEnvironmentMode(envProfile.mode)
            if (envProfile.mode != prevEnvMode) {
                RadarAppState.appendLog(
                    "DRIVE MODE",
                    "Switched to ${envProfile.mode.displayName} (${envProfile.reason})"
                )
                RadarAppState.currentLocation.value?.let { loc ->
                    applyAheadFilterAndCheckAlerts(loc, RadarAppState.rawSabreAlerts.value)
                }
                refreshEnforcementRiskState()
                pollingCoordinator.wakeLoops()
            }
        }
    }

    private fun isNoGpsParkingZoneActiveNow(
        lossState: GpsLossMuteState = RadarAppState.gpsLossMuteState.value
    ): Boolean =
        deadReckoningEngine.isNoGpsGarageExitColdStartDrActive() ||
            (lossState.isGpsLost && lossState.isMutedForGpsLoss)

    private fun resolveCurrentEnteredLegRoadForNav(
        navState: com.example.state.ActiveNavigationState = RadarAppState.activeNavigationState.value,
        bearingDeg: Double? = lastValidHeadingDeg
    ): String? {
        if (!navState.isActive) return null
        return NavigatorHolder.resolveEnteredRouteLegRoadName(
            steps = navState.steps,
            activeStepIndex = navState.activeStepIndex,
            outgoingBearingDeg = bearingDeg
        )?.takeIf { it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
    }

    private fun resolveIsActiveNavHighwayLeg(
        navState: com.example.state.ActiveNavigationState,
        bearingDeg: Double? = lastValidHeadingDeg
    ): Boolean {
        if (!navState.isActive) return false
        if (RadarAppState.navStepPreview.value?.isHighwayRoad == true) return true
        val enteredLegRoad = resolveCurrentEnteredLegRoadForNav(navState, bearingDeg)
        if (enteredLegRoad != null) {
            return LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                roadName = enteredLegRoad,
                roadUseTags = emptyList()
            )
        }
        val fallbackRoad = navState.currentRoad.takeIf {
            it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
        } ?: navState.activeStep?.roadName?.takeIf {
            it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
        }
        return LocationDrivingModeClassifier.isExplicitHighwayMetadata(
            roadName = fallbackRoad,
            roadUseTags = emptyList()
        )
    }

    private fun hasActiveFavoriteOrGarageStreetLock(speedMph: Double): Boolean {
        val activeLoss = RadarAppState.gpsLossMuteState.value
        return !favoriteStreetLockState.lockedStreet.isNullOrBlank() ||
            !favoriteStreetLockState.lockedFavoriteId.isNullOrBlank() ||
            !garageLockedRoadName.isNullOrBlank() ||
            (activeLoss.isMutedForGpsLoss &&
                speedMph.isFinite() &&
                speedMph <= GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH)
    }

    private fun resetStreetSwitchHoldState(nextCommittedBearingDeg: Double? = null) {
        committedStreetBearingDeg = nextCommittedBearingDeg
        movingParallelCandidateKey = ""
        movingParallelCandidateTicks = 0
        lastRejectedParallelStreetKey = ""
        streetSwitchDebouncer.reset()
    }

    private fun seedGeocodeAnchorFromProviderIfMissing() {
        if (freeDriveGeocodeAnchorTracker.currentAnchor() == null &&
            !freeDriveGeocodeAnchorTracker.isPendingFreshLookupOnStop()
        ) {
            val providerAnchor = speedLimitProvider.currentGeocodeOriginAnchor()
            if (providerAnchor != null) {
                freeDriveGeocodeAnchorTracker.recordAnchor(
                    address = providerAnchor.address,
                    originLat = providerAnchor.originLat,
                    originLon = providerAnchor.originLon,
                    nowMs = providerAnchor.recordedAtMs
                )
            }
        }
    }

    private fun reconcileActiveNavStepTransitionIfNeeded(
        location: Location?,
        speedMph: Double,
        nowMs: Long,
        navState: com.example.state.ActiveNavigationState = RadarAppState.activeNavigationState.value,
        triggerRoadControlRecompute: Boolean = false
    ): Boolean {
        val currentPlan = RadarAppState.activeRoutePlan.value
        if (!navState.isActive) {
            if (lastObservedActiveNavStepIndex != null || lastObservedActiveNavPlanRef != null) {
                lastObservedActiveNavStepIndex = null
                lastObservedActiveNavPlanRef = null
                lastDebouncedActiveStepIndex = null
            }
            return false
        }
        val liveBearing = resolveBearingForStreetDebounce(location)
        val planChanged = lastObservedActiveNavPlanRef != null &&
            currentPlan != null &&
            currentPlan !== lastObservedActiveNavPlanRef
        val isMidDriveReroute = planChanged || NavigatorHolder.isMidDriveRerouteActive()
        if (planChanged) {
            lastObservedActiveNavStepIndex = null
            lastDebouncedActiveStepIndex = null
        }
        if (currentPlan != null) {
            lastObservedActiveNavPlanRef = currentPlan
        }
        val prevTrackedStep = lastObservedActiveNavStepIndex
        val validStepIdx = navState.activeStepIndex.takeIf { it >= 0 }
        if (prevTrackedStep == null) {
            lastObservedActiveNavStepIndex = validStepIdx
            if (lastDebouncedActiveStepIndex == null) {
                lastDebouncedActiveStepIndex = validStepIdx
            }
            if (!isMidDriveReroute) {
                return false
            }
        }
        val hasLockedStreet = hasActiveFavoriteOrGarageStreetLock(speedMph) ||
            (!isMidDriveReroute && !resolveRouteStartLegStreet(location).isNullOrBlank())
        val enteredLegRoad = resolveCurrentEnteredLegRoadForNav(navState, liveBearing)
        val destDistMeters = resolveDistanceToActiveOrRecentDestinationMeters(location)
        val isHighwayLeg = resolveIsActiveNavHighwayLeg(navState, liveBearing)
        val unstickEval = evaluateActiveNavRoadUnstick(
            isActiveNavigation = true,
            activeStepIndex = validStepIdx,
            previousTrackedStepIndex = if (planChanged || (prevTrackedStep == null && isMidDriveReroute)) {
                -1
            } else {
                prevTrackedStep
            },
            hasLockedStreet = hasLockedStreet,
            previousLimitMph = null,
            candidateLimitMph = null,
            vehicleHeadingDeg = liveBearing,
            committedRoadHeadingDeg = committedStreetBearingDeg,
            previousRoadName = lastKnownStreet.ifBlank { RadarAppState.currentRoadName.value },
            enteredLegRoadName = enteredLegRoad,
            activeNavCurrentRoad = navState.currentRoad,
            candidateRoadName = null,
            currentSpeedMph = speedMph,
            distanceToDestinationMeters = destDistMeters,
            isExplicitHighway = isHighwayLeg
        )
        lastObservedActiveNavStepIndex = unstickEval.nextTrackedStepIndex
        if (!unstickEval.shouldUnstick) {
            return false
        }
        lastDebouncedActiveStepIndex = validStepIdx
        resetStreetSwitchHoldState(nextCommittedBearingDeg = liveBearing)
        val promoted = unstickEval.promotedRoadName
        var roadChanged = false
        if (!promoted.isNullOrBlank() && !isBareLocalityOrCityName(promoted, lastKnownCity)) {
            val activeRouteLegBearing = resolveActiveRouteLegBearingDeg(
                lat = location?.latitude,
                lng = location?.longitude,
                routePoints = RadarAppState.activeRoutePlan.value?.points
                    ?.takeIf { it.size >= 2 }
                    ?: RadarAppState.routePoints.value,
                activeStep = navState.activeStep
            )
            streetSwitchDebouncer.evaluate(
                currentStreet = "",
                candidateStreet = promoted,
                speedMph = speedMph,
                lat = location?.latitude,
                lng = location?.longitude,
                bearingDeg = liveBearing,
                nowMs = nowMs,
                activeRouteLegBearingDeg = activeRouteLegBearing,
                committedStreetBearingDeg = liveBearing,
                isActiveNav = true,
                activeStepIndex = validStepIdx,
                activeStepIndexAdvanced = unstickEval.stepTransitioned,
                forceRegimeUnstick = true
            )
            val normKey = AddressDisplayFormatter.normalizeStreetNameForComparison(promoted)
            if (normKey.isNotEmpty()) {
                lastActiveSnappedStreetKey = normKey
            }
            lastKnownStreet = promoted
            if (RadarAppState.currentRoadName.value != promoted) {
                RadarAppState.updateCurrentRoadName(promoted)
                roadChanged = true
            }
        } else {
            val staleLastKnown = lastKnownStreet
            lastKnownStreet = ""
            lastActiveSnappedStreetKey = ""
            if (staleLastKnown.isNotBlank() &&
                !RadarAppState.currentRoadName.value.isNullOrBlank() &&
                AddressDisplayFormatter.doStreetNamesMatch(RadarAppState.currentRoadName.value, staleLastKnown)
            ) {
                RadarAppState.updateCurrentRoadName(null)
                roadChanged = true
            }
        }
        lastRoadControlEvalAtMs = 0L
        publishFreeDriveLocationInfo(nowMs)
        if (triggerRoadControlRecompute && roadChanged && RadarAppState.settings.value.showRoadControlsEnabled) {
            recomputeUpcomingRoadControlsNow()
        }
        return true
    }

    private fun handleTomTomRoadLimitResolved(resolved: ResolvedRoadLimit) {
        if (isSimulationIsolationActive()) return
        val nowMs = System.currentTimeMillis()
        val currentLocForBearing = RadarAppState.currentLocation.value
        val liveBearingForTomTom = resolveBearingForStreetDebounce(currentLocForBearing)
        reconcileActiveNavStepTransitionIfNeeded(
            location = currentLocForBearing,
            speedMph = RadarAppState.currentSpeedMph.value,
            nowMs = nowMs,
            triggerRoadControlRecompute = false
        )
        val activeNavSnapshot = RadarAppState.activeNavigationState.value
        val isActiveNavHighwayStep = resolveIsActiveNavHighwayLeg(activeNavSnapshot, liveBearingForTomTom)
        val isExplicitHighway = LocationDrivingModeClassifier.isExplicitHighwayMetadata(
            roadName = resolved.roadName,
            roadUseTags = resolved.roadUseTags
        )
        val exitedMotorwayViaSharpSurfaceTurn = activeNavSnapshot.isActive &&
            RadarAppState.navStepPreview.value?.isHighwayRoad != true &&
            !isExplicitHighway &&
            RadarAppState.currentSpeedMph.value.isFinite() &&
            RadarAppState.currentSpeedMph.value <= SpeedLimitProvider.HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH &&
            liveBearingForTomTom != null &&
            committedStreetBearingDeg != null &&
            angularDeltaDeg(liveBearingForTomTom, committedStreetBearingDeg!!) >=
            AddressDisplayFormatter.CROSS_STREET_TURN_BYPASS_MIN_DEG
        if (!exitedMotorwayViaSharpSurfaceTurn &&
            shouldRejectNonMotorwayTomTomSampleOnActiveMotorway(
                isActiveNav = activeNavSnapshot.isActive,
                isActiveNavHighwayStep = isActiveNavHighwayStep,
                resolvedRoadName = resolved.roadName,
                resolvedFormattedAddress = resolved.formattedAddress,
                resolvedRoadUseTags = resolved.roadUseTags,
                resolvedLimitMph = resolved.limitMph
            )
        ) {
            return
        }
        val previousLimitMph = RadarAppState.speedLimitMph.value
        if (resolved.source != "REJECTED_PARALLEL_STREET") {
            lastResolvedRoadUseTags = resolved.roadUseTags
        }
        speedSourceArbitrator.onTomTomSpeedLimit(resolved.limitMph)
        val r8Connected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
        val supportsDetectorGps = RadarAppState.activeDetectorCapabilities.value.supportsDetectorGps
        val arbitrated = speedSourceArbitrator.resolve(
            r8Connected = r8Connected,
            nowMs = nowMs,
            supportsDetectorGps = supportsDetectorGps
        )
        RadarAppState.updateResolvedSpeedAndLimit(
            speedMph = arbitrated.speedMph,
            speedLimitMph = arbitrated.speedLimitMph,
            snapshot = arbitrated.snapshot
        )
        syncTelemetryPeakGateContext(arbitrated.speedMph)
        unidenCoordinator.reevaluateActiveAlertForSpeedOrLimitChange(
            speedMph = arbitrated.speedMph,
            speedLimitMph = arbitrated.speedLimitMph,
            cachedAutoMuteZones = cachedAutoMuteZones,
            cachedLockoutRules = cachedLockoutRules,
            nowMs = nowMs
        )
        syncCoordinatorMuteReasonLatch(nowMs)
        if (resolved.source == "REJECTED_PARALLEL_STREET") {
            return
        }
        val preferredStreet = resolvePreferredTomTomStreet(
            resolved = resolved,
            isExplicitHighway = isExplicitHighway
        )
        val currentLoc = RadarAppState.currentLocation.value
        val routeStartLegStreet = resolveRouteStartLegStreet(currentLoc)
        val activeLossForTomTom = RadarAppState.gpsLossMuteState.value
        val isNoGpsParkingZoneNow = isNoGpsParkingZoneActiveNow(activeLossForTomTom)
        val activeGarageFallbackStreet = if (activeLossForTomTom.isMutedForGpsLoss &&
            arbitrated.speedMph.isFinite() &&
            arbitrated.speedMph <= GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH
        ) {
            extractFormattedGarageZoneStreet(activeLossForTomTom.matchedZoneLabel)
        } else {
            null
        }
        var activeLockedStreet = favoriteStreetLockState.lockedStreet?.takeIf { it.isNotBlank() }
        val prevLockedFavIdForTomTom = favoriteStreetLockState.lockedFavoriteId
        val sanitizedPreferredStreet = sanitizeStreetCandidateAgainstBareLocality(
            candidateStreet = preferredStreet,
            knownCity = resolved.city ?: lastKnownCity,
            lockedOrGarageStreet = activeLockedStreet ?: activeGarageFallbackStreet
        )
        val detectorGpsLostInGarageZoneForTomTom = isDetectorGpsLostInSavedGarageFootprint(
            lat = currentLoc?.latitude,
            lng = currentLoc?.longitude,
            speedMph = arbitrated.speedMph,
            lossState = activeLossForTomTom
        )
        val inSavedGarageFootprintForTomTom = isPointInActiveSavedGarageFootprint(
            lat = currentLoc?.latitude,
            lng = currentLoc?.longitude,
            speedMph = arbitrated.speedMph,
            savedGarageZones = cachedGpsLossZones,
            isGarageMuteActive = activeLossForTomTom.isMutedForGpsLoss,
            isDetectorGpsLostInGarageZone = detectorGpsLostInGarageZoneForTomTom,
            isNoGpsParkingZone = isNoGpsParkingZoneNow,
            hasExistingLock = !prevLockedFavIdForTomTom.isNullOrBlank() || !garageLockedRoadName.isNullOrBlank()
        )
        val favResolutionForTomTom = if (currentLoc != null) {
            val favoritesForTomTom = RadarAppState.favoriteDestinations.value
            val (navGuardStreetForTomTom, navGuardRemainingMetersForTomTom) =
                resolveActiveNavFavoriteGuardInputs()
            resolveFavoriteZoneStreetOverride(
                lat = currentLoc.latitude,
                lng = currentLoc.longitude,
                candidateStreet = sanitizedPreferredStreet,
                speedMph = arbitrated.speedMph,
                favorites = favoritesForTomTom,
                nowMs = nowMs,
                previousState = favoriteStreetLockState,
                bearingDeg = resolveBearingForStreetDebounce(currentLoc),
                lockRadiusMeters = resolveEffectiveFavoriteLockRadiusMeters(
                    location = currentLoc,
                    speedMph = arbitrated.speedMph,
                    favorites = favoritesForTomTom
                ),
                activeGarageMuteZoneLabel = activeLossForTomTom.matchedZoneLabel,
                isGarageMuteActive = activeLossForTomTom.isMutedForGpsLoss,
                isNoGpsParkingZone = isNoGpsParkingZoneNow,
                savedGarageZones = cachedGpsLossZones,
                isDetectorGpsLostInGarageZone = detectorGpsLostInGarageZoneForTomTom,
                activeNavStepStreet = navGuardStreetForTomTom,
                activeNavRemainingMeters = navGuardRemainingMetersForTomTom
            )
        } else {
            null
        }
        val hadLockedStreetForTomTom = activeLockedStreet ?: garageLockedRoadName?.takeIf { it.isNotBlank() }
        val effectiveLockedForTomTom = favResolutionForTomTom?.isLocked ?: (activeLockedStreet != null)
        val holdNoGpsUnknownForTomTom = isNoGpsParkingZoneNow &&
            effectiveLockedForTomTom &&
            AddressDisplayFormatter.isUncommittedPlaceholderStreet(
                favResolutionForTomTom?.resolvedStreet ?: activeLockedStreet
            )
        val shouldEvictForTomTom = if (favResolutionForTomTom != null) {
            shouldEvictLatchedGarageOrFavoriteStreet(
                previousLockedStreet = hadLockedStreetForTomTom,
                favResolutionIsLocked = favResolutionForTomTom.isLocked,
                speedMph = arbitrated.speedMph,
                distanceFromAnchorMeters = computeDistanceFromLockedFavoriteMeters(
                    currentLoc,
                    prevLockedFavIdForTomTom
                ),
                candidateStreet = sanitizedPreferredStreet,
                isInSavedGarageFootprintAtGarageSpeed = inSavedGarageFootprintForTomTom,
                isGarageMuteActive = activeLossForTomTom.isMutedForGpsLoss
            )
        } else {
            !inSavedGarageFootprintForTomTom &&
                !activeLossForTomTom.isMutedForGpsLoss &&
                ((hadLockedStreetForTomTom != null && activeLockedStreet == null) ||
                    shouldClearStaleGarageStreetLock(
                        previousLockedStreet = hadLockedStreetForTomTom,
                        nextIsLocked = activeLockedStreet != null,
                        speedMph = arbitrated.speedMph,
                        distanceFromAnchorMeters = null,
                        candidateStreet = sanitizedPreferredStreet
                    ))
        }
        if (hadLockedStreetForTomTom != null &&
            !holdNoGpsUnknownForTomTom &&
            shouldEvictForTomTom
        ) {
            clearStaleGarageLockedStreet(
                nowMs = nowMs,
                releasedFavoriteId = favResolutionForTomTom?.nextState?.releasedFavoriteId ?: prevLockedFavIdForTomTom
            )
            speedLimitProvider.resetQueryThrottleOnStreetUnlock()
            activeLockedStreet = null
        } else if (favResolutionForTomTom != null &&
            favResolutionForTomTom.isLocked &&
            !favResolutionForTomTom.resolvedStreet.isNullOrBlank()
        ) {
            activeLockedStreet = favResolutionForTomTom.resolvedStreet
        }
        val enteredLegRoadForTomTom = resolveCurrentEnteredLegRoadForNav(activeNavSnapshot, liveBearingForTomTom)
        val activeNavRoad = resolveActiveRouteCrossCheckRoad(
            routeStartLegStreet = routeStartLegStreet,
            isActiveNav = activeNavSnapshot.isActive,
            navStepPreviewRoadName = RadarAppState.navStepPreview.value?.roadName,
            activeStepRoadName = activeNavSnapshot.activeStep?.roadName,
            knownCity = resolved.city ?: lastKnownCity,
            enteredLegRoadName = enteredLegRoadForTomTom
        )
        val isLockedFavOrGarageForTomTom = activeLockedStreet != null || activeGarageFallbackStreet != null
        val activeNavRegimeUnstick = activeNavSnapshot.isActive &&
            SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick(
                isActiveNavigation = true,
                hasLockedStreet = isLockedFavOrGarageForTomTom,
                previousLimitMph = previousLimitMph,
                candidateLimitMph = resolved.limitMph,
                vehicleHeadingDeg = resolveBearingForStreetDebounce(currentLoc),
                committedRoadHeadingDeg = committedStreetBearingDeg,
                previousRoadName = lastKnownStreet.ifBlank {
                    RadarAppState.currentRoadName.value ?: activeNavRoad
                },
                candidateRoadName = sanitizedPreferredStreet,
                currentSpeedMph = arbitrated.speedMph
            )
        val matchedCrossCheckedStreet = AddressDisplayFormatter.crossCheckReverseGeocodedStreet(
            candidateAddress = sanitizedPreferredStreet,
            activeSnappedStreet = activeNavRoad
        )
        val activeNavCrossCheckRejected = activeNavSnapshot.isActive &&
            !activeNavRoad.isNullOrBlank() &&
            matchedCrossCheckedStreet == null &&
            !activeNavRegimeUnstick
        if (activeNavCrossCheckRejected &&
            activeLockedStreet == null &&
            activeGarageFallbackStreet == null &&
            routeStartLegStreet == null
        ) {
            return
        }
        val rawCrossCheckedStreet = matchedCrossCheckedStreet
            ?: activeLockedStreet
            ?: activeGarageFallbackStreet
            ?: routeStartLegStreet
            ?: if (activeNavCrossCheckRejected) null else sanitizedPreferredStreet
        val destDistMetersForTomTom = resolveDistanceToActiveOrRecentDestinationMeters(currentLoc)
        val nearDestinationHoldForTomTom = destDistMetersForTomTom != null &&
            destDistMetersForTomTom.isFinite() &&
            destDistMetersForTomTom in 0.0..ARRIVAL_NUMBERED_STREET_HOLD_RADIUS_METERS
        val nearArrivalHoldForTomTom = !activeNavSnapshot.isActive && nearDestinationHoldForTomTom
        val isFreshTomTomGeocode = resolved.source != "CACHE" &&
            resolved.source != "NONE" &&
            resolved.source != "REJECTED_PARALLEL_STREET"
        seedGeocodeAnchorFromProviderIfMissing()
        val providerOriginAnchorForTomTom = speedLimitProvider.currentGeocodeOriginAnchor()
        val preTomTomAnchor = freeDriveGeocodeAnchorTracker.currentAnchor() ?: providerOriginAnchorForTomTom
        val freeDriveOriginEvalForTomTom = evaluateFreeDriveOriginAnchoredRoadHold(
            tracker = freeDriveGeocodeAnchorTracker,
            lastKnownStreet = lastKnownStreet,
            currentRoadName = RadarAppState.currentRoadName.value,
            currentLat = currentLoc?.latitude,
            currentLon = currentLoc?.longitude,
            speedMph = arbitrated.speedMph,
            isActiveNavigation = activeNavSnapshot.isActive,
            isLockedFavoriteOrGarage = isLockedFavOrGarageForTomTom,
            isNearDestinationArrivalHold = nearArrivalHoldForTomTom
        )
        val anchorInvalidatedForTomTom = freeDriveOriginEvalForTomTom.isOriginInvalidated ||
            freeDriveGeocodeAnchorTracker.isCurrentAnchorInvalidatedAt(
                currentLoc?.latitude,
                currentLoc?.longitude
            )
        if (freeDriveOriginEvalForTomTom.isOriginInvalidated) {
            if (freeDriveOriginEvalForTomTom.shouldResetStreetHoldState) {
                resetStreetSwitchHoldState(nextCommittedBearingDeg = null)
            }
            if (lastKnownStreet != freeDriveOriginEvalForTomTom.updatedLastKnownStreet) {
                lastKnownStreet = freeDriveOriginEvalForTomTom.updatedLastKnownStreet
                lastActiveSnappedStreetKey = AddressDisplayFormatter.normalizeStreetNameForComparison(lastKnownStreet)
            }
            if (RadarAppState.currentRoadName.value != freeDriveOriginEvalForTomTom.updatedCurrentRoadName) {
                RadarAppState.updateCurrentRoadName(freeDriveOriginEvalForTomTom.updatedCurrentRoadName)
            }
        }
        val crossCheckedStreet = rawCrossCheckedStreet?.let { rawRoad ->
            val anchoredOrRaw = if (!activeNavSnapshot.isActive &&
                !isLockedFavOrGarageForTomTom &&
                !nearArrivalHoldForTomTom &&
                !isFreshTomTomGeocode &&
                preTomTomAnchor != null
            ) {
                AddressDisplayFormatter.resolveOriginAnchoredFreeDriveAddress(
                    rawAddress = rawRoad,
                    originLat = preTomTomAnchor.originLat,
                    originLon = preTomTomAnchor.originLon,
                    currentLat = currentLoc?.latitude,
                    currentLon = currentLoc?.longitude,
                    returnNullOnInvalidation = arbitrated.speedMph <= AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH
                )
            } else {
                rawRoad
            }
            val effectiveOriginLat = if (!isFreshTomTomGeocode) {
                preTomTomAnchor?.originLat
            } else {
                providerOriginAnchorForTomTom?.originLat ?: currentLoc?.latitude
            }
            val effectiveOriginLon = if (!isFreshTomTomGeocode) {
                preTomTomAnchor?.originLon
            } else {
                providerOriginAnchorForTomTom?.originLon ?: currentLoc?.longitude
            }
            anchoredOrRaw?.let { candidateRoad ->
                AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                    rawRoad = candidateRoad,
                    speedMph = arbitrated.speedMph,
                    isActiveNavigation = activeNavSnapshot.isActive,
                    isLockedFavoriteOrGarage = isLockedFavOrGarageForTomTom,
                    originLat = effectiveOriginLat,
                    originLon = effectiveOriginLon,
                    currentLat = currentLoc?.latitude,
                    currentLon = currentLoc?.longitude,
                    isNearDestinationArrivalHold = nearDestinationHoldForTomTom
                ).ifBlank { candidateRoad }
            }
        }
        val regimeUnstick = SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick(
            isActiveNavigation = activeNavSnapshot.isActive,
            hasLockedStreet = activeLockedStreet != null || activeGarageFallbackStreet != null,
            previousLimitMph = previousLimitMph,
            candidateLimitMph = resolved.limitMph,
            vehicleHeadingDeg = resolveBearingForStreetDebounce(currentLoc),
            committedRoadHeadingDeg = committedStreetBearingDeg,
            previousRoadName = lastKnownStreet.ifBlank { RadarAppState.currentRoadName.value },
            candidateRoadName = crossCheckedStreet,
            currentSpeedMph = arbitrated.speedMph
        )
        val forceImmediateForTomTom = regimeUnstick || freeDriveOriginEvalForTomTom.isOriginInvalidated
        if (!crossCheckedStreet.isNullOrBlank() && resolved.source != "REJECTED_PARALLEL_STREET") {
            if (forceImmediateForTomTom &&
                !isBareLocalityOrCityName(crossCheckedStreet, resolved.city ?: lastKnownCity)
            ) {
                if (!resolved.city.isNullOrBlank()) lastKnownCity = resolved.city
                if (!resolved.state.isNullOrBlank()) lastKnownState = resolved.state
            }
            val roadBeforeCommit = RadarAppState.currentRoadName.value
            val debouncedStreet = applyStreetCandidateWithDrivewayDebounce(
                candidateStreet = crossCheckedStreet,
                location = currentLoc,
                speedMph = arbitrated.speedMph,
                nowMs = nowMs,
                routeStartLegStreet = routeStartLegStreet,
                countParallelCandidateTick = true,
                forceImmediateRegimeCommit = forceImmediateForTomTom,
                previousLimitMph = previousLimitMph,
                candidateLimitMph = resolved.limitMph
            )
            if (debouncedStreet.isNotBlank()) {
                val lockedNow = favoriteStreetLockState.lockedStreet?.takeIf { it.isNotBlank() }
                if (lockedNow != null) {
                    lastRejectedParallelStreetKey = ""
                    garageLockedRoadName = lockedNow
                    lastKnownStreet = lockedNow
                    if (RadarAppState.currentRoadName.value != lockedNow) {
                        RadarAppState.updateCurrentRoadName(lockedNow)
                    }
                    val lockedKey = AddressDisplayFormatter.normalizeStreetNameForComparison(lockedNow)
                    if (lockedKey.isNotEmpty()) {
                        lastActiveSnappedStreetKey = lockedKey
                    }
                } else if (!isBareLocalityOrCityName(debouncedStreet, resolved.city ?: lastKnownCity)) {
                    val acceptedCandidate = AddressDisplayFormatter.doStreetNamesMatch(debouncedStreet, crossCheckedStreet)
                    val destDistMeters = destDistMetersForTomTom
                    val existingNumberedRoad = if (anchorInvalidatedForTomTom &&
                        !isLockedFavOrGarageForTomTom &&
                        !nearDestinationHoldForTomTom
                    ) {
                        null
                    } else {
                        listOf(
                            RadarAppState.currentRoadName.value,
                            lastKnownStreet
                        ).firstOrNull { existingRoad ->
                            shouldPreserveNumberedRoadOverUnnumberedSnap(
                                currentRoadName = existingRoad,
                                candidateRoadName = debouncedStreet,
                                speedMph = arbitrated.speedMph,
                                lockedFavoriteId = favoriteStreetLockState.lockedFavoriteId,
                                distanceToDestinationMeters = destDistMeters,
                                isExplicitHighway = isExplicitHighway,
                                isActiveNavigation = activeNavSnapshot.isActive,
                                isOriginInvalidated = anchorInvalidatedForTomTom
                            )
                        }
                    }
                    val sameAsCurrent = AddressDisplayFormatter.doStreetNamesMatch(lastKnownStreet, debouncedStreet)
                    if (existingNumberedRoad != null) {
                        lastKnownStreet = existingNumberedRoad
                    } else {
                        lastKnownStreet = debouncedStreet
                    }
                    if (acceptedCandidate) {
                        lastRejectedParallelStreetKey = ""
                        val resolvedKey = AddressDisplayFormatter.normalizeStreetNameForComparison(debouncedStreet)
                        if (resolvedKey.isNotEmpty()) {
                            lastActiveSnappedStreetKey = resolvedKey
                        }
                        resolveBearingForStreetDebounce(currentLoc)?.let { liveBearing ->
                            if (!sameAsCurrent ||
                                committedStreetBearingDeg == null ||
                                arbitrated.speedMph >= AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH
                            ) {
                                committedStreetBearingDeg = liveBearing
                            }
                        }
                        val targetRoadToPublish = existingNumberedRoad ?: debouncedStreet
                        if (RadarAppState.currentRoadName.value != targetRoadToPublish) {
                            RadarAppState.updateCurrentRoadName(targetRoadToPublish)
                        }
                        if (!isLockedFavOrGarageForTomTom) {
                            if (isFreshTomTomGeocode && currentLoc != null) {
                                freeDriveGeocodeAnchorTracker.consumePendingStopLookup()
                                freeDriveGeocodeAnchorTracker.recordAnchor(
                                    address = targetRoadToPublish,
                                    originLat = providerOriginAnchorForTomTom?.originLat ?: currentLoc.latitude,
                                    originLon = providerOriginAnchorForTomTom?.originLon ?: currentLoc.longitude,
                                    nowMs = nowMs
                                )
                            } else if (freeDriveGeocodeAnchorTracker.currentAnchor() == null &&
                                !freeDriveGeocodeAnchorTracker.isPendingFreshLookupOnStop() &&
                                providerOriginAnchorForTomTom != null
                            ) {
                                freeDriveGeocodeAnchorTracker.recordAnchor(
                                    address = targetRoadToPublish,
                                    originLat = providerOriginAnchorForTomTom.originLat,
                                    originLon = providerOriginAnchorForTomTom.originLon,
                                    nowMs = providerOriginAnchorForTomTom.recordedAtMs
                                )
                            }
                        }
                        if (forceImmediateForTomTom &&
                            RadarAppState.currentRoadName.value != roadBeforeCommit &&
                            RadarAppState.settings.value.showRoadControlsEnabled
                        ) {
                            lastRoadControlEvalAtMs = 0L
                            recomputeUpcomingRoadControlsNow()
                        }
                    } else {
                        val rejectedKey = AddressDisplayFormatter.normalizeStreetNameForComparison(
                            resolved.roadName ?: crossCheckedStreet
                        )
                        if (rejectedKey.isNotEmpty()) {
                            lastRejectedParallelStreetKey = rejectedKey
                        }
                        val preservedCommitted = lastKnownStreet.ifBlank { debouncedStreet }
                        if (preservedCommitted.isNotBlank() &&
                            RadarAppState.currentRoadName.value != preservedCommitted
                        ) {
                            RadarAppState.updateCurrentRoadName(preservedCommitted)
                        }
                    }
                }
            }
        }
        val acceptedResolvedStreet = crossCheckedStreet != null &&
            (lastKnownStreet.isBlank() || AddressDisplayFormatter.doStreetNamesMatch(lastKnownStreet, crossCheckedStreet))
        if (acceptedResolvedStreet || activeNavRoad == null) {
            if (!resolved.city.isNullOrBlank()) lastKnownCity = resolved.city
            if (!resolved.state.isNullOrBlank()) lastKnownState = resolved.state
        }
        publishFreeDriveLocationInfo(nowMs)
    }

    private fun resolveActiveOrRecentArrivalDestinationPoint(): LatLngPoint? {
        val navDest = RadarAppState.activeNavigationState.value.destination
        if (navDest != null && navDest.lat.isFinite() && navDest.lng.isFinite()) {
            return LatLngPoint(navDest.lat, navDest.lng).also {
                lastActiveOrArrivedDestinationPoint = it
            }
        }
        val activeDest = RadarAppState.activeDestination.value
        if (activeDest != null && activeDest.lat.isFinite() && activeDest.lng.isFinite()) {
            return LatLngPoint(activeDest.lat, activeDest.lng).also {
                lastActiveOrArrivedDestinationPoint = it
            }
        }
        val summaryDest = RadarAppState.completedTripSummary.value?.destinationPoint
        if (summaryDest != null && summaryDest.lat.isFinite() && summaryDest.lng.isFinite()) {
            return summaryDest
        }
        if (RadarAppState.tripCompleted.value || breadcrumbRepository.isAwaitingArrivalCutoff()) {
            return lastActiveOrArrivedDestinationPoint
        }
        return null
    }

    private fun resolveDistanceToActiveOrRecentDestinationMeters(location: Location?): Double? {
        if (location == null || !location.latitude.isFinite() || !location.longitude.isFinite()) {
            return null
        }
        val destPt = resolveActiveOrRecentArrivalDestinationPoint() ?: return null
        return AheadFilter.haversineMeters(
            LatLngPoint(location.latitude, location.longitude),
            destPt
        ).takeIf { it.isFinite() }
    }

    private fun computeDistanceFromLockedFavoriteMeters(
        location: Location?,
        lockedFavoriteId: String?
    ): Double? {
        if (location == null || lockedFavoriteId.isNullOrBlank()) return null
        if (lockedFavoriteId == GARAGE_ZONE_STREET_LOCK_ID) return null
        val fav = RadarAppState.favoriteDestinations.value.firstOrNull { it.id == lockedFavoriteId }
            ?: return null
        val currentPt = LatLngPoint(location.latitude, location.longitude)
        val bestDist = distanceToFavoriteOrDrivewayMeters(currentPt, fav)
        return bestDist.takeIf { it.isFinite() }
    }

    private fun resolveEffectiveFavoriteLockRadiusMeters(
        location: Location,
        speedMph: Double,
        favorites: List<FavoriteDestination>
    ): Double {
        val currentFixPt = LatLngPoint(location.latitude, location.longitude)
        val isCreepingNearHomeOrWorkPin = speedMph.isFinite() &&
            speedMph <= COLD_START_PIN_HOLD_CREEP_MAX_SPEED_MPH &&
            favorites.any { fav ->
                (fav.slotType == FavoriteSlotType.HOME || fav.slotType == FavoriteSlotType.WORK) &&
                    distanceToFavoriteOrDrivewayMeters(currentFixPt, fav) <= COLD_START_PIN_HOLD_RADIUS_METERS
            }
        return if (isCreepingNearHomeOrWorkPin) {
            maxOf(FAVORITE_STREET_LOCK_RADIUS_METERS, COLD_START_PIN_HOLD_RADIUS_METERS)
        } else {
            FAVORITE_STREET_LOCK_RADIUS_METERS
        }
    }

    private fun isDetectorGpsLostInSavedGarageFootprint(
        lat: Double?,
        lng: Double?,
        speedMph: Double,
        lossState: com.example.state.GpsLossMuteState
    ): Boolean {
        return isRawDetectorGpsLostAtGarageSpeed(
            effectiveSpeedMph = speedMph,
            currentLossState = lossState
        ) && findMatchingSavedGarageZoneAtGarageSpeed(
            lat = lat,
            lng = lng,
            effectiveSpeedMph = speedMph,
            isAlreadyLatched = GpsSignalLossMonitor.isSavedGarageMuteActive(lossState)
        ) != null
    }

    private fun resolveActiveNavFavoriteGuardInputs(): Pair<String?, Int?> {
        val navState = RadarAppState.activeNavigationState.value
        if (!navState.isActive) return null to null
        val stepStreet = navState.activeStep?.roadName?.takeIf { it.isNotBlank() }
            ?: RadarAppState.navStepPreview.value?.roadName?.takeIf { it.isNotBlank() }
            ?: navState.currentRoad.takeIf { it.isNotBlank() }
        val remainingMeters = navState.destinationRemainingMeters.takeIf { it > 0 }
            ?: navState.destinationTravelEstimate?.remainingMeters?.takeIf { it > 0 }
        return stepStreet to remainingMeters
    }

    private fun clearStaleGarageLockedStreet(
        nowMs: Long,
        releasedFavoriteId: String? = null
    ) {
        val staleLockedStreet = favoriteStreetLockState.lockedStreet?.takeIf { it.isNotBlank() }
            ?: garageLockedRoadName?.takeIf { it.isNotBlank() }
        val effectiveReleasedId = releasedFavoriteId
            ?: favoriteStreetLockState.releasedFavoriteId
            ?: favoriteStreetLockState.lockedFavoriteId
        favoriteStreetLockState = FavoriteStreetLockState(
            releasedFavoriteId = effectiveReleasedId
        )
        garageLockedRoadName = null
        if (staleLockedStreet != null) {
            val navState = RadarAppState.activeNavigationState.value
            val activeRouteStepRoad = resolveActiveRouteCrossCheckRoad(
                routeStartLegStreet = null,
                isActiveNav = navState.isActive,
                navStepPreviewRoadName = RadarAppState.navStepPreview.value?.roadName,
                activeStepRoadName = navState.activeStep?.roadName,
                knownCity = lastKnownCity
            )
            val eviction = resolveStaleGarageStreetEviction(
                staleLockedStreet = staleLockedStreet,
                currentRoadName = RadarAppState.currentRoadName.value,
                isActiveNav = navState.isActive,
                activeRouteStepRoadName = activeRouteStepRoad,
                knownCity = lastKnownCity
            )
            if (eviction.shouldEvictCurrentRoad) {
                RadarAppState.updateCurrentRoadName(eviction.replacementRoadName)
            }
            if (lastKnownStreet.isNotBlank() &&
                AddressDisplayFormatter.doStreetNamesMatch(lastKnownStreet, staleLockedStreet)
            ) {
                lastKnownStreet = eviction.replacementRoadName.orEmpty()
                lastActiveSnappedStreetKey = eviction.replacementRoadName
                    ?.let { AddressDisplayFormatter.normalizeStreetNameForComparison(it) }
                    .orEmpty()
            }
        }
        committedStreetBearingDeg = null
        lastDebouncedActiveStepIndex = null
        movingParallelCandidateKey = ""
        movingParallelCandidateTicks = 0
        lastRejectedParallelStreetKey = ""
        streetSwitchDebouncer.reset()
        freeDriveGeocodeAnchorTracker.reset()
        lastResidentialGeocodeAtMs = 0L
        lastResidentialGeocodeLocation = null
        lastTurnGeocodeResetAtMs = 0L
        publishFreeDriveLocationInfo(nowMs)
    }

    private data class GeocoderStreetCandidate(
        val subThoroughfare: String?,
        val thoroughfare: String?,
        val city: String?,
        val state: String?
    )

    private fun resolveRouteStartLegStreet(location: Location?): String? {
        val navState = RadarAppState.activeNavigationState.value
        if (!navState.isActive) return null
        val loc = location ?: RadarAppState.currentLocation.value ?: return null
        val routeStart = RadarAppState.activeRoutePlan.value?.points?.firstOrNull()
            ?: RadarAppState.routePoints.value.firstOrNull()
            ?: return null
        return AddressDisplayFormatter.resolveRouteStartPreferredStreet(
            currentLat = loc.latitude,
            currentLng = loc.longitude,
            routeStartLat = routeStart.lat,
            routeStartLng = routeStart.lng,
            activeNavCurrentRoad = navState.currentRoad,
            activeStepRoadName = navState.activeStep?.roadName,
            firstStepRoadName = navState.steps.firstOrNull()?.roadName
                ?: RadarAppState.activeRoutePlan.value?.steps?.firstOrNull()?.roadName
        )
    }

    private fun resolveBearingForStreetDebounce(location: Location?): Double? {
        if (location != null && location.hasBearing() && location.bearing.isFinite()) {
            val bearing = location.bearing.toDouble()
            if (bearing > 0.0 || (location.hasSpeed() && location.speed > 0.5f)) {
                return bearing
            }
        }
        return lastValidHeadingDeg
    }

    private fun applyStreetCandidateWithDrivewayDebounce(
        candidateStreet: String,
        location: Location?,
        speedMph: Double,
        nowMs: Long,
        routeStartLegStreet: String? = resolveRouteStartLegStreet(location),
        countParallelCandidateTick: Boolean = false,
        forceImmediateRegimeCommit: Boolean = false,
        previousLimitMph: Int? = null,
        candidateLimitMph: Int? = null
    ): String {
        val cleanedCandidate = AddressDisplayFormatter.stripLeadingBareStatePrefix(candidateStreet)
            .ifBlank { candidateStreet }
        if (location != null) {
            val prevLockedStreet = favoriteStreetLockState.lockedStreet?.takeIf { it.isNotBlank() }
            val prevLockedFavId = favoriteStreetLockState.lockedFavoriteId
            val favorites = RadarAppState.favoriteDestinations.value
            val activeLossState = RadarAppState.gpsLossMuteState.value
            val isNoGpsParkingZone = isNoGpsParkingZoneActiveNow(activeLossState)
            val detectorGpsLostInGarageZone = isDetectorGpsLostInSavedGarageFootprint(
                lat = location.latitude,
                lng = location.longitude,
                speedMph = speedMph,
                lossState = activeLossState
            )
            val inSavedGarageFootprintAtGarageSpeed = isPointInActiveSavedGarageFootprint(
                lat = location.latitude,
                lng = location.longitude,
                speedMph = speedMph,
                savedGarageZones = cachedGpsLossZones,
                isGarageMuteActive = activeLossState.isMutedForGpsLoss,
                isDetectorGpsLostInGarageZone = detectorGpsLostInGarageZone,
                isNoGpsParkingZone = isNoGpsParkingZone,
                hasExistingLock = !prevLockedFavId.isNullOrBlank() || !garageLockedRoadName.isNullOrBlank()
            )
            val (navGuardStreetForDebounce, navGuardRemainingMetersForDebounce) =
                resolveActiveNavFavoriteGuardInputs()
            val favResolution = resolveFavoriteZoneStreetOverride(
                lat = location.latitude,
                lng = location.longitude,
                candidateStreet = cleanedCandidate,
                speedMph = speedMph,
                favorites = favorites,
                nowMs = nowMs,
                previousState = favoriteStreetLockState,
                bearingDeg = resolveBearingForStreetDebounce(location),
                lockRadiusMeters = resolveEffectiveFavoriteLockRadiusMeters(
                    location = location,
                    speedMph = speedMph,
                    favorites = favorites
                ),
                activeGarageMuteZoneLabel = activeLossState.matchedZoneLabel,
                isGarageMuteActive = activeLossState.isMutedForGpsLoss,
                isNoGpsParkingZone = isNoGpsParkingZone,
                savedGarageZones = cachedGpsLossZones,
                isDetectorGpsLostInGarageZone = detectorGpsLostInGarageZone,
                activeNavStepStreet = navGuardStreetForDebounce,
                activeNavRemainingMeters = navGuardRemainingMetersForDebounce
            )
            val holdNoGpsUnknownLock = isNoGpsParkingZone &&
                favResolution.isLocked &&
                AddressDisplayFormatter.isUncommittedPlaceholderStreet(favResolution.resolvedStreet)
            val departedOnCrossStreet = !holdNoGpsUnknownLock &&
                shouldEvictLatchedGarageOrFavoriteStreet(
                    previousLockedStreet = prevLockedStreet ?: garageLockedRoadName,
                    favResolutionIsLocked = favResolution.isLocked,
                    speedMph = speedMph,
                    distanceFromAnchorMeters = computeDistanceFromLockedFavoriteMeters(location, prevLockedFavId),
                    candidateStreet = cleanedCandidate,
                    isInSavedGarageFootprintAtGarageSpeed = inSavedGarageFootprintAtGarageSpeed,
                    isGarageMuteActive = activeLossState.isMutedForGpsLoss
                )
            if (departedOnCrossStreet) {
                clearStaleGarageLockedStreet(
                    nowMs = nowMs,
                    releasedFavoriteId = favResolution.nextState.releasedFavoriteId ?: prevLockedFavId
                )
                speedLimitProvider.resetQueryThrottleOnStreetUnlock()
            } else {
                favoriteStreetLockState = favResolution.nextState
                if (favResolution.isLocked && !favResolution.resolvedStreet.isNullOrBlank()) {
                    garageLockedRoadName = favResolution.resolvedStreet
                    residentialGeocodeJob?.cancel()
                    residentialGeocodeJob = null
                    movingParallelCandidateKey = ""
                    movingParallelCandidateTicks = 0
                    streetSwitchDebouncer.reset()
                    return favResolution.resolvedStreet
                }
            }
        }
        if (!routeStartLegStreet.isNullOrBlank()) {
            // Within 20 m of active route start, prefer the active route's current leg street name
            // over a noisy reverse-geocode cross-street while preserving any same-street house number.
            val cleanedRouteStart = AddressDisplayFormatter.stripLeadingBareStatePrefix(routeStartLegStreet)
                .ifBlank { routeStartLegStreet }
            movingParallelCandidateKey = ""
            movingParallelCandidateTicks = 0
            streetSwitchDebouncer.reset()
            return if (AddressDisplayFormatter.doStreetNamesMatch(cleanedCandidate, cleanedRouteStart)) {
                cleanedCandidate
            } else {
                cleanedRouteStart
            }
        }
        val bearingNow = resolveBearingForStreetDebounce(location)
        val navState = RadarAppState.activeNavigationState.value
        val isActiveNav = navState.isActive
        val activeStepIndex = if (isActiveNav && navState.activeStepIndex >= 0) navState.activeStepIndex else null
        val stepIndexAdvanced = isActiveNav &&
            activeStepIndex != null &&
            lastDebouncedActiveStepIndex != null &&
            activeStepIndex != lastDebouncedActiveStepIndex
        if (!isActiveNav) {
            lastDebouncedActiveStepIndex = null
        }
        val activeRouteLegBearingDeg = if (isActiveNav) {
            val routePts = RadarAppState.activeRoutePlan.value?.points
                ?.takeIf { it.size >= 2 }
                ?: RadarAppState.routePoints.value
            resolveActiveRouteLegBearingDeg(
                lat = location?.latitude,
                lng = location?.longitude,
                routePoints = routePts,
                activeStep = navState.activeStep
            )
        } else {
            null
        }
        val currentCommittedForMovingGuard = lastKnownStreet.ifBlank {
            RadarAppState.currentRoadName.value.orEmpty()
        }
        val deltaFromLegDeg = if (bearingNow != null && activeRouteLegBearingDeg != null) {
            angularDeltaDeg(bearingNow, activeRouteLegBearingDeg)
        } else {
            null
        }
        val deltaFromCommittedDeg = if (bearingNow != null && committedStreetBearingDeg != null) {
            angularDeltaDeg(bearingNow, committedStreetBearingDeg!!)
        } else {
            null
        }
        val headingDeltaFromCommittedDeg = when {
            deltaFromLegDeg != null && deltaFromCommittedDeg != null -> maxOf(deltaFromLegDeg, deltaFromCommittedDeg)
            deltaFromCommittedDeg != null -> deltaFromCommittedDeg
            else -> deltaFromLegDeg
        }
        val enteredLegRoadForMovingGuard = resolveCurrentEnteredLegRoadForNav(navState, bearingNow)
        val activeRouteStepRoadForMovingGuard = resolveActiveRouteCrossCheckRoad(
            routeStartLegStreet = routeStartLegStreet,
            isActiveNav = isActiveNav,
            navStepPreviewRoadName = RadarAppState.navStepPreview.value?.roadName,
            activeStepRoadName = navState.activeStep?.roadName,
            knownCity = lastKnownCity,
            enteredLegRoadName = enteredLegRoadForMovingGuard
        )
        val candidateNormKey = AddressDisplayFormatter.normalizeStreetNameForComparison(cleanedCandidate)
        val immediateUnstickRequested = forceImmediateRegimeCommit || stepIndexAdvanced
        if (immediateUnstickRequested &&
            cleanedCandidate.isNotBlank() &&
            !AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleanedCandidate) &&
            !isBareLocalityOrCityName(cleanedCandidate, lastKnownCity)
        ) {
            movingParallelCandidateKey = ""
            movingParallelCandidateTicks = 0
            lastRejectedParallelStreetKey = ""
            streetSwitchDebouncer.reset()
            streetSwitchDebouncer.evaluate(
                currentStreet = "",
                candidateStreet = cleanedCandidate,
                speedMph = speedMph,
                lat = location?.latitude,
                lng = location?.longitude,
                bearingDeg = bearingNow,
                nowMs = nowMs,
                activeRouteLegBearingDeg = activeRouteLegBearingDeg,
                committedStreetBearingDeg = bearingNow,
                isActiveNav = isActiveNav,
                activeStepIndex = activeStepIndex,
                activeStepIndexAdvanced = stepIndexAdvanced,
                previousLimitMph = previousLimitMph,
                candidateLimitMph = candidateLimitMph,
                forceRegimeUnstick = true
            )
            committedStreetBearingDeg = bearingNow
            if (isActiveNav && activeStepIndex != null) {
                lastDebouncedActiveStepIndex = activeStepIndex
                lastObservedActiveNavStepIndex = activeStepIndex
            }
            if (candidateNormKey.isNotEmpty()) {
                lastActiveSnappedStreetKey = candidateNormKey
            }
            lastKnownStreet = cleanedCandidate
            if (RadarAppState.currentRoadName.value != cleanedCandidate) {
                RadarAppState.updateCurrentRoadName(cleanedCandidate)
            }
            lastRoadControlEvalAtMs = 0L
            publishFreeDriveLocationInfo(nowMs)
            return cleanedCandidate
        }
        val committedIsPlaceholder = currentCommittedForMovingGuard.isBlank() ||
            AddressDisplayFormatter.isUncommittedPlaceholderStreet(currentCommittedForMovingGuard)
        val matchesCommitted = !committedIsPlaceholder &&
            AddressDisplayFormatter.doStreetNamesMatch(currentCommittedForMovingGuard, cleanedCandidate)
        if (committedIsPlaceholder ||
            matchesCommitted ||
            stepIndexAdvanced ||
            (headingDeltaFromCommittedDeg != null &&
                headingDeltaFromCommittedDeg >= AddressDisplayFormatter.CROSS_STREET_TURN_BYPASS_MIN_DEG)
        ) {
            movingParallelCandidateKey = ""
            movingParallelCandidateTicks = 0
            if (matchesCommitted) {
                lastRejectedParallelStreetKey = ""
            }
        } else if (countParallelCandidateTick && candidateNormKey.isNotEmpty()) {
            if (candidateNormKey == movingParallelCandidateKey) {
                movingParallelCandidateTicks += 1
            } else {
                movingParallelCandidateKey = candidateNormKey
                movingParallelCandidateTicks = 1
            }
        }
        val effectiveCandidateTicks = if (candidateNormKey.isNotEmpty() && candidateNormKey == movingParallelCandidateKey) {
            movingParallelCandidateTicks
        } else {
            if (countParallelCandidateTick) 1 else 0
        }
        if (shouldRejectMovingCityParallelStreetBlip(
                speedMph = speedMph,
                currentCommittedStreet = currentCommittedForMovingGuard,
                candidateStreet = cleanedCandidate,
                activeRouteStepRoad = activeRouteStepRoadForMovingGuard,
                headingDeltaFromCommittedDeg = headingDeltaFromCommittedDeg,
                stepIndexAdvanced = stepIndexAdvanced,
                consecutiveCandidateTicks = effectiveCandidateTicks
            )
        ) {
            return currentCommittedForMovingGuard
        }
        val navActiveStep = navState.activeStep
        val navIsNonStraightTurn = isActiveNav && (
            (navActiveStep != null && isNonStraightTurnManeuverDirection(navActiveStep.maneuverDirection)) ||
                (navActiveStep == null && isNonStraightTurnManeuverDirection(RadarAppState.navStepPreview.value?.maneuverDirection))
            )
        val navTurnTargetRoad = if (navIsNonStraightTurn) {
            val activeStepRoad = navActiveStep?.roadName?.takeIf { it.isNotBlank() }
                ?: RadarAppState.navStepPreview.value?.roadName?.takeIf { it.isNotBlank() }
            val nextRoad = navState.nextStep?.roadName?.takeIf { it.isNotBlank() }
            when {
                activeStepRoad != null && !AddressDisplayFormatter.doStreetNamesMatch(activeStepRoad, lastKnownStreet) ->
                    activeStepRoad
                nextRoad != null -> nextRoad
                else -> activeStepRoad
            }
        } else {
            null
        }
        val remainingManeuverMeters = if (isActiveNav) {
            navState.remainingManeuverDistanceMeters.takeIf { it >= 0 }
                ?: RadarAppState.navStepPreview.value?.distanceMeters?.takeIf { it >= 0 }
        } else {
            null
        }
        val result = streetSwitchDebouncer.evaluate(
            currentStreet = lastKnownStreet,
            candidateStreet = cleanedCandidate,
            speedMph = speedMph,
            lat = location?.latitude,
            lng = location?.longitude,
            bearingDeg = bearingNow,
            nowMs = nowMs,
            activeRouteLegBearingDeg = activeRouteLegBearingDeg,
            committedStreetBearingDeg = committedStreetBearingDeg,
            isActiveNav = isActiveNav,
            activeStepIndex = activeStepIndex,
            activeStepIndexAdvanced = stepIndexAdvanced,
            remainingManeuverDistanceMeters = remainingManeuverMeters,
            isNonStraightTurnManeuver = navIsNonStraightTurn,
            nextStepRoadName = navTurnTargetRoad,
            previousLimitMph = previousLimitMph,
            candidateLimitMph = candidateLimitMph,
            forceRegimeUnstick = immediateUnstickRequested
        )
        val candidateAccepted = result.isNotBlank() &&
            AddressDisplayFormatter.doStreetNamesMatch(result, cleanedCandidate)
        val distinctStreetCommitted = candidateAccepted &&
            (lastKnownStreet.isBlank() ||
                !AddressDisplayFormatter.doStreetNamesMatch(lastKnownStreet, result))
        if (distinctStreetCommitted) {
            movingParallelCandidateKey = ""
            movingParallelCandidateTicks = 0
            lastRejectedParallelStreetKey = ""
        }
        if (isActiveNav && activeStepIndex != null &&
            (lastDebouncedActiveStepIndex == null || distinctStreetCommitted)
        ) {
            lastDebouncedActiveStepIndex = activeStepIndex
        }
        if (bearingNow != null && candidateAccepted) {
            if (distinctStreetCommitted || committedStreetBearingDeg == null) {
                committedStreetBearingDeg = bearingNow
            }
        }
        return result
    }

    private fun resolveActiveSnappedStreetName(): String? {
        val lockedGarageRoad = garageLockedRoadName?.takeIf { it.isNotBlank() }
        fun filterGarageLocked(street: String?): String? {
            val clean = street?.takeIf { it.isNotBlank() } ?: return null
            if (lockedGarageRoad != null &&
                AddressDisplayFormatter.doStreetNamesMatch(clean, lockedGarageRoad)
            ) {
                return null
            }
            if (lastRejectedParallelStreetKey.isNotEmpty() &&
                lastKnownStreet.isNotBlank() &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(lastKnownStreet) &&
                AddressDisplayFormatter.normalizeStreetNameForComparison(clean) == lastRejectedParallelStreetKey &&
                !AddressDisplayFormatter.doStreetNamesMatch(clean, lastKnownStreet)
            ) {
                return lastKnownStreet
            }
            return clean
        }
        val navState = RadarAppState.activeNavigationState.value
        val navRoad = if (navState.isActive) filterGarageLocked(navState.currentRoad) else null
        return navRoad ?: filterGarageLocked(RadarAppState.currentRoadName.value)
    }

    private fun syncActiveStreetAndRefreshResidentialAddress(
        location: Location,
        speedMph: Double,
        nowMs: Long
    ) {
        if (isSimulationIsolationActive()) return
        reconcileActiveNavStepTransitionIfNeeded(
            location = location,
            speedMph = speedMph,
            nowMs = nowMs,
            triggerRoadControlRecompute = false
        )
        val prevLockedStreet = favoriteStreetLockState.lockedStreet?.takeIf { it.isNotBlank() }
        val prevLockedFavId = favoriteStreetLockState.lockedFavoriteId
        val routeStartLegStreet = resolveRouteStartLegStreet(location)
        val rawSnappedStreet = resolveActiveSnappedStreetName()
        // Prevent a self-written garage-locked road name in RadarAppState.currentRoadName (or
        // activeNavigationState.currentRoad) from feeding back as an independently snapped street.
        val sanitizedSnappedStreet = if (rawSnappedStreet != null &&
            garageLockedRoadName != null &&
            AddressDisplayFormatter.doStreetNamesMatch(rawSnappedStreet, garageLockedRoadName)
        ) {
            null
        } else {
            rawSnappedStreet
        }
        var effectiveSnappedStreet = when {
            !routeStartLegStreet.isNullOrBlank() &&
                (sanitizedSnappedStreet.isNullOrBlank() ||
                    !AddressDisplayFormatter.doStreetNamesMatch(sanitizedSnappedStreet, routeStartLegStreet)) ->
                routeStartLegStreet
            else -> sanitizedSnappedStreet
        }?.takeUnless { isBareLocalityOrCityName(it, lastKnownCity) }
        val favorites = RadarAppState.favoriteDestinations.value
        val activeLossState = RadarAppState.gpsLossMuteState.value
        val isNoGpsParkingZone = isNoGpsParkingZoneActiveNow(activeLossState)
        val effectiveFavLockRadiusMeters = resolveEffectiveFavoriteLockRadiusMeters(
            location = location,
            speedMph = speedMph,
            favorites = favorites
        )
        val detectorGpsLostInGarageZone = isDetectorGpsLostInSavedGarageFootprint(
            lat = location.latitude,
            lng = location.longitude,
            speedMph = speedMph,
            lossState = activeLossState
        )
        val inSavedGarageFootprintAtGarageSpeed = isPointInActiveSavedGarageFootprint(
            lat = location.latitude,
            lng = location.longitude,
            speedMph = speedMph,
            savedGarageZones = cachedGpsLossZones,
            isGarageMuteActive = activeLossState.isMutedForGpsLoss,
            isDetectorGpsLostInGarageZone = detectorGpsLostInGarageZone,
            isNoGpsParkingZone = isNoGpsParkingZone,
            hasExistingLock = !prevLockedFavId.isNullOrBlank() || !garageLockedRoadName.isNullOrBlank()
        )
        val (navGuardStreet, navGuardRemainingMeters) = resolveActiveNavFavoriteGuardInputs()
        val favResolution = resolveFavoriteZoneStreetOverride(
            lat = location.latitude,
            lng = location.longitude,
            candidateStreet = effectiveSnappedStreet,
            speedMph = speedMph,
            favorites = favorites,
            nowMs = nowMs,
            previousState = favoriteStreetLockState,
            bearingDeg = resolveBearingForStreetDebounce(location),
            lockRadiusMeters = effectiveFavLockRadiusMeters,
            activeGarageMuteZoneLabel = activeLossState.matchedZoneLabel,
            isGarageMuteActive = activeLossState.isMutedForGpsLoss,
            isNoGpsParkingZone = isNoGpsParkingZone,
            savedGarageZones = cachedGpsLossZones,
            isDetectorGpsLostInGarageZone = detectorGpsLostInGarageZone,
            activeNavStepStreet = navGuardStreet,
            activeNavRemainingMeters = navGuardRemainingMeters
        )
        val holdNoGpsUnknownLock = isNoGpsParkingZone &&
            favResolution.isLocked &&
            AddressDisplayFormatter.isUncommittedPlaceholderStreet(favResolution.resolvedStreet)
        val garageLockedSnapshot = garageLockedRoadName
        val shouldClearGarageLock = !holdNoGpsUnknownLock &&
            shouldEvictLatchedGarageOrFavoriteStreet(
                previousLockedStreet = prevLockedStreet ?: garageLockedSnapshot,
                favResolutionIsLocked = favResolution.isLocked,
                speedMph = speedMph,
                distanceFromAnchorMeters = computeDistanceFromLockedFavoriteMeters(location, prevLockedFavId),
                candidateStreet = effectiveSnappedStreet,
                isInSavedGarageFootprintAtGarageSpeed = inSavedGarageFootprintAtGarageSpeed,
                isGarageMuteActive = activeLossState.isMutedForGpsLoss
            )
        if (shouldClearGarageLock) {
            val staleRoad = prevLockedStreet ?: garageLockedSnapshot
            clearStaleGarageLockedStreet(
                nowMs = nowMs,
                releasedFavoriteId = favResolution.nextState.releasedFavoriteId ?: prevLockedFavId
            )
            speedLimitProvider.resetQueryThrottleOnStreetUnlock()
            if (staleRoad != null &&
                effectiveSnappedStreet != null &&
                AddressDisplayFormatter.doStreetNamesMatch(effectiveSnappedStreet, staleRoad)
            ) {
                effectiveSnappedStreet = null
            }
        } else {
            favoriteStreetLockState = favResolution.nextState
            if (favResolution.isLocked && !favResolution.resolvedStreet.isNullOrBlank()) {
                residentialGeocodeJob?.cancel()
                residentialGeocodeJob = null
                streetSwitchDebouncer.reset()
                val lockedStreet = favResolution.resolvedStreet
                garageLockedRoadName = lockedStreet
                val lockedKey = AddressDisplayFormatter.normalizeStreetNameForComparison(lockedStreet)
                if (lockedKey.isNotEmpty()) {
                    lastActiveSnappedStreetKey = lockedKey
                }
                if (RadarAppState.currentRoadName.value != lockedStreet) {
                    RadarAppState.updateCurrentRoadName(lockedStreet)
                }
                if (lastKnownStreet != lockedStreet) {
                    lastKnownStreet = lockedStreet
                    publishFreeDriveLocationInfo(nowMs)
                }
                wasAboveResidentialSpeedThreshold = speedMph >= RESIDENTIAL_REFRESH_SPEED_THRESHOLD_MPH
                return
            }
        }
        val navStateForTurn = RadarAppState.activeNavigationState.value
        val isLockedFavOrGarageNow = !favoriteStreetLockState.lockedStreet.isNullOrBlank() ||
            !favoriteStreetLockState.lockedFavoriteId.isNullOrBlank() ||
            !garageLockedRoadName.isNullOrBlank() ||
            (activeLossState.isMutedForGpsLoss &&
                speedMph.isFinite() &&
                speedMph <= GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH)
        val destDistMetersForSnap = resolveDistanceToActiveOrRecentDestinationMeters(location)
        val nearDestinationHoldForSnap = destDistMetersForSnap != null &&
            destDistMetersForSnap.isFinite() &&
            destDistMetersForSnap >= 0.0 &&
            destDistMetersForSnap <= ARRIVAL_NUMBERED_STREET_HOLD_RADIUS_METERS
        val nearArrivalHoldForSnap = !navStateForTurn.isActive && nearDestinationHoldForSnap
        seedGeocodeAnchorFromProviderIfMissing()
        val preSnapAnchor = freeDriveGeocodeAnchorTracker.currentAnchor()
            ?: speedLimitProvider.currentGeocodeOriginAnchor()
        val freeDriveOriginEval = evaluateFreeDriveOriginAnchoredRoadHold(
            tracker = freeDriveGeocodeAnchorTracker,
            lastKnownStreet = lastKnownStreet,
            currentRoadName = RadarAppState.currentRoadName.value,
            currentLat = location.latitude,
            currentLon = location.longitude,
            speedMph = speedMph,
            isActiveNavigation = navStateForTurn.isActive,
            isLockedFavoriteOrGarage = isLockedFavOrGarageNow,
            isNearDestinationArrivalHold = nearArrivalHoldForSnap
        )
        val anchorInvalidatedForSnap = freeDriveOriginEval.isOriginInvalidated ||
            freeDriveGeocodeAnchorTracker.isCurrentAnchorInvalidatedAt(
                location.latitude,
                location.longitude
            )
        if (freeDriveOriginEval.isOriginInvalidated) {
            if (freeDriveOriginEval.shouldResetStreetHoldState) {
                resetStreetSwitchHoldState(nextCommittedBearingDeg = null)
            }
            if (lastKnownStreet != freeDriveOriginEval.updatedLastKnownStreet) {
                lastKnownStreet = freeDriveOriginEval.updatedLastKnownStreet
                lastActiveSnappedStreetKey = AddressDisplayFormatter.normalizeStreetNameForComparison(lastKnownStreet)
            }
            if (RadarAppState.currentRoadName.value != freeDriveOriginEval.updatedCurrentRoadName) {
                RadarAppState.updateCurrentRoadName(freeDriveOriginEval.updatedCurrentRoadName)
                publishFreeDriveLocationInfo(nowMs)
            }
        }
        effectiveSnappedStreet = effectiveSnappedStreet?.let { rawSnap ->
            val anchoredOrSnap = if (!navStateForTurn.isActive &&
                !isLockedFavOrGarageNow &&
                !nearArrivalHoldForSnap &&
                preSnapAnchor != null
            ) {
                AddressDisplayFormatter.resolveOriginAnchoredFreeDriveAddress(
                    rawAddress = rawSnap,
                    originLat = preSnapAnchor.originLat,
                    originLon = preSnapAnchor.originLon,
                    currentLat = location.latitude,
                    currentLon = location.longitude,
                    returnNullOnInvalidation = freeDriveOriginEval.shouldForceFreshLookupOnStop
                )
            } else if (freeDriveOriginEval.shouldForceFreshLookupOnStop) {
                null
            } else {
                rawSnap
            }
            anchoredOrSnap?.let { candidateSnap ->
                AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                    rawRoad = candidateSnap,
                    speedMph = speedMph,
                    isActiveNavigation = navStateForTurn.isActive,
                    isLockedFavoriteOrGarage = isLockedFavOrGarageNow,
                    originLat = preSnapAnchor?.originLat,
                    originLon = preSnapAnchor?.originLon,
                    currentLat = location.latitude,
                    currentLon = location.longitude,
                    isNearDestinationArrivalHold = nearDestinationHoldForSnap
                ).ifBlank { candidateSnap }
            }
        }
        val allowNumberedHoldForSnap = isLockedFavOrGarageNow ||
            nearDestinationHoldForSnap ||
            (!anchorInvalidatedForSnap &&
                (navStateForTurn.isActive ||
                    !speedMph.isFinite() ||
                    speedMph <= AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH))
        val activeStreetKey = AddressDisplayFormatter.normalizeStreetNameForComparison(effectiveSnappedStreet)
        val rawStreetChanged = activeStreetKey.isNotEmpty() && activeStreetKey != lastActiveSnappedStreetKey
        val needsFreeDriveHouseNumberStrip = !allowNumberedHoldForSnap &&
            !effectiveSnappedStreet.isNullOrBlank() &&
            !AddressDisplayFormatter.hasLeadingHouseNumber(effectiveSnappedStreet) &&
            (AddressDisplayFormatter.hasLeadingHouseNumber(lastKnownStreet) ||
                AddressDisplayFormatter.hasLeadingHouseNumber(RadarAppState.currentRoadName.value))
        var committedStreetChanged = false

        val liveBearingNow = resolveBearingForStreetDebounce(location)
        val committedBearingBeforeTurnCheck = committedStreetBearingDeg
        val activeStepIndexForTurn = if (navStateForTurn.isActive && navStateForTurn.activeStepIndex >= 0) {
            navStateForTurn.activeStepIndex
        } else {
            null
        }
        val activeStepAdvancedForTurn = navStateForTurn.isActive &&
            activeStepIndexForTurn != null &&
            lastDebouncedActiveStepIndex != null &&
            activeStepIndexForTurn != lastDebouncedActiveStepIndex
        val turnHeadingExceeded = liveBearingNow != null &&
            committedBearingBeforeTurnCheck != null &&
            angularDeltaDeg(liveBearingNow, committedBearingBeforeTurnCheck) >= AddressDisplayFormatter.CROSS_STREET_TURN_BYPASS_MIN_DEG
        val snapRegimeUnstick = SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick(
            isActiveNavigation = navStateForTurn.isActive,
            hasLockedStreet = isLockedFavOrGarageNow,
            previousLimitMph = null,
            candidateLimitMph = null,
            vehicleHeadingDeg = liveBearingNow,
            committedRoadHeadingDeg = committedBearingBeforeTurnCheck,
            previousRoadName = lastKnownStreet.ifBlank { RadarAppState.currentRoadName.value },
            candidateRoadName = effectiveSnappedStreet,
            currentSpeedMph = speedMph
        )
        if (!navStateForTurn.isActive) {
            lastDebouncedActiveStepIndex = null
        } else if (activeStepIndexForTurn != null && lastDebouncedActiveStepIndex == null) {
            lastDebouncedActiveStepIndex = activeStepIndexForTurn
        }

        val forceImmediateSnapCommit = activeStepAdvancedForTurn ||
            snapRegimeUnstick ||
            freeDriveOriginEval.isOriginInvalidated
        if ((rawStreetChanged || needsFreeDriveHouseNumberStrip || forceImmediateSnapCommit) &&
            !effectiveSnappedStreet.isNullOrBlank()
        ) {
            val debouncedStreet = applyStreetCandidateWithDrivewayDebounce(
                candidateStreet = effectiveSnappedStreet,
                location = location,
                speedMph = speedMph,
                nowMs = nowMs,
                routeStartLegStreet = routeStartLegStreet,
                forceImmediateRegimeCommit = forceImmediateSnapCommit
            )
            val switchCommitted = debouncedStreet.isNotBlank() &&
                AddressDisplayFormatter.doStreetNamesMatch(debouncedStreet, effectiveSnappedStreet)
            if (switchCommitted) {
                lastActiveSnappedStreetKey = activeStreetKey
                committedStreetChanged = rawStreetChanged
                liveBearingNow?.let { committedStreetBearingDeg = it }
                val sameAsLastKnown = lastKnownStreet.isNotBlank() &&
                    AddressDisplayFormatter.doStreetNamesMatch(lastKnownStreet, debouncedStreet)
                val preserveNumberedLastKnown = allowNumberedHoldForSnap &&
                    sameAsLastKnown &&
                    AddressDisplayFormatter.hasLeadingHouseNumber(lastKnownStreet) &&
                    !AddressDisplayFormatter.hasLeadingHouseNumber(debouncedStreet)
                val candidateToPublish = if (preserveNumberedLastKnown) lastKnownStreet else debouncedStreet
                val isActiveNavHighwayStepNow = resolveIsActiveNavHighwayLeg(navStateForTurn, liveBearingNow)
                val staleGarageForPublish = if (shouldClearGarageLock) {
                    prevLockedStreet ?: garageLockedSnapshot
                } else {
                    garageLockedRoadName?.takeIf { it.isNotBlank() }
                }
                if (shouldPublishCurrentRoadNameUpdate(
                        currentPublishedRoad = RadarAppState.currentRoadName.value,
                        candidateRoad = candidateToPublish,
                        isActiveNav = navStateForTurn.isActive,
                        isActiveNavHighwayStep = isActiveNavHighwayStepNow,
                        staleGarageStreet = staleGarageForPublish
                    )
                ) {
                    if (RadarAppState.currentRoadName.value != candidateToPublish) {
                        RadarAppState.updateCurrentRoadName(candidateToPublish)
                    }
                }
                if (!sameAsLastKnown || (!preserveNumberedLastKnown && lastKnownStreet != debouncedStreet)) {
                    // Immediately evict stale house-number pin once street switch or Free-Drive >5 mph strip commits
                    lastKnownStreet = debouncedStreet
                    publishFreeDriveLocationInfo(nowMs)
                }
                if (!isLockedFavOrGarageNow &&
                    !nearDestinationHoldForSnap &&
                    freeDriveGeocodeAnchorTracker.currentAnchor() == null &&
                    !freeDriveGeocodeAnchorTracker.isPendingFreshLookupOnStop() &&
                    AddressDisplayFormatter.hasLeadingHouseNumber(candidateToPublish)
                ) {
                    val providerAnchor = speedLimitProvider.currentGeocodeOriginAnchor()
                    freeDriveGeocodeAnchorTracker.recordAnchor(
                        address = candidateToPublish,
                        originLat = providerAnchor?.originLat ?: location.latitude,
                        originLon = providerAnchor?.originLon ?: location.longitude,
                        nowMs = providerAnchor?.recordedAtMs?.takeIf { it > 0L } ?: nowMs
                    )
                }
            }
        } else if (!rawStreetChanged &&
            lastKnownStreet.isNotBlank() &&
            speedMph >= AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH &&
            !turnHeadingExceeded
        ) {
            liveBearingNow?.let { committedStreetBearingDeg = it }
        }

        val forceStopLookupAfterOriginInvalidation = !navStateForTurn.isActive &&
            !isLockedFavOrGarageNow &&
            !nearArrivalHoldForSnap &&
            freeDriveOriginEval.shouldForceFreshLookupOnStop &&
            freeDriveGeocodeAnchorTracker.consumePendingStopLookup()
        if (forceStopLookupAfterOriginInvalidation) {
            lastResidentialGeocodeAtMs = 0L
            lastResidentialGeocodeLocation = null
            speedLimitProvider.resetQueryThrottleOnStreetUnlock()
            pollingCoordinator.refreshSpeedLimitIfNeeded(location, 1)
        }

        var turnTriggeredStreetChange = false
        val turnGeocodeCooldownElapsed = lastTurnGeocodeResetAtMs == 0L ||
            (nowMs - lastTurnGeocodeResetAtMs) >= RESIDENTIAL_STREET_CHANGE_MIN_INTERVAL_MS
        if (speedMph.isFinite() &&
            speedMph >= AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH &&
            (turnHeadingExceeded || activeStepAdvancedForTurn) &&
            turnGeocodeCooldownElapsed
        ) {
            lastTurnGeocodeResetAtMs = nowMs
            speedLimitProvider.resetQueryThrottleOnStreetUnlock()
            pollingCoordinator.refreshSpeedLimitIfNeeded(location, 1)
            if (speedMph < RESIDENTIAL_TOMTOM_FALLBACK_MAX_SPEED_MPH) {
                turnTriggeredStreetChange = true
            }
        }

        val speedDroppedBelow25 = wasAboveResidentialSpeedThreshold &&
            speedMph < RESIDENTIAL_REFRESH_SPEED_THRESHOLD_MPH
        wasAboveResidentialSpeedThreshold = speedMph >= RESIDENTIAL_REFRESH_SPEED_THRESHOLD_MPH

        val activeStreetForGeocode = if (rawStreetChanged && !committedStreetChanged && lastKnownStreet.isNotBlank()) {
            AddressDisplayFormatter.stripHouseNumber(lastKnownStreet).ifBlank { effectiveSnappedStreet }
        } else {
            effectiveSnappedStreet
        }
        maybeRefreshResidentialHouseNumber(
            location = location,
            speedMph = speedMph,
            activeSnappedStreet = activeStreetForGeocode,
            streetChanged = committedStreetChanged || turnTriggeredStreetChange,
            speedDroppedBelow25 = speedDroppedBelow25,
            nowMs = nowMs,
            forceFreshStopLookup = forceStopLookupAfterOriginInvalidation
        )
    }

    private fun maybeRefreshResidentialHouseNumber(
        location: Location,
        speedMph: Double,
        activeSnappedStreet: String?,
        streetChanged: Boolean,
        speedDroppedBelow25: Boolean,
        nowMs: Long,
        forceFreshStopLookup: Boolean = false
    ) {
        val elapsedMs = if (lastResidentialGeocodeAtMs > 0L) {
            (nowMs - lastResidentialGeocodeAtMs).coerceAtLeast(0L)
        } else {
            Long.MAX_VALUE
        }
        val movedMeters = lastResidentialGeocodeLocation?.distanceTo(location) ?: Float.MAX_VALUE
        val hasHouseNumOnCurrentStreet = !forceFreshStopLookup &&
            lastKnownStreet.isNotBlank() &&
            AddressDisplayFormatter.hasLeadingHouseNumber(lastKnownStreet) &&
            (activeSnappedStreet.isNullOrBlank() ||
                AddressDisplayFormatter.doStreetNamesMatch(lastKnownStreet, activeSnappedStreet))

        val triggerByStreetChange = streetChanged && elapsedMs >= RESIDENTIAL_STREET_CHANGE_MIN_INTERVAL_MS
        val triggerBySpeedDrop = speedDroppedBelow25 && elapsedMs >= RESIDENTIAL_GEOCODE_MIN_INTERVAL_MS
        val triggerByLowSpeedCadence = speedMph < RESIDENTIAL_REFRESH_SPEED_THRESHOLD_MPH && (
            lastResidentialGeocodeLocation == null ||
                movedMeters >= RESIDENTIAL_GEOCODE_MIN_DISPLACEMENT_METERS ||
                (elapsedMs >= RESIDENTIAL_GEOCODE_MIN_INTERVAL_MS &&
                    (!hasHouseNumOnCurrentStreet || movedMeters >= RESIDENTIAL_GEOCODE_STATIONARY_MOVE_METERS))
            )

        if (!forceFreshStopLookup && !triggerByStreetChange && !triggerBySpeedDrop && !triggerByLowSpeedCadence) return
        if (residentialGeocodeJob?.isActive == true) {
            if (!streetChanged && !forceFreshStopLookup) return
            residentialGeocodeJob?.cancel()
        }

        lastResidentialGeocodeAtMs = nowMs
        lastResidentialGeocodeLocation = Location(location)
        val snapshotLoc = Location(location)
        val geocodeOriginLat = snapshotLoc.latitude
        val geocodeOriginLon = snapshotLoc.longitude
        val isActiveNavAtLaunch = RadarAppState.activeNavigationState.value.isActive
        val expectedStreet = if (isActiveNavAtLaunch) activeSnappedStreet else null
        val expectedStreetKey = AddressDisplayFormatter.normalizeStreetNameForComparison(expectedStreet)

        residentialGeocodeJob = serviceScope.launch {
            val geocoderResult = queryAndroidGeocoderCandidate(snapshotLoc, expectedStreet)
            val geocoderStreet = geocoderResult?.let { cand ->
                AddressDisplayFormatter.formatStreetAddressHouseNumberFirst(
                    streetNumber = cand.subThoroughfare,
                    streetName = cand.thoroughfare
                )
            }
            val crossCheckedGeocoderStreet = if (isActiveNavAtLaunch) {
                AddressDisplayFormatter.crossCheckReverseGeocodedStreet(
                    candidateAddress = geocoderStreet,
                    activeSnappedStreet = expectedStreet
                )
            } else {
                geocoderStreet?.takeIf { it.isNotBlank() }
            }

            var resolvedStreet = crossCheckedGeocoderStreet
            var resolvedCity = if (crossCheckedGeocoderStreet != null) geocoderResult?.city else null
            var resolvedState = if (crossCheckedGeocoderStreet != null) geocoderResult?.state else null

            val geocoderProvidedHouseNumber = !geocoderResult?.subThoroughfare.isNullOrBlank() &&
                !crossCheckedGeocoderStreet.isNullOrBlank()
            val navSnapshotForHighway = RadarAppState.activeNavigationState.value
            val isActiveNavHighwayStep = resolveIsActiveNavHighwayLeg(navSnapshotForHighway)
            val isHighwayContext = shouldBlockResidentialFallbackOnMotorway(
                isActiveNav = isActiveNavAtLaunch,
                isActiveNavHighwayStep = isActiveNavHighwayStep,
                expectedStreet = expectedStreet,
                geocoderThoroughfare = geocoderResult?.thoroughfare,
                roadUseTags = RadarAppState.currentRoadUseTags.value
            )
            if (isActiveNavAtLaunch &&
                isActiveNavHighwayStep &&
                !resolvedStreet.isNullOrBlank() &&
                !LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                    roadName = resolvedStreet,
                    roadUseTags = emptyList()
                )
            ) {
                resolvedStreet = null
            }

            if (!geocoderProvidedHouseNumber &&
                !isHighwayContext &&
                speedMph < RESIDENTIAL_TOMTOM_FALLBACK_MAX_SPEED_MPH &&
                MapsConfig.sanitizeApiKey(MapsConfig.tomTomApiKey()) != null
            ) {
                val tomTomFallback = speedLimitProvider.fetchResidentialAddressFallback(
                    location = snapshotLoc,
                    currentSpeedMph = speedMph,
                    nowMs = nowMs,
                    forceOnStreetChange = streetChanged || forceFreshStopLookup
                )
                if (tomTomFallback != null) {
                    val tomTomStreetRaw = sanitizeStreetCandidateAgainstBareLocality(
                        candidateStreet = tomTomFallback.formattedAddress?.takeIf { it.isNotBlank() }
                            ?: tomTomFallback.roadName?.takeIf { it.isNotBlank() },
                        knownCity = tomTomFallback.city ?: lastKnownCity,
                        lockedOrGarageStreet = null
                    )
                    val crossCheckedTomTom = if (isActiveNavAtLaunch) {
                        AddressDisplayFormatter.crossCheckReverseGeocodedStreet(
                            candidateAddress = tomTomStreetRaw,
                            activeSnappedStreet = expectedStreet
                        )
                    } else {
                        tomTomStreetRaw?.takeIf { it.isNotBlank() }
                    }
                    if (!crossCheckedTomTom.isNullOrBlank()) {
                        val tomTomHasNumber = !tomTomFallback.streetNumber.isNullOrBlank() ||
                            AddressDisplayFormatter.hasLeadingHouseNumber(crossCheckedTomTom)
                        if (tomTomHasNumber || resolvedStreet.isNullOrBlank()) {
                            resolvedStreet = crossCheckedTomTom
                            if (!tomTomFallback.city.isNullOrBlank()) resolvedCity = tomTomFallback.city
                            if (!tomTomFallback.state.isNullOrBlank()) resolvedState = tomTomFallback.state
                        }
                    }
                }
            }

            if (isSimulationIsolationActive()) return@launch
            if (!favoriteStreetLockState.lockedStreet.isNullOrBlank()) return@launch
            val finalStreet = resolvedStreet?.takeIf { it.isNotBlank() } ?: return@launch

            // Re-validate against the live active/snapped street after async I/O ONLY during Active Nav;
            // in Free Drive validate >75.0 m origin displacement and commit via applyStreetCandidateWithDrivewayDebounce.
            val isActiveNavNow = RadarAppState.activeNavigationState.value.isActive
            val verifiedAgainstLiveStreet = if (isActiveNavNow) {
                val latestSnappedStreet = resolveActiveSnappedStreetName()
                val latestSnappedKey = AddressDisplayFormatter.normalizeStreetNameForComparison(latestSnappedStreet)
                if (expectedStreetKey.isNotEmpty() &&
                    latestSnappedKey.isNotEmpty() &&
                    latestSnappedKey != expectedStreetKey
                ) {
                    return@launch
                }
                AddressDisplayFormatter.crossCheckReverseGeocodedStreet(
                    candidateAddress = finalStreet,
                    activeSnappedStreet = latestSnappedStreet
                ) ?: return@launch
            } else {
                finalStreet
            }

            val completionNowMs = System.currentTimeMillis()
            val latestLoc = RadarAppState.currentLocation.value ?: snapshotLoc
            val latestSpeedMph = RadarAppState.currentSpeedMph.value
            val routeStartLegStreet = resolveRouteStartLegStreet(latestLoc)
            val activeLossAtCompletion = RadarAppState.gpsLossMuteState.value
            val isLockedFavOrGarageAtCompletion = !favoriteStreetLockState.lockedStreet.isNullOrBlank() ||
                !favoriteStreetLockState.lockedFavoriteId.isNullOrBlank() ||
                !garageLockedRoadName.isNullOrBlank() ||
                (activeLossAtCompletion.isMutedForGpsLoss &&
                    latestSpeedMph.isFinite() &&
                    latestSpeedMph <= GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH)
            val destDistAtCompletion = resolveDistanceToActiveOrRecentDestinationMeters(latestLoc)
            val nearDestinationHoldAtCompletion = destDistAtCompletion != null &&
                destDistAtCompletion.isFinite() &&
                destDistAtCompletion in 0.0..ARRIVAL_NUMBERED_STREET_HOLD_RADIUS_METERS
            val nearArrivalHoldAtCompletion = !isActiveNavNow && nearDestinationHoldAtCompletion
            val originInvalidatedSinceQuery = !isLockedFavOrGarageAtCompletion &&
                !nearDestinationHoldAtCompletion &&
                AddressDisplayFormatter.isFreeDriveReverseGeocodeInvalidated(
                    originLat = geocodeOriginLat,
                    originLon = geocodeOriginLon,
                    currentLat = latestLoc.latitude,
                    currentLon = latestLoc.longitude
                )
            val originCheckedCandidate = if (!isActiveNavNow &&
                !isLockedFavOrGarageAtCompletion &&
                !nearArrivalHoldAtCompletion
            ) {
                AddressDisplayFormatter.resolveOriginAnchoredFreeDriveAddress(
                    rawAddress = verifiedAgainstLiveStreet,
                    originLat = geocodeOriginLat,
                    originLon = geocodeOriginLon,
                    currentLat = latestLoc.latitude,
                    currentLon = latestLoc.longitude,
                    returnNullOnInvalidation = !latestSpeedMph.isFinite() ||
                        latestSpeedMph <= AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH
                )
            } else {
                verifiedAgainstLiveStreet
            }
            if (originCheckedCandidate.isNullOrBlank()) {
                return@launch
            }
            val normalizedGeocodeCandidate = AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = originCheckedCandidate,
                speedMph = latestSpeedMph,
                isActiveNavigation = isActiveNavNow,
                isLockedFavoriteOrGarage = isLockedFavOrGarageAtCompletion,
                originLat = geocodeOriginLat,
                originLon = geocodeOriginLon,
                currentLat = latestLoc.latitude,
                currentLon = latestLoc.longitude,
                isNearDestinationArrivalHold = nearDestinationHoldAtCompletion
            ).ifBlank { originCheckedCandidate }
            val debouncedStreet = applyStreetCandidateWithDrivewayDebounce(
                candidateStreet = normalizedGeocodeCandidate,
                location = latestLoc,
                speedMph = latestSpeedMph,
                nowMs = completionNowMs,
                routeStartLegStreet = routeStartLegStreet,
                countParallelCandidateTick = true,
                forceImmediateRegimeCommit = forceFreshStopLookup
            )
            if (debouncedStreet.isBlank() ||
                isBareLocalityOrCityName(debouncedStreet, resolvedCity ?: lastKnownCity)
            ) {
                return@launch
            }
            val currentNavAfterGeocode = RadarAppState.activeNavigationState.value
            val destDistAfterGeocode = resolveDistanceToActiveOrRecentDestinationMeters(latestLoc)
            val nearDestinationHoldAfterGeocode = destDistAfterGeocode != null &&
                destDistAfterGeocode.isFinite() &&
                destDistAfterGeocode >= 0.0 &&
                destDistAfterGeocode <= ARRIVAL_NUMBERED_STREET_HOLD_RADIUS_METERS
            val anchorInvalidatedAfterGeocode = originInvalidatedSinceQuery ||
                freeDriveGeocodeAnchorTracker.isCurrentAnchorInvalidatedAt(
                    latestLoc.latitude,
                    latestLoc.longitude
                )
            val allowNumberedHoldAfterGeocode = isLockedFavOrGarageAtCompletion ||
                nearDestinationHoldAfterGeocode ||
                (!anchorInvalidatedAfterGeocode &&
                    !forceFreshStopLookup &&
                    (currentNavAfterGeocode.isActive ||
                        !latestSpeedMph.isFinite() ||
                        latestSpeedMph <= AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH))
            val sameAsPinned = AddressDisplayFormatter.doStreetNamesMatch(lastKnownStreet, debouncedStreet)
            val preserveExistingHouseNum = allowNumberedHoldAfterGeocode &&
                sameAsPinned &&
                AddressDisplayFormatter.hasLeadingHouseNumber(lastKnownStreet) &&
                !AddressDisplayFormatter.hasLeadingHouseNumber(debouncedStreet)
            if (!preserveExistingHouseNum) {
                lastKnownStreet = debouncedStreet
            }
            val effectiveRoadName = if (preserveExistingHouseNum) lastKnownStreet else debouncedStreet
            val latestIsHighwayStep = resolveIsActiveNavHighwayLeg(currentNavAfterGeocode)
            val staleGarageNow = garageLockedRoadName?.takeIf {
                it.isNotBlank() && favoriteStreetLockState.lockedStreet.isNullOrBlank()
            }
            if (shouldPublishCurrentRoadNameUpdate(
                    currentPublishedRoad = RadarAppState.currentRoadName.value,
                    candidateRoad = effectiveRoadName,
                    isActiveNav = currentNavAfterGeocode.isActive,
                    isActiveNavHighwayStep = latestIsHighwayStep,
                    staleGarageStreet = staleGarageNow
                )
            ) {
                if (RadarAppState.currentRoadName.value != effectiveRoadName) {
                    RadarAppState.updateCurrentRoadName(effectiveRoadName)
                }
            }
            if (AddressDisplayFormatter.doStreetNamesMatch(debouncedStreet, verifiedAgainstLiveStreet)) {
                val committedKey = AddressDisplayFormatter.normalizeStreetNameForComparison(debouncedStreet)
                if (committedKey.isNotEmpty()) {
                    lastActiveSnappedStreetKey = committedKey
                }
                if (!resolvedCity.isNullOrBlank()) lastKnownCity = resolvedCity
                if (!resolvedState.isNullOrBlank()) lastKnownState = resolvedState
                if (!isLockedFavOrGarageAtCompletion && !originInvalidatedSinceQuery) {
                    freeDriveGeocodeAnchorTracker.consumePendingStopLookup()
                    freeDriveGeocodeAnchorTracker.recordAnchor(
                        address = effectiveRoadName,
                        originLat = geocodeOriginLat,
                        originLon = geocodeOriginLon,
                        nowMs = completionNowMs
                    )
                }
            }
            publishFreeDriveLocationInfo(completionNowMs)
        }
    }

    private suspend fun queryAndroidGeocoderCandidate(
        location: Location,
        expectedStreet: String?
    ): GeocoderStreetCandidate? = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext null
        val addresses = runCatching {
            val geocoder = Geocoder(applicationContext, Locale.getDefault())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                withTimeoutOrNull(ANDROID_GEOCODER_TIMEOUT_MS) {
                    suspendCancellableCoroutine<List<Address>> { cont ->
                        geocoder.getFromLocation(
                            location.latitude,
                            location.longitude,
                            3,
                            object : Geocoder.GeocodeListener {
                                override fun onGeocode(results: MutableList<Address>) {
                                    if (cont.isActive) cont.resume(results)
                                }

                                override fun onError(errorMessage: String?) {
                                    if (cont.isActive) cont.resume(emptyList())
                                }
                            }
                        )
                    }
                }.orEmpty()
            } else {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(location.latitude, location.longitude, 3).orEmpty()
            }
        }.getOrDefault(emptyList())

        if (addresses.isEmpty()) return@withContext null

        val parsed = addresses.mapNotNull { addr ->
            val street = addr.thoroughfare?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            GeocoderStreetCandidate(
                subThoroughfare = addr.subThoroughfare?.trim()?.takeIf { it.isNotEmpty() },
                thoroughfare = street,
                city = addr.locality?.trim()?.takeIf { it.isNotEmpty() }
                    ?: addr.subLocality?.trim()?.takeIf { it.isNotEmpty() },
                state = addr.adminArea?.trim()?.takeIf { it.isNotEmpty() }
            )
        }
        if (parsed.isEmpty()) return@withContext null

        if (!expectedStreet.isNullOrBlank()) {
            val matching = parsed.filter {
                AddressDisplayFormatter.doStreetNamesMatch(it.thoroughfare, expectedStreet)
            }
            if (matching.isNotEmpty()) {
                return@withContext matching.firstOrNull { !it.subThoroughfare.isNullOrBlank() }
                    ?: matching.first()
            }
            return@withContext null
        }

        parsed.firstOrNull { !it.subThoroughfare.isNullOrBlank() } ?: parsed.first()
    }

    private fun publishFreeDriveLocationInfo(nowMs: Long) {
        val activeLossState = RadarAppState.gpsLossMuteState.value
        val activeGarageStreet = if (activeLossState.isMutedForGpsLoss &&
            RadarAppState.currentSpeedMph.value <= GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH
        ) {
            extractFormattedGarageZoneStreet(activeLossState.matchedZoneLabel)
        } else {
            null
        }
        val lockedStreet = favoriteStreetLockState.lockedStreet?.takeIf { it.isNotBlank() }
            ?: activeGarageStreet
        val rawStreet = lockedStreet
            ?: lastKnownStreet.takeIf { it.isNotBlank() && !isBareLocalityOrCityName(it, lastKnownCity) }
            ?: RadarAppState.currentRoadName.value?.takeIf { it.isNotBlank() && !isBareLocalityOrCityName(it, lastKnownCity) }
            ?: RadarAppState.navStepPreview.value?.roadName?.takeIf { it.isNotBlank() && !isBareLocalityOrCityName(it, lastKnownCity) }
            ?: ""
        val street = AddressDisplayFormatter.stripLeadingBareStatePrefix(rawStreet).ifBlank { rawStreet }
        val allowColdStartBaroAltitude = deadReckoningEngine.isAnyColdStartDrActive() && hasAltitudeAccuracyLock
        val visibleAltitudeFeet = if ((deadReckoningEngine.isColdStartParkedPinActive() && !allowColdStartBaroAltitude) || !hasAltitudeAccuracyLock) {
            null
        } else {
            lastAltitudeFeet
        }
        RadarAppState.updateFreeDriveLocationInfo(
            FreeDriveLocationInfo(
                streetName = street,
                city = lastKnownCity,
                state = lastKnownState,
                altitudeFeet = visibleAltitudeFeet,
                updatedAtMs = nowMs
            )
        )
    }

    private fun feedPerformanceSample(speedMph: Double, nowMs: Long) {
        if (RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        if (performanceEngine.consumePendingResetIfMoving(speedMph, currentTripSessionId)) {
            RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
        }
        val useMetric = RadarAppState.settings.value.useMetricUnits
        val activeProfile = RadarAppState.activeVehicleProfile.value
        val (vehicleId, vehicleName) = if (!activeProfile.isStandaloneDefault) {
            com.example.state.PerformanceRunRecord.resolveTag(
                vehicleId = activeProfile.id,
                vehicleName = activeProfile.displayName
            )
        } else {
            com.example.state.PerformanceRunRecord.UNASSIGNED_VEHICLE_ID to
                com.example.state.PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME
        }
        val (newRecords, summary) = performanceEngine.onSpeedSample(
            speedMph = speedMph,
            timestampMs = nowMs,
            tripSessionId = currentTripSessionId,
            useMetricUnits = useMetric,
            vehicleId = vehicleId,
            vehicleName = vehicleName
        )
        RadarAppState.updatePerformanceSummary(summary)
        if (newRecords.isNotEmpty()) {
            val tripIdSnapshot = currentTripSessionId
            serviceScope.launch(Dispatchers.IO) {
                runCatching { settingsStore.saveLastPerformanceTripSessionId(tripIdSnapshot) }
                newRecords.forEach { rec ->
                    runCatching { radarDb.performanceRunDao().insertRun(PerformanceRunEntity.fromModel(rec)) }
                    val recMetric = when (rec.metricType.unitScope) {
                        com.example.state.PerformanceUnitScope.METRIC -> true
                        com.example.state.PerformanceUnitScope.IMPERIAL -> false
                        com.example.state.PerformanceUnitScope.BOTH -> useMetric
                    }
                    RadarAppState.appendLog(
                        "PERF",
                        "[${rec.vehicleName}] ${rec.metricType.label}: ${rec.formattedValue(recMetric)}"
                    )
                }
            }
        }
    }

    private fun clearPendingBreadcrumbQueue() {
        synchronized(pendingBreadcrumbLock) {
            pendingBreadcrumbQueue.clear()
        }
    }

    private fun evaluatePostArrivalBreadcrumbCutoff(speedMph: Double, nowMs: Long) {
        if (!breadcrumbRepository.isAwaitingArrivalCutoff()) return
        if (breadcrumbRepository.evaluateArrivalCutoff(speedMph, nowMs)) {
            arrivalBreadcrumbCutoffJob?.cancel()
            arrivalBreadcrumbCutoffJob = null
            breadcrumbTripSessionId = UUID.randomUUID().toString()
        }
    }

    private fun startArrivalBreadcrumbCutoffWatcher() {
        arrivalBreadcrumbCutoffJob?.cancel()
        arrivalBreadcrumbCutoffJob = serviceScope.launch {
            while (isActive && breadcrumbRepository.isAwaitingArrivalCutoff()) {
                delay(1_000L)
                val nowMs = System.currentTimeMillis()
                val speedMph = RadarAppState.currentSpeedMph.value
                if (breadcrumbRepository.evaluateArrivalCutoff(speedMph, nowMs)) {
                    breadcrumbTripSessionId = UUID.randomUUID().toString()
                    break
                }
            }
            arrivalBreadcrumbCutoffJob = null
        }
    }

    private fun recordBreadcrumbIfMoved(
        location: Location,
        speedMph: Double,
        nowMs: Long,
        isDeadReckoned: Boolean = false,
        allowDeadReckoningPose: Boolean = false
    ) {
        if (RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            clearPendingBreadcrumbQueue()
            return
        }
        // Suppress GPX / 7-day breadcrumb recording of bounced 0 mph drift during Cold-Start
        // Parked-Pin Mode, except intentional bounded NO_GPS_GARAGE_EXIT_DR poses.
        if (deadReckoningEngine.isColdStartParkedPinActive() && !allowDeadReckoningPose) {
            return
        }
        // Actively record in both Free Drive and Active Navigation whenever the 7-day breadcrumb toggle is enabled
        if (!RadarAppState.settings.value.showBreadcrumbs7Day) {
            clearPendingBreadcrumbQueue()
            return
        }
        // Gate persistent 7-day live GNSS breadcrumb recording strictly to <= 35.0m accuracy
        if (!isDeadReckoned && !allowDeadReckoningPose && !isAccurateEnoughForBreadcrumbRecording(location)) {
            return
        }
        val incomingFix = PendingBreadcrumbFix(
            location = Location(location),
            speedMph = speedMph,
            nowMs = nowMs,
            isDeadReckoned = isDeadReckoned,
            tripSessionId = breadcrumbTripSessionId,
            allowDeadReckoningPose = allowDeadReckoningPose
        )
        // Coalesce/queue updates while breadcrumbRefreshJob is busy instead of discarding fixes
        val shouldStartWorker = synchronized(pendingBreadcrumbLock) {
            val tail = pendingBreadcrumbQueue.lastOrNull()
            val isCloseDuplicate = tail != null &&
                tail.tripSessionId == incomingFix.tripSessionId &&
                tail.isDeadReckoned == incomingFix.isDeadReckoned &&
                tail.allowDeadReckoningPose == incomingFix.allowDeadReckoningPose &&
                AheadFilter.haversineMeters(
                    LatLngPoint(tail.location.latitude, tail.location.longitude),
                    LatLngPoint(incomingFix.location.latitude, incomingFix.location.longitude)
                ) < COALESCE_DUPLICATE_FIX_METERS
            if (isCloseDuplicate) {
                pendingBreadcrumbQueue[pendingBreadcrumbQueue.lastIndex] = incomingFix
            } else {
                if (pendingBreadcrumbQueue.size >= MAX_PENDING_BREADCRUMB_FIXES) {
                    // Coalesce oldest intermediate fix so latest trajectory points are never discarded
                    pendingBreadcrumbQueue.removeFirst()
                }
                pendingBreadcrumbQueue.addLast(incomingFix)
            }
            if (breadcrumbWorkerRunning) {
                false
            } else {
                breadcrumbWorkerRunning = true
                true
            }
        }
        if (!shouldStartWorker) return
        breadcrumbRefreshJob = serviceScope.launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    var anyRecorded = false
                    var lastProcessedNowMs = nowMs
                    while (isActive) {
                        val nextFix = synchronized(pendingBreadcrumbLock) {
                            if (pendingBreadcrumbQueue.isEmpty()) null
                            else pendingBreadcrumbQueue.removeFirst()
                        } ?: break
                        lastProcessedNowMs = nextFix.nowMs
                        val recorded = runCatching {
                            val activeRouteSnapshot = RadarAppState.routePoints.value
                            breadcrumbRepository.recordLocation(
                                location = nextFix.location,
                                speedMph = nextFix.speedMph,
                                tripSessionId = nextFix.tripSessionId,
                                nowMs = nextFix.nowMs,
                                isDeadReckoned = nextFix.isDeadReckoned,
                                activeRoutePoints = activeRouteSnapshot,
                                allowDeadReckoningPose = nextFix.allowDeadReckoningPose
                            )
                        }.onFailure { err ->
                            if (err is CancellationException) throw err
                        }.getOrDefault(false)
                        if (recorded) {
                            anyRecorded = true
                        }
                    }
                    if (anyRecorded) {
                        runCatching {
                            val (trail, count) = breadcrumbRepository.loadAggregated7DayTrailWithCount(lastProcessedNowMs)
                            RadarAppState.updateBreadcrumbs7Day(trail, count)
                        }.onFailure { err ->
                            if (err is CancellationException) throw err
                        }
                    }
                    val hasMoreQueued = synchronized(pendingBreadcrumbLock) {
                        if (pendingBreadcrumbQueue.isEmpty()) {
                            breadcrumbWorkerRunning = false
                            false
                        } else {
                            true
                        }
                    }
                    if (!hasMoreQueued) break
                }
            } finally {
                synchronized(pendingBreadcrumbLock) {
                    if (pendingBreadcrumbQueue.isEmpty() || !isActive) {
                        breadcrumbWorkerRunning = false
                    }
                }
            }
        }
    }

    private suspend fun resolveCameraDownloadCenter(activeLocation: Location?): ResolvedCameraCenter? {
        val currentFavorites = RadarAppState.favoriteDestinations.value.ifEmpty {
            runCatching {
                com.example.state.FavoriteDestinationsStore(this).favoriteDestinationsFlow.first()
            }.getOrDefault(emptyList())
        }
        return CameraLocationResolver.resolveDownloadCenter(
            currentLocation = activeLocation ?: RadarAppState.currentLocation.value,
            favorites = currentFavorites,
            settings = RadarAppState.settings.value
        )
    }

    private fun maybeRunWeeklyWifiCameraRefreshAsync(location: Location?, nowMs: Long) {
        if (cameraRefreshJob?.isActive == true) return
        val settings = RadarAppState.settings.value
        if (!settings.cameraWeeklyWifiAutoRefreshEnabled) return
        val dbStatus = RadarAppState.trafficCameraDbStatus.value
        val snapshotLoc = location?.let { Location(it) }
        val launchedJob = serviceScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                runCatching { OsmCameraSyncLogger.init(applicationContext) }
                val center = resolveCameraDownloadCenter(snapshotLoc) ?: return@launch
                val radiusMi = settings.clampedCameraDownloadRadiusMi
                val result = trafficCameraRepository.maybeRefreshWeeklyOnWifi(
                    context = applicationContext,
                    location = center.location,
                    radiusMiles = radiusMi,
                    weeklyWifiAutoRefreshEnabled = settings.cameraWeeklyWifiAutoRefreshEnabled,
                    lastUpdatedMs = dbStatus.lastUpdatedMs,
                    cachedCameraCount = cachedTrafficCameras.size.takeIf { it > 0 }
                        ?: RadarAppState.cachedTrafficCameraCount(),
                    nowMs = nowMs,
                    centerSourceLabel = center.sourceLabel,
                    replaceExisting = false
                ) ?: return@launch

                cachedTrafficCameras = result.cameras
                RadarAppState.updateTrafficCameras(result.cameras)
                if (result.success) {
                    settingsStore.saveTrafficCameraDbMetadata(
                        speedCameraCount = result.counts.speedCameraCount,
                        redLightCameraCount = result.counts.redLightCameraCount,
                        combinedCameraCount = result.counts.combinedCameraCount,
                        totalCameraCount = result.counts.totalCameraCount,
                        lastUpdatedMs = result.updatedAtMs,
                        lastMirrorLabel = result.mirrorLabel
                    )
                    RadarAppState.updateTrafficCameraRefreshState(
                        isRefreshing = false,
                        message = result.formatUserStatusMessage(
                            radiusMiles = radiusMi,
                            centerSourceLabel = center.sourceLabel,
                            isWeeklyAutoRefresh = true
                        ),
                        isError = false,
                        mirrorLabel = result.mirrorLabel
                    )
                    RadarAppState.appendLog(
                        "CAMERAS",
                        "Weekly Wi-Fi OSM refresh complete (${result.formatTechnicalAttemptsSummary()}): SC=${result.counts.speedCameraCount} RLC=${result.counts.redLightCameraCount} " +
                            "Combo=${result.counts.combinedCameraCount} Total=${result.counts.totalCameraCount} (${radiusMi} mi via ${center.sourceLabel})"
                    )
                } else {
                    RadarAppState.appendLog(
                        "CAMERAS",
                        "Weekly Wi-Fi OSM refresh deferred (${result.formatTechnicalAttemptsSummary()}) — keeping ${result.counts.totalCameraCount} cached camera(s)",
                        isWarning = true
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal background refresh error; preserve existing camera cache.
            } finally {
                if (cameraRefreshJob === coroutineContext[Job]) {
                    cameraRefreshJob = null
                }
            }
        }
        cameraRefreshJob = launchedJob
        launchedJob.start()
    }

    private fun refreshRegionalCamerasNowAsync() {
        cameraRefreshJob?.cancel()
        val initialLabel = if (
            OverpassCameraClient.normalizeCustomEndpointUrl(
                RadarAppState.settings.value.overpassEndpointUrl
            ) != null
        ) {
            OverpassCameraClient.CUSTOM_LABEL
        } else {
            OverpassCameraClient.PRIMARY_LABEL
        }
        RadarAppState.updateTrafficCameraRefreshState(
            isRefreshing = true,
            message = OverpassCameraClient.formatLiveProgressMessage(
                label = initialLabel,
                isFallback = false
            )
        )
        val launchedJob = serviceScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                runCatching { OsmCameraSyncLogger.init(applicationContext) }
                val center = resolveCameraDownloadCenter(RadarAppState.currentLocation.value)
                if (center == null) {
                    RadarAppState.updateTrafficCameraRefreshState(
                        isRefreshing = false,
                        message = "GPS fix or saved Home address required to download cameras.",
                        isError = true
                    )
                    RadarAppState.appendLog(
                        "CAMERAS",
                        "GPS fix or saved Home address required to refresh regional Overpass cameras",
                        isWarning = true
                    )
                    return@launch
                }
                val settings = RadarAppState.settings.value
                val radiusMi = settings.clampedCameraDownloadRadiusMi
                val nowMs = System.currentTimeMillis()
                val result = trafficCameraRepository.refreshRegionalCamerasNow(
                    location = center.location,
                    radiusMiles = radiusMi,
                    nowMs = nowMs,
                    centerSourceLabel = center.sourceLabel,
                    isWeeklyAutoRefresh = false,
                    logContext = applicationContext,
                    replaceExisting = false,
                    onMirrorAttempt = { label, isFallback ->
                        RadarAppState.updateTrafficCameraRefreshState(
                            isRefreshing = true,
                            message = OverpassCameraClient.formatLiveProgressMessage(
                                label = label,
                                isFallback = isFallback
                            )
                        )
                    }
                )
                cachedTrafficCameras = result.cameras
                RadarAppState.updateTrafficCameras(result.cameras)
                if (result.success) {
                    settingsStore.saveTrafficCameraDbMetadata(
                        speedCameraCount = result.counts.speedCameraCount,
                        redLightCameraCount = result.counts.redLightCameraCount,
                        combinedCameraCount = result.counts.combinedCameraCount,
                        totalCameraCount = result.counts.totalCameraCount,
                        lastUpdatedMs = result.updatedAtMs,
                        lastMirrorLabel = result.mirrorLabel
                    )
                    RadarAppState.updateTrafficCameraRefreshState(
                        isRefreshing = false,
                        message = result.formatUserStatusMessage(
                            radiusMiles = radiusMi,
                            centerSourceLabel = center.sourceLabel
                        ),
                        isError = false,
                        mirrorLabel = result.mirrorLabel,
                        clearFailureSummary = true
                    )
                    RadarAppState.appendLog(
                        "CAMERAS",
                        "Regional OSM refresh complete (${result.formatTechnicalAttemptsSummary()}): SC=${result.counts.speedCameraCount} RLC=${result.counts.redLightCameraCount} " +
                            "Combo=${result.counts.combinedCameraCount} Total=${result.counts.totalCameraCount} (${radiusMi} mi via ${center.sourceLabel})"
                    )
                } else {
                    RadarAppState.updateTrafficCameraRefreshState(
                        isRefreshing = false,
                        message = result.formatUserStatusMessage(
                            radiusMiles = radiusMi,
                            centerSourceLabel = center.sourceLabel
                        ),
                        isError = true,
                        failureSummary = result.formatPerAttemptFailureSummary()
                    )
                    RadarAppState.appendLog(
                        "CAMERAS",
                        "Regional Overpass refresh failed (${result.formatTechnicalAttemptsSummary()}) — keeping ${result.counts.totalCameraCount} cached camera(s)",
                        isWarning = true
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val safeErr = ApiKeyVault.redactSecrets(err.localizedMessage ?: "Error")
                OsmCameraSyncLogger.logSyncFailure(
                    context = applicationContext,
                    cachedCount = cachedTrafficCameras.size,
                    failureSummary = safeErr
                )
                RadarAppState.updateTrafficCameraRefreshState(
                    isRefreshing = false,
                    message = "Primary and Fallback servers failed — existing cache preserved.",
                    isError = true,
                    failureSummary = safeErr
                )
                RadarAppState.appendLog(
                    "CAMERAS",
                    "Regional Overpass refresh failed ($safeErr) — keeping cached cameras",
                    isWarning = true
                )
            } finally {
                val ownsJob = cameraRefreshJob === coroutineContext[Job]
                if (ownsJob) {
                    cameraRefreshJob = null
                }
                if ((ownsJob || cameraRefreshJob == null) &&
                    RadarAppState.trafficCameraDbStatus.value.isRefreshing
                ) {
                    RadarAppState.updateTrafficCameraRefreshState(isRefreshing = false)
                }
            }
        }
        cameraRefreshJob = launchedJob
        launchedJob.start()
    }

    private suspend fun cleanupOrphanedRlcLockoutsAt(lat: Double, lng: Double) {
        val mergedCameras = resolveMergedTrafficCamerasSnapshot()
        val removed = alertDbRepository.cleanupOrphanedRlcLockoutsForRoadControl(
            lat = lat,
            lng = lng,
            cameras = mergedCameras
        )
        if (removed > 0) {
            RadarAppState.appendLog(
                "LOCKOUT",
                "Cleaned up $removed orphaned RLC/MRCD lockout rule(s) after road-control change"
            )
        }
    }

    private fun roadControlDiskCacheFile(): File =
        File(filesDir, RoadControlLearningEngine.OSM_ROAD_CONTROLS_CACHE_FILENAME)

    private fun ignoredStopSignsFile(): File =
        File(filesDir, RoadControlLearningEngine.IGNORED_STOP_SIGNS_FILENAME)

    private fun demotedRlcPromotionsFile(): File =
        File(filesDir, RoadControlLearningEngine.DEMOTED_RLC_PROMOTIONS_FILENAME)

    internal fun resolveMergedTrafficCamerasSnapshot(
        nowMs: Long = System.currentTimeMillis()
    ): List<TrafficCamera> {
        val nextMemo = resolveMergedTrafficCamerasMemo(
            previousMemo = mergedTrafficCamerasMemo,
            cachedTrafficCamerasRef = cachedTrafficCameras,
            appStateTrafficCamerasRef = RadarAppState.trafficCameras.value,
            rawSabreAlertsRef = RadarAppState.rawSabreAlerts.value,
            detectorGpsPoisRef = RadarAppState.detectorGpsPois.value,
            promotedRlcCamerasRef = RadarAppState.promotedRlcCameras.value,
            nowMs = nowMs
        )
        if (nextMemo !== mergedTrafficCamerasMemo) {
            mergedTrafficCamerasMemo = nextMemo
        }
        return nextMemo.mergedSnapshot
    }

    private fun scheduleIdea01PromotedRlcRecompute() {
        if (isShuttingDown) return
        val nowMs = System.currentTimeMillis()
        val shouldStartNow = synchronized(idea01RecomputeLock) {
            if (shouldStartIdea01Recompute(
                    lastStartedAtMs = idea01RecomputeLastStartedAtMs,
                    nowMs = nowMs,
                    inFlight = idea01RecomputeInFlight,
                    minIntervalMs = IDEA01_RECOMPUTE_MIN_INTERVAL_MS
                )
            ) {
                idea01RecomputeInFlight = true
                idea01RecomputePendingTrailing = false
                idea01RecomputeLastStartedAtMs = nowMs
                idea01TrailingDelayJob?.cancel()
                idea01TrailingDelayJob = null
                true
            } else {
                if (idea01RecomputeInFlight) {
                    idea01RecomputePendingTrailing = true
                } else if (idea01TrailingDelayJob?.isActive != true) {
                    val elapsedMs = (nowMs - idea01RecomputeLastStartedAtMs).coerceAtLeast(0L)
                    val remainingMs = (IDEA01_RECOMPUTE_MIN_INTERVAL_MS - elapsedMs).coerceAtLeast(1L)
                    idea01TrailingDelayJob = serviceScope.launch(Dispatchers.Default) {
                        delay(remainingMs)
                        if (!isShuttingDown) {
                            scheduleIdea01PromotedRlcRecompute()
                        }
                    }
                }
                false
            }
        }
        if (!shouldStartNow) return

        val externalNodes = roadControlLearningEngine.currentCachedExternalNodes().ifEmpty {
            RadarAppState.cachedOsmRoadControls.value.map { cached ->
                ExternalRoadControlNode(
                    id = cached.id,
                    controlType = cached.controlType,
                    latitude = cached.latitude,
                    longitude = cached.longitude,
                    roadName = cached.roadName
                )
            }
        }
        val learnedControls = cachedLearnedRoadControlEntities
        val encounters = cachedRawEncountersForIdea01
        val autoMuteZones = cachedAutoMuteZones
        val demotedEntries = RadarAppState.demotedRlcPromotions.value
        val existingPromoted = RadarAppState.promotedRlcCameras.value
        val launchedJob = serviceScope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            try {
                val recomputeContext = currentCoroutineContext()
                val nextPromoted = computeIdea01PromotedRlcCamerasSnapshot(
                    externalNodes = externalNodes,
                    learnedControls = learnedControls,
                    encounters = encounters,
                    autoMuteZones = autoMuteZones,
                    demotedEntries = demotedEntries,
                    existingPromoted = existingPromoted,
                    nowMs = nowMs,
                    isCancelled = { !recomputeContext.isActive }
                )
                if (!recomputeContext.isActive || isShuttingDown) return@launch
                withContext(Dispatchers.Main.immediate) {
                    if (isShuttingDown || !isActive) return@withContext
                    if (nextPromoted != RadarAppState.promotedRlcCameras.value) {
                        RadarAppState.updatePromotedRlcCameras(nextPromoted)
                        recomputeUpcomingRoadControlsNow()
                        val loc = RadarAppState.currentLocation.value
                        if (loc != null && loc.latitude.isFinite() && loc.longitude.isFinite()) {
                            evaluateTrafficCamerasAhead(
                                location = loc,
                                speedMph = RadarAppState.currentSpeedMph.value,
                                settings = RadarAppState.settings.value,
                                nowMs = System.currentTimeMillis()
                            )
                        } else {
                            val activeAlertCamId = RadarAppState.activeCameraAlert.value?.camera?.id
                            if (activeAlertCamId != null &&
                                activeAlertCamId.startsWith("idea01_rlc_") &&
                                nextPromoted.none { it.id == activeAlertCamId }
                            ) {
                                RadarAppState.updateCorroboratedRlcPillActive(false)
                                RadarAppState.updateActiveCameraAlert(null)
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal IDEA-01 reactive promotion recompute guard
            } finally {
                var triggerImmediateTrailing = false
                val currentJob = coroutineContext[Job]
                synchronized(idea01RecomputeLock) {
                    if (idea01PromotionRecomputeJob === currentJob) {
                        idea01PromotionRecomputeJob = null
                    }
                    idea01RecomputeInFlight = false
                    if (!isShuttingDown && idea01RecomputePendingTrailing) {
                        idea01RecomputePendingTrailing = false
                        val finishNowMs = System.currentTimeMillis()
                        if (shouldStartIdea01Recompute(
                                lastStartedAtMs = idea01RecomputeLastStartedAtMs,
                                nowMs = finishNowMs,
                                inFlight = false,
                                minIntervalMs = IDEA01_RECOMPUTE_MIN_INTERVAL_MS
                            )
                        ) {
                            triggerImmediateTrailing = true
                        } else if (idea01TrailingDelayJob?.isActive != true) {
                            val elapsedMs = (finishNowMs - idea01RecomputeLastStartedAtMs).coerceAtLeast(0L)
                            val remainingMs = (IDEA01_RECOMPUTE_MIN_INTERVAL_MS - elapsedMs).coerceAtLeast(1L)
                            idea01TrailingDelayJob = serviceScope.launch(Dispatchers.Default) {
                                delay(remainingMs)
                                if (!isShuttingDown) {
                                    scheduleIdea01PromotedRlcRecompute()
                                }
                            }
                        }
                    }
                }
                if (triggerImmediateTrailing && !isShuttingDown) {
                    scheduleIdea01PromotedRlcRecompute()
                }
            }
        }
        val shouldStartLaunched = synchronized(idea01RecomputeLock) {
            if (isShuttingDown) {
                idea01RecomputeInFlight = false
                idea01RecomputePendingTrailing = false
                false
            } else {
                idea01PromotionRecomputeJob?.cancel()
                idea01PromotionRecomputeJob = launchedJob
                true
            }
        }
        if (shouldStartLaunched) {
            launchedJob.start()
        } else {
            launchedJob.cancel()
        }
    }

    private fun syncLiveMrcdRfTrackingAndCorroboratedPill(
        nowMs: Long = System.currentTimeMillis(),
        locationOverride: Location? = null
    ): Boolean {
        val liveMrcdNow = hasLiveActiveMrcdOrGatsoBogey(
            activeRadarAlert = RadarAppState.activeRadarAlert.value,
            trackedBogeys = RadarAppState.activeTrackedBogeys.value,
            isGpsLossRadarMuteActive = RadarAppState.isGpsLossRadarMuteActive()
        )
        val loc = locationOverride ?: RadarAppState.currentLocation.value
        val validCarPt = loc
            ?.takeIf { it.latitude.isFinite() && it.longitude.isFinite() }
            ?.let { LatLngPoint(it.latitude, it.longitude) }
        if (liveMrcdNow) {
            lastLiveMrcdRfSeenAtMs = nowMs
            if (validCarPt != null) {
                lastLiveMrcdRfPoint = validCarPt
            }
        }
        val aheadCam = RadarAppState.activeCameraAlert.value ?: if (liveMrcdNow && loc != null) {
            val mergedCameras = resolveMergedTrafficCamerasSnapshot(nowMs)
            TrafficCameraAlertEngine.findNearestAheadCamera(
                location = loc,
                cameras = mergedCameras,
                settings = RadarAppState.settings.value,
                nowMs = nowMs
            )
        } else {
            null
        }
        val decision = TrafficCameraAlertEngine.evaluateRfWinsRlcAlertDedup(
            aheadCameraAlert = aheadCam,
            hasLiveMrcdOrGatsoBogeyNow = liveMrcdNow,
            lastLiveMrcdRfSeenAtMs = lastLiveMrcdRfSeenAtMs,
            lastLiveMrcdRfPoint = lastLiveMrcdRfPoint,
            carPoint = validCarPt,
            nowMs = nowMs
        )
        RadarAppState.updateCorroboratedRlcPillActive(decision.attachRlcPillToActiveMrcdBanner)
        val existingAlert = RadarAppState.activeCameraAlert.value
        if (existingAlert != null &&
            existingAlert.suppressedByLiveMrcdRf != decision.rfWinsSuppressStaticCameraCallout
        ) {
            RadarAppState.updateActiveCameraAlert(
                existingAlert.copy(
                    suppressedByLiveMrcdRf = decision.rfWinsSuppressStaticCameraCallout
                )
            )
        }
        return liveMrcdNow
    }

    /**
     * Clears both confirmed directional stop-sign auto-ignores and pending single-pass records
     * when the vehicle is parked (not projection motion-locked). Returns `true` when executed.
     */
    fun clearIgnoredStopSignsWhenParked(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (RadarAppState.evaluatePassengerMotionLockStaleness(nowMs)) {
            return false
        }
        val inFlightIgnoredWrite = dropPendingIgnoredStopSignsPersist()
        roadControlLearningEngine.clearIgnoredStopSignsInMemory()
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                inFlightIgnoredWrite?.join()
                RoadControlLearningEngine.clearIgnoredStopSigns(ignoredStopSignsFile())
            }
        }
        recomputeUpcomingRoadControlsNow()
        RadarAppState.appendLog(
            "ROAD CTRL",
            "Reset auto-ignored directional OSM stop signs (confirmed & pending)"
        )
        return true
    }

    private fun resolveActiveRoadNameForRoadControls(
        routePoints: List<LatLngPoint>,
        roadNameOverride: String? = null
    ): String? {
        val navState = RadarAppState.activeNavigationState.value
        val hasActiveRouteOrNav = navState.isActive || routePoints.size >= 2
        val enteredLegRoadName = resolveCurrentEnteredLegRoadForNav(navState)
        val activeNavCurrentRoad = navState.takeIf { it.isActive }?.currentRoad
        val navStepRoadName = if (hasActiveRouteOrNav) {
            enteredLegRoadName
                ?: navState.takeIf { it.isActive }?.activeStep?.roadName?.takeIf { it.isNotBlank() }
                ?: RadarAppState.navStepPreview.value?.roadName?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val currentLoc = RadarAppState.currentLocation.value
        val isMidDriveReroute = NavigatorHolder.isMidDriveRerouteActive()
        val hasLockedOrStartHold = hasActiveFavoriteOrGarageStreetLock(RadarAppState.currentSpeedMph.value) ||
            (!isMidDriveReroute && !resolveRouteStartLegStreet(currentLoc).isNullOrBlank())
        val effectiveCurrentRoadName = sanitizeRoadNameCandidateForControlEval(RadarAppState.currentRoadName.value)
            ?: sanitizeRoadNameCandidateForControlEval(roadNameOverride)
        return resolveUnstuckLiveLegRoadNameForControlEval(
            routePoints = routePoints,
            isActiveNavigation = navState.isActive,
            enteredLegRoadName = enteredLegRoadName,
            activeNavCurrentRoad = activeNavCurrentRoad,
            navStepRoadName = navStepRoadName,
            currentRoadName = effectiveCurrentRoadName,
            lastKnownStreet = lastKnownStreet,
            hasLockedOrRouteStartHold = hasLockedOrStartHold,
            isMidDriveReroute = isMidDriveReroute
        )
    }

    private fun recomputeUpcomingRoadControlsNow() {
        val settings = RadarAppState.settings.value
        if (!settings.showRoadControlsEnabled) {
            lastRoadControlEvalAtMs = 0L
            roadControlRecomputeJob?.cancel()
            roadControlRecomputeJob = null
            RadarAppState.updateUpcomingRoadControls(emptyList())
            return
        }
        val loc = RadarAppState.currentLocation.value ?: return
        if (!loc.latitude.isFinite() || !loc.longitude.isFinite()) return
        val nowMs = System.currentTimeMillis()
        val anchorPoint = LatLngPoint(loc.latitude, loc.longitude)
        val hasBearing = loc.hasBearing()
        val bearing = if (hasBearing) loc.bearing else 0f
        val hasSpeed = loc.hasSpeed()
        val speed = if (hasSpeed) loc.speed else 0f
        val routePts = RadarAppState.routePoints.value
        val corridorWidth = settings.corridorWidthMeters.toDouble()
        val activeRouteRoadName = resolveActiveRoadNameForRoadControls(routePoints = routePts)
        val postedSpeedLimitMph = RadarAppState.speedLimitMph.value
        val currentSpeedMph = RadarAppState.currentSpeedMph.value
        val activeRoadUseTags = lastResolvedRoadUseTags
        val mergedCameras = resolveMergedTrafficCamerasSnapshot(nowMs)
        roadControlRecomputeJob?.cancel()
        roadControlRecomputeJob = serviceScope.launch(Dispatchers.Default) {
            try {
                val snapshotLoc = Location("road_control_recompute").apply {
                    latitude = anchorPoint.lat
                    longitude = anchorPoint.lng
                    if (hasBearing) this.bearing = bearing
                    if (hasSpeed) this.speed = speed
                }
                val upcoming = roadControlLearningEngine.evaluateUpcomingRoadControls(
                    location = snapshotLoc,
                    routePoints = routePts,
                    corridorWidthMeters = corridorWidth,
                    trafficCameras = mergedCameras,
                    activeRouteRoadName = activeRouteRoadName,
                    postedSpeedLimitMph = postedSpeedLimitMph,
                    currentSpeedMph = currentSpeedMph,
                    activeRoadUseTags = activeRoadUseTags
                )
                if (!isShuttingDown) {
                    lastRoadControlEvalAtMs = nowMs
                    RadarAppState.updateUpcomingRoadControls(upcoming)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal lookahead recompute guard
            }
        }
    }

    private fun maybeRefreshOsmRoadControlsAsync(
        location: Location,
        settings: com.example.state.RadarHudSettings,
        nowMs: Long
    ) {
        if (!settings.showRoadControlsEnabled) return
        val jobActive = roadControlOsmRefreshJob?.isActive == true
        if (!jobActive && SettingsStore.roadControlCacheSyncState.value.isSyncing) {
            SettingsStore.updateRoadControlCacheSyncState { current ->
                if (current.isSyncing) current.copy(isSyncing = false) else current
            }
        }
        if (SettingsStore.roadControlCacheSyncState.value.isSyncing || jobActive) {
            return
        }
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return
        val anchorPoint = LatLngPoint(location.latitude, location.longitude)
        val radiusMi = sanitizeRoadControlRadiusMi(settings.roadControlDownloadRadiusMi)
        if (!roadControlLearningEngine.shouldRefreshOsmRoadControlsNow(
                currentPoint = anchorPoint,
                radiusMiles = radiusMi,
                nowMs = nowMs,
                forceRefresh = false
            )
        ) {
            return
        }
        val snapshotLoc = Location("road_control_opportunistic").apply {
            latitude = anchorPoint.lat
            longitude = anchorPoint.lng
        }
        val previousResult = roadControlLearningEngine.lastSyncResult()
        val launchedJob = serviceScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                val apiKey = runCatching { ApiKeyVault.effectiveOverpassApiKey() }.getOrNull()
                roadControlLearningEngine.maybeRefreshOsmRoadControls(
                    location = snapshotLoc,
                    settings = settings,
                    nowMs = nowMs,
                    radiusMiles = radiusMi,
                    apiKey = apiKey,
                    force = false
                )
                val latestResult = roadControlLearningEngine.lastSyncResult()
                if (latestResult != null && latestResult !== previousResult) {
                    val providerLabel = latestResult.endpointLabel
                        ?: roadControlLearningEngine.currentProvider().displayName
                    if (latestResult.success && latestResult.nodes.isNotEmpty()) {
                        val cacheFile = roadControlDiskCacheFile()
                        val toPersist = roadControlLearningEngine.reconcileWithDiskBeforePersist(
                            cacheFile = cacheFile,
                            replaceExisting = false
                        )
                        if (toPersist != null) {
                            RoadControlLearningEngine.savePersistedExternalNodes(
                                cacheFile,
                                toPersist
                            )
                        }
                        val effectiveNodes = toPersist ?: roadControlLearningEngine.currentCachedExternalNodes()
                        settingsStore.setRoadControlLastSyncEpochMs(latestResult.fetchedAtMs)
                        SettingsStore.updateRoadControlCacheSyncState { current ->
                            applyOpportunisticRoadControlOutcome(
                                previousState = current,
                                success = true,
                                providerName = providerLabel,
                                effectiveNodes = effectiveNodes,
                                nowMs = latestResult.fetchedAtMs,
                                redactSecrets = ApiKeyVault::redactSecrets
                            )
                        }
                        val (tlCount, stopCount) = countRoadControlsByType(effectiveNodes)
                        val ignoredConfirmedCount = roadControlLearningEngine.currentIgnoredStopSigns()
                            .count { it.isConfirmedIgnored }
                        RadarAppState.appendLog(
                            "ROAD CTRL",
                            "Background road-control sync: TL=$tlCount STOP=$stopCount Ignored=$ignoredConfirmedCount (${radiusMi} mi • ${latestResult.endpointLabel ?: "Overpass"})"
                        )
                        scheduleIdea01PromotedRlcRecompute()
                        recomputeUpcomingRoadControlsNow()
                    } else {
                        val safeErr = ApiKeyVault.redactSecrets(
                            latestResult.errorMessage ?: "Opportunistic road-control refresh failed"
                        )
                        RadarAppState.appendLog(
                            "ROAD CTRL",
                            "Background road-control refresh skipped ($safeErr) — keeping existing cache"
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val safeErr = ApiKeyVault.redactSecrets(
                    err.localizedMessage ?: "Opportunistic road-control refresh failed"
                )
                RadarAppState.appendLog(
                    "ROAD CTRL",
                    "Background road-control refresh error ($safeErr) — keeping existing cache"
                )
            } finally {
                val ownsJob = roadControlOsmRefreshJob === coroutineContext[Job]
                if (ownsJob) {
                    roadControlOsmRefreshJob = null
                    roadControlOsmRefreshIsManual = false
                }
            }
        }
        roadControlOsmRefreshJob = launchedJob
        roadControlOsmRefreshIsManual = false
        launchedJob.start()
    }

    private fun maybeRunWeeklyWifiRoadControlRefreshAsync(
        location: Location?,
        nowMs: Long
    ) {
        val syncState = SettingsStore.roadControlCacheSyncState.value
        if (syncState.isSyncing || roadControlOsmRefreshJob?.isActive == true) return
        val settings = RadarAppState.settings.value
        val cachedCount = roadControlLearningEngine.currentCachedExternalNodes().size
            .takeIf { it > 0 } ?: syncState.totalCachedCount
        val shouldRefresh = shouldRunWeeklyRoadControlRefresh(
            lastSyncEpochMs = syncState.lastSyncEpochMs,
            nowMs = nowMs,
            weeklyWifiEnabled = settings.roadControlWeeklyWifiAutoRefreshEnabled,
            isWifiConnected = CameraNetworkPolicy.isOnUnmeteredWifi(applicationContext),
            showRoadControlsEnabled = settings.showRoadControlsEnabled,
            cachedNodeCount = cachedCount,
            lastAttemptEpochMs = lastWeeklyRoadControlAttemptAtMs
        )
        if (!shouldRefresh) return
        syncOsmRoadControlsNowAsync(
            forceRefresh = false,
            activeLocation = location,
            attemptNowMs = nowMs
        )
    }

    private fun syncOsmRoadControlsNowAsync(
        forceRefresh: Boolean = true,
        activeLocation: Location? = null,
        attemptNowMs: Long? = null
    ) {
        val jobActive = roadControlOsmRefreshJob?.isActive == true
        if (!jobActive && SettingsStore.roadControlCacheSyncState.value.isSyncing) {
            SettingsStore.updateRoadControlCacheSyncState { current ->
                if (current.isSyncing) current.copy(isSyncing = false) else current
            }
        }
        val syncState = SettingsStore.roadControlCacheSyncState.value
        if (forceRefresh) {
            when (evaluateRoadControlManualSyncPreemption(
                isSyncing = syncState.isSyncing,
                jobActive = jobActive,
                jobIsManual = roadControlOsmRefreshIsManual
            )) {
                RoadControlManualSyncDecision.IGNORE_ACTIVE_MANUAL -> return
                RoadControlManualSyncDecision.PREEMPT_AND_LAUNCH_MANUAL -> {
                    val previousJob = roadControlOsmRefreshJob
                    roadControlOsmRefreshJob = null
                    roadControlOsmRefreshIsManual = false
                    previousJob?.cancel()
                }
                RoadControlManualSyncDecision.LAUNCH -> Unit
            }
        } else if (syncState.isSyncing || jobActive) {
            return
        }
        val snapshotLoc = activeLocation
            ?.takeIf { it.latitude.isFinite() && it.longitude.isFinite() }
            ?.let { loc ->
                val pt = LatLngPoint(loc.latitude, loc.longitude)
                Location("road_control_sync").apply {
                    latitude = pt.lat
                    longitude = pt.lng
                }
            }
        SettingsStore.updateRoadControlCacheSyncState { current ->
            current.copy(isSyncing = true, lastError = null)
        }
        val launchedJob = serviceScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                val center = resolveCameraDownloadCenter(snapshotLoc)
                if (center == null) {
                    lastWeeklyRoadControlAttemptAtMs = resolveNextWeeklyRoadControlAttemptAtMs(
                        previousLastAttemptAtMs = lastWeeklyRoadControlAttemptAtMs,
                        nowMs = attemptNowMs ?: System.currentTimeMillis(),
                        forceRefresh = forceRefresh,
                        hasResolvedCenter = false
                    )
                    if (forceRefresh) {
                        val missingFixMsg = "Location unavailable — existing cache preserved."
                        SettingsStore.updateRoadControlCacheSyncState { current ->
                            buildRoadControlSyncStateFromResult(
                                previous = current,
                                success = false,
                                providerName = null,
                                errorMessage = missingFixMsg,
                                effectiveNodes = emptyList(),
                                nowMs = System.currentTimeMillis(),
                                redactSecrets = ApiKeyVault::redactSecrets
                            )
                        }
                        RadarAppState.appendLog("ROAD CTRL", missingFixMsg, isWarning = true)
                    }
                    return@launch
                }
                val centerPoint = LatLngPoint(center.location.latitude, center.location.longitude)
                val settings = RadarAppState.settings.value
                val radiusMi = sanitizeRoadControlRadiusMi(settings.roadControlDownloadRadiusMi)
                val nowMs = System.currentTimeMillis()
                lastWeeklyRoadControlAttemptAtMs = resolveNextWeeklyRoadControlAttemptAtMs(
                    previousLastAttemptAtMs = lastWeeklyRoadControlAttemptAtMs,
                    nowMs = attemptNowMs ?: nowMs,
                    forceRefresh = forceRefresh,
                    hasResolvedCenter = true
                )
                if (!roadControlLearningEngine.shouldRefreshOsmRoadControlsNow(
                        currentPoint = centerPoint,
                        radiusMiles = radiusMi,
                        nowMs = nowMs,
                        forceRefresh = forceRefresh
                    )
                ) {
                    return@launch
                }
                val apiKey = runCatching { ApiKeyVault.effectiveOverpassApiKey() }.getOrNull()
                val result = roadControlLearningEngine.refreshRoadControls(
                    centerLat = centerPoint.lat,
                    centerLon = centerPoint.lng,
                    radiusMiles = radiusMi,
                    customEndpointUrl = settings.overpassEndpointUrl.takeIf { it.isNotBlank() },
                    apiKey = apiKey,
                    nowMs = nowMs,
                    replaceExisting = false,
                    isManualRetry = forceRefresh
                )
                val providerLabel = result.endpointLabel
                    ?: roadControlLearningEngine.currentProvider().displayName
                if (result.success && result.nodes.isNotEmpty()) {
                    val cacheFile = roadControlDiskCacheFile()
                    val toPersist = roadControlLearningEngine.reconcileWithDiskBeforePersist(
                        cacheFile = cacheFile,
                        replaceExisting = false
                    )
                    if (toPersist != null) {
                        RoadControlLearningEngine.savePersistedExternalNodes(
                            cacheFile,
                            toPersist
                        )
                    }
                    val effectiveNodes = toPersist ?: roadControlLearningEngine.currentCachedExternalNodes()
                    settingsStore.setRoadControlLastSyncEpochMs(result.fetchedAtMs)
                    SettingsStore.updateRoadControlCacheSyncState { current ->
                        buildRoadControlSyncStateFromResult(
                            previous = current,
                            success = true,
                            providerName = providerLabel,
                            errorMessage = null,
                            effectiveNodes = effectiveNodes,
                            nowMs = result.fetchedAtMs,
                            redactSecrets = ApiKeyVault::redactSecrets
                        )
                    }
                    scheduleIdea01PromotedRlcRecompute()
                    recomputeUpcomingRoadControlsNow()
                    val (lightCount, stopCount) = countRoadControlsByType(effectiveNodes)
                    RadarAppState.appendLog(
                        "ROAD CTRL",
                        "Synced $lightCount light(s) & $stopCount stop sign(s) (${radiusMi} mi via ${center.sourceLabel} • $providerLabel)"
                    )
                } else {
                    val safeErr = ApiKeyVault.redactSecrets(
                        result.errorMessage ?: "Overpass road-control sync failed"
                    )
                    SettingsStore.updateRoadControlCacheSyncState { current ->
                        buildRoadControlSyncStateFromResult(
                            previous = current,
                            success = false,
                            providerName = providerLabel,
                            errorMessage = safeErr,
                            effectiveNodes = emptyList(),
                            nowMs = result.fetchedAtMs,
                            redactSecrets = ApiKeyVault::redactSecrets
                        )
                    }
                    RadarAppState.appendLog(
                        "ROAD CTRL",
                        "Road-control sync failed ($safeErr) — keeping existing cache",
                        isWarning = true
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val safeErr = ApiKeyVault.redactSecrets(err.localizedMessage ?: "Road-control sync error")
                SettingsStore.updateRoadControlCacheSyncState { current ->
                    buildRoadControlSyncStateFromResult(
                        previous = current,
                        success = false,
                        providerName = null,
                        errorMessage = safeErr,
                        effectiveNodes = emptyList(),
                        nowMs = System.currentTimeMillis(),
                        redactSecrets = ApiKeyVault::redactSecrets
                    )
                }
                RadarAppState.appendLog(
                    "ROAD CTRL",
                    "Road-control sync failed ($safeErr) — keeping existing cache",
                    isWarning = true
                )
            } finally {
                val ownsJob = roadControlOsmRefreshJob === coroutineContext[Job]
                if (ownsJob) {
                    roadControlOsmRefreshJob = null
                    roadControlOsmRefreshIsManual = false
                    SettingsStore.updateRoadControlCacheSyncState { current ->
                        if (current.isSyncing) current.copy(isSyncing = false) else current
                    }
                }
            }
        }
        roadControlOsmRefreshJob = launchedJob
        roadControlOsmRefreshIsManual = forceRefresh
        launchedJob.start()
    }

    private fun processRoadControlTickAsync(
        location: Location,
        speedMph: Double,
        settings: com.example.state.RadarHudSettings,
        roadName: String?,
        nowMs: Long
    ) {
        if (isShuttingDown || roadControlTickJob?.isActive == true) return
        val snapshotLoc = Location(location)
        val tripId = currentTripSessionId
        val roadTags = lastResolvedRoadUseTags
        val limitMph = RadarAppState.speedLimitMph.value
        val liveCurrentSpeedMph = RadarAppState.currentSpeedMph.value
        val favs = RadarAppState.favoriteDestinations.value
        val lossZones = cachedGpsLossZones
        val routePts = RadarAppState.routePoints.value
        val surfacedUpcoming = RadarAppState.upcomingRoadControls.value
        val corridorWidth = settings.corridorWidthMeters.toDouble()
        val activeRouteRoadName = resolveActiveRoadNameForRoadControls(
            routePoints = routePts,
            roadNameOverride = roadName
        )
        roadControlTickJob = serviceScope.launch(Dispatchers.Default) {
            runCatching {
                if (isShuttingDown) return@runCatching
                RadarAppState.evaluatePassengerMotionLockStaleness(nowMs)
                val mergedCameras = resolveMergedTrafficCamerasSnapshot(nowMs)
                val passEval = roadControlLearningEngine.evaluateLiveTwoStopSignRuleTick(
                    location = snapshotLoc,
                    speedMph = speedMph,
                    surfacedUpcomingControls = surfacedUpcoming,
                    routePoints = routePts,
                    nowMs = nowMs,
                    activeRouteRoadName = activeRouteRoadName,
                    trafficCameras = mergedCameras
                )
                if (passEval.changed) {
                    enqueueIgnoredStopSignsPersist(passEval.updatedEntries)
                    if (passEval.newlyIgnoredNodeIds.isNotEmpty()) {
                        RadarAppState.appendLog(
                            "ROAD CTRL",
                            "Auto-ignored ${passEval.newlyIgnoredNodeIds.size} directional OSM stop sign(s) after rolling passes"
                        )
                    }
                }
                val carPt = if (snapshotLoc.latitude.isFinite() && snapshotLoc.longitude.isFinite()) {
                    LatLngPoint(snapshotLoc.latitude, snapshotLoc.longitude)
                } else {
                    null
                }
                val nearestSurfacedStopMeters = resolveNearestSurfacedStopMeters(
                    carPt = carPt,
                    surfacedUpcomingControls = surfacedUpcoming
                )
                val shouldEvalNow = shouldRunRoadControlEvalNow(
                    nowMs = nowMs,
                    lastEvalAtMs = lastRoadControlEvalAtMs,
                    speedMph = speedMph,
                    nearestSurfacedStopMeters = nearestSurfacedStopMeters,
                    forceImmediate = passEval.newlyIgnoredNodeIds.isNotEmpty()
                )
                if (shouldEvalNow && !isShuttingDown) {
                    lastRoadControlEvalAtMs = nowMs
                    val upcoming = roadControlLearningEngine.processLocationTick(
                        location = snapshotLoc,
                        speedMph = speedMph,
                        tripSessionId = tripId,
                        settings = settings,
                        roadName = activeRouteRoadName,
                        roadUseTags = roadTags,
                        speedLimitMph = limitMph,
                        favorites = favs,
                        gpsLossZones = lossZones,
                        routePoints = routePts,
                        corridorWidthMeters = corridorWidth,
                        nowMs = nowMs,
                        trafficCameras = mergedCameras,
                        postedSpeedLimitMph = limitMph,
                        currentSpeedMph = liveCurrentSpeedMph,
                        activeRoadUseTags = roadTags
                    )
                    if (!isShuttingDown) {
                        RadarAppState.updateUpcomingRoadControls(upcoming)
                    }
                }
            }
        }
    }

    private fun dropPendingIgnoredStopSignsPersist(): Job? = synchronized(ignoredStopSignsIoLock) {
        ignoredStopSignsGeneration++
        pendingIgnoredStopSignsSnapshot = null
        ignoredStopSignsPersistJob
    }

    private fun enqueueIgnoredStopSignsPersist(entries: List<IgnoredStopSignEntry>) {
        val shouldLaunchWorker = synchronized(ignoredStopSignsIoLock) {
            pendingIgnoredStopSignsSnapshot = entries
            if (ignoredStopSignsPersistWorkerActive) {
                false
            } else {
                ignoredStopSignsPersistWorkerActive = true
                true
            }
        }
        if (!shouldLaunchWorker) return
        var ownsWorkerSlot = true
        val launchedJob = serviceScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                while (true) {
                    var snapshot: List<IgnoredStopSignEntry>? = null
                    var snapshotGen = 0L
                    synchronized(ignoredStopSignsIoLock) {
                        val next = pendingIgnoredStopSignsSnapshot
                        if (next == null) {
                            ignoredStopSignsPersistWorkerActive = false
                            ownsWorkerSlot = false
                            if (ignoredStopSignsPersistJob === coroutineContext[Job]) {
                                ignoredStopSignsPersistJob = null
                            }
                        } else {
                            pendingIgnoredStopSignsSnapshot = null
                            snapshot = next
                            snapshotGen = ignoredStopSignsGeneration
                        }
                    }
                    val entriesToWrite = snapshot ?: break
                    runCatching {
                        val generationStillValid = synchronized(ignoredStopSignsIoLock) {
                            snapshotGen == ignoredStopSignsGeneration
                        }
                        if (generationStillValid) {
                            RoadControlLearningEngine.saveIgnoredStopSigns(
                                ignoredStopSignsFile(),
                                entriesToWrite
                            )
                        }
                    }
                }
            } finally {
                synchronized(ignoredStopSignsIoLock) {
                    if (ignoredStopSignsPersistJob === coroutineContext[Job]) {
                        ignoredStopSignsPersistJob = null
                    }
                    if (ownsWorkerSlot) {
                        ignoredStopSignsPersistWorkerActive = false
                        ownsWorkerSlot = false
                    }
                }
            }
        }
        synchronized(ignoredStopSignsIoLock) {
            ignoredStopSignsPersistJob = launchedJob
        }
        launchedJob.start()
    }

    private fun evaluateTrafficCamerasAhead(
        location: Location,
        speedMph: Double,
        settings: com.example.state.RadarHudSettings,
        nowMs: Long
    ) {
        val carPt = if (location.latitude.isFinite() && location.longitude.isFinite()) {
            LatLngPoint(location.latitude, location.longitude)
        } else {
            null
        }
        val hasLiveMrcdNow = hasLiveActiveMrcdOrGatsoBogey(
            activeRadarAlert = RadarAppState.activeRadarAlert.value,
            trackedBogeys = RadarAppState.activeTrackedBogeys.value,
            isGpsLossRadarMuteActive = RadarAppState.isGpsLossRadarMuteActive()
        )
        if (hasLiveMrcdNow) {
            lastLiveMrcdRfSeenAtMs = nowMs
            if (carPt != null) {
                lastLiveMrcdRfPoint = carPt
            }
        }
        val mergedCameras = resolveMergedTrafficCamerasSnapshot(nowMs)
        val rawActiveCam = TrafficCameraAlertEngine.findNearestAheadCamera(
            location = location,
            cameras = mergedCameras,
            settings = settings,
            nowMs = nowMs
        )
        if (rawActiveCam == null) {
            RadarAppState.updateCorroboratedRlcPillActive(false)
            RadarAppState.updateActiveCameraAlert(null)
            return
        }

        val cam = rawActiveCam.camera
        val vehicleHeadingDeg = if (location.hasBearing()) location.bearing.toDouble() else null
        val matchedLockout = if (settings.autoLockoutsEnabled) {
            TrafficCameraAlertEngine.findMatchingLockout(
                camera = cam,
                lockouts = cachedLockoutRules,
                vehicleHeadingDeg = vehicleHeadingDeg,
                speedMph = speedMph,
                lastValidHeadingDeg = lastValidHeadingDeg
            )
        } else {
            null
        }
        val suppressedByLockout = matchedLockout != null
        val rfDedup = TrafficCameraAlertEngine.evaluateRfWinsRlcAlertDedup(
            aheadCameraAlert = rawActiveCam,
            hasLiveMrcdOrGatsoBogeyNow = hasLiveMrcdNow,
            lastLiveMrcdRfSeenAtMs = lastLiveMrcdRfSeenAtMs,
            lastLiveMrcdRfPoint = lastLiveMrcdRfPoint,
            carPoint = carPt,
            nowMs = nowMs
        )
        RadarAppState.updateCorroboratedRlcPillActive(rfDedup.attachRlcPillToActiveMrcdBanner)
        val activeCam = rawActiveCam.copy(
            isSuppressedByLockout = suppressedByLockout,
            matchedLockoutId = matchedLockout?.id,
            mrcdConfirmed = matchedLockout?.mrcdConfirmed == true || cam.mrcdVerified,
            suppressedByLiveMrcdRf = rfDedup.rfWinsSuppressStaticCameraCallout
        )
        RadarAppState.updateActiveCameraAlert(activeCam)
        if (rfDedup.rfWinsSuppressStaticCameraCallout) {
            return
        }

        val shouldAnnounceNow = synchronized(cameraAnnounceLock) {
            if (shouldAnnounceStaticCamera(
                    lastAnnouncedId = lastCameraAnnouncedId,
                    lastAnnouncedAtMs = lastCameraAnnouncedAtMs,
                    cameraId = cam.id,
                    nowMs = nowMs
                )
            ) {
                lastCameraAnnouncedId = cam.id
                lastCameraAnnouncedAtMs = nowMs
                true
            } else {
                false
            }
        }
        if (shouldAnnounceNow) {
            val distFeet = (activeCam.distanceMeters * 3.2808399).roundToInt()
            val distLabel = if (distFeet >= 1000) {
                String.format(Locale.US, "%.1f mi ahead", activeCam.distanceMeters / 1609.344)
            } else {
                "$distFeet ft ahead"
            }
            val limitSuffix = cam.speedLimitMph?.let { " • Limit $it mph" }.orEmpty()
            val roadSuffix = cam.roadName.takeIf { it.isNotBlank() }?.let { " on $it" }.orEmpty()
            val lockoutSuffix = when {
                suppressedByLockout && matchedLockout?.mrcdConfirmed == true -> " • MRCD CONFIRMED · LOCKOUT"
                suppressedByLockout -> " • MUTED · LOCKOUT"
                else -> ""
            }
            val label = cam.type.label
            val effectiveLimit = cam.speedLimitMph ?: RadarAppState.speedLimitMph.value
            val speedQuiet = VoiceAlertPolicy.shouldSuppressVoiceForSpeed(
                currentSpeedMph = speedMph,
                speedLimitMph = effectiveLimit,
                settings = settings
            )
            val underLimitMuted = AlertAudioManager.shouldMuteAllAudioForSpeedLimit(
                settings = settings,
                currentSpeedMph = speedMph,
                speedLimitMph = effectiveLimit
            )
            val isR8BleConnected =
                RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
            val audioDedupedByDetector = TrafficCameraAlertEngine.shouldSuppressCameraAudioForDetectorLink(
                camera = cam,
                isR8BleConnected = isR8BleConnected
            )
            val muted = suppressedByLockout ||
                RadarAppState.isManualMuteActive(nowMs) ||
                RadarAppState.isInstantMuteActive(nowMs) ||
                RadarAppState.activeStandaloneLockoutCue.value != null ||
                RadarAppState.isAlertMuted(cam.id, nowMs) ||
                underLimitMuted
            RadarAppState.postThreatBanner(
                ThreatBanner(
                    id = cam.id,
                    title = "$label • $distLabel",
                    subtitle = "${cam.source} Database$limitSuffix$roadSuffix$lockoutSuffix",
                    isRadar = false,
                    isCritical = !muted && activeCam.distanceMeters <= 320,
                    isSilent = muted || speedQuiet || audioDedupedByDetector
                )
            )
            if (!muted && !speedQuiet && !audioDedupedByDetector) {
                audioManager.announceTrafficCamera(
                    camera = cam,
                    lockouts = cachedLockoutRules,
                    location = location,
                    speedMph = speedMph,
                    speedLimitMph = effectiveLimit,
                    settings = settings,
                    lastValidHeadingDeg = lastValidHeadingDeg,
                    isManuallyOrInstantlyMuted = muted
                )
            }
            RadarAppState.appendLog(
                "CAMERA",
                "$label $distLabel$limitSuffix$roadSuffix$lockoutSuffix",
                isWarning = !suppressedByLockout
            )
        }
    }

    internal fun enrichLocationSpeed(incoming: Location): Location =
        speedEnricher.enrich(
            incoming = incoming,
            suppressSpeedDerivation = deadReckoningEngine.isColdStartParkedPinActive()
        )

    private suspend fun pollSabreOnce(forcePluginRefresh: Boolean = false) {
        if (forcePluginRefresh) {
            sabreClient.resetIpcCooldown()
        }
        val detected = sabreClient.detectInstalledPlugin(forceRefresh = forcePluginRefresh)
        val loc = RadarAppState.currentLocation.value
        if (loc == null || !SabreClient.isValidGpsCoordinates(loc.latitude, loc.longitude)) {
            if (detected != null) {
                val ack = sabreClient.performHandshake(detected)
                RadarAppState.updateSabreStatus(SabreStatus.PLUGIN_ACTIVE, detected)
                RadarAppState.updateSabreDiagnostic(
                    if (ack) "$detected IPC connected • Waiting for valid GPS fix"
                    else "$detected detected — tap Launch WZSabre & grant GPS for corridor alerts"
                )
            } else {
                RadarAppState.updateSabreDiagnostic("Waiting for valid GPS fix for SABRE corridor alerts")
            }
            return
        }
        val settings = RadarAppState.settings.value
        val (status, rawAlerts) = sabreClient.fetchAlerts(
            location = loc,
            lookaheadMiles = settings.lookaheadMiles.toDouble(),
            forcePluginProbe = forcePluginRefresh
        )
        RadarAppState.updateSabreStatus(status, sabreClient.detectInstalledPlugin())
        lastUnfilteredSabreAlerts = rawAlerts
        val categoryFilteredAlerts = rawAlerts.filter { settings.wazeAlertFilters.matches(it) }
        val directionallyFilteredAlerts = AheadFilter.filterAlertsByDirection(
            alerts = categoryFilteredAlerts,
            routePoints = RadarAppState.routePoints.value,
            vehicleBearingDeg = if (loc.hasBearing()) loc.bearing.toDouble() else null
        )
        recordSabreHistoryThrottled(directionallyFilteredAlerts)
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                val mergedCameras = trafficCameraRepository.ingestSabreAlerts(directionallyFilteredAlerts)
                cachedTrafficCameras = mergedCameras
                RadarAppState.updateTrafficCameras(mergedCameras)
            }
        }
        applyAheadFilterAndCheckAlerts(loc, directionallyFilteredAlerts)
    }

    private fun recordSabreHistoryThrottled(rawAlerts: List<RoadAlert>) {
        if (rawAlerts.isEmpty()) return
        val unmutedAlerts = AutoMuteIntelligenceEngine.filterUnmutedSabreAlerts(rawAlerts, cachedAutoMuteZones)
        if (unmutedAlerts.isEmpty()) return
        val sig = unmutedAlerts.fold(unmutedAlerts.size) { acc, a ->
            31 * acc + a.id.hashCode() + a.type.ordinal
        }
        val nowMs = System.currentTimeMillis()
        if (sig == lastSabreHistorySig && (nowMs - lastSabreHistoryRecordMs) < 300_000L) {
            return
        }
        lastSabreHistorySig = sig
        lastSabreHistoryRecordMs = nowMs
        serviceScope.launch(Dispatchers.IO) {
            runCatching { alertDbRepository.recordSabreAlerts(unmutedAlerts, nowMs) }
        }
    }

    private fun applyAheadFilterAndCheckAlerts(
        location: Location,
        rawAlerts: List<RoadAlert>,
        refreshRiskImmediately: Boolean = true
    ) {
        val nowMs = System.currentTimeMillis()
        RadarAppState.enforceMuteExpirations(nowMs)
        val settings = RadarAppState.settings.value
        val activeDriverMode = RadarAppState.driverMode.value
        val routePts = RadarAppState.routePoints.value
        val routeProjectionCache = synchronized(serviceRouteProjectionLock) {
            val refreshed = resolveOrRefreshRouteProjectionCache(
                currentCache = activeServiceRouteProjectionCache,
                routePoints = routePts
            )
            activeServiceRouteProjectionCache = refreshed
            refreshed
        }
        val locSpeedMps = if (location.hasSpeed()) location.speed.toDouble() else 0.0
        val arbitratedSpeedMph = RadarAppState.currentSpeedMph.value
        val speedMph = maxOf(locSpeedMps * 2.23693629, arbitratedSpeedMph)
        val speedMps = speedMph / 2.23693629
        val bearingDeg = if (location.hasBearing()) location.bearing.toDouble() else null
        val envProfile = currentDrivingProfile
        val modeCorridor = DriverModeSilo.resolveEffectiveCorridorParameters(
            mode = activeDriverMode,
            settings = settings,
            environmentMode = envProfile.mode
        )

        val effectiveLookaheadMiles = if (activeDriverMode == DriverMode.STANDARD) {
            modeCorridor.lookaheadMiles
        } else if (settings.adaptivePollingEnabled) {
            minOf(modeCorridor.lookaheadMiles, envProfile.recommendedLookaheadMiles)
                .coerceAtLeast(if (envProfile.mode == DrivingEnvironmentMode.HIGHWAY) modeCorridor.lookaheadMiles else 2.0)
        } else {
            modeCorridor.lookaheadMiles
        }
        val effectiveCorridorMeters = if (activeDriverMode == DriverMode.STANDARD) {
            modeCorridor.corridorWidthMeters
        } else if (settings.adaptivePollingEnabled && envProfile.mode == DrivingEnvironmentMode.CITY) {
            minOf(modeCorridor.corridorWidthMeters, envProfile.recommendedCorridorWidthMeters)
        } else {
            modeCorridor.corridorWidthMeters
        }
        val effectiveAlertThresholdMiles = if (activeDriverMode == DriverMode.STANDARD) {
            modeCorridor.alertThresholdMiles
        } else if (settings.adaptivePollingEnabled && envProfile.mode == DrivingEnvironmentMode.CITY) {
            minOf(modeCorridor.alertThresholdMiles, envProfile.recommendedAlertThresholdMiles)
        } else {
            modeCorridor.alertThresholdMiles
        }

        val categoryEnabledAlerts = rawAlerts.filter { settings.wazeAlertFilters.matches(it) }
        val activeRawAlerts = AheadFilter.filterAlertsByDirection(
            alerts = AutoMuteIntelligenceEngine.filterUnmutedSabreAlerts(categoryEnabledAlerts, cachedAutoMuteZones),
            routePoints = routePts,
            vehicleBearingDeg = bearingDeg
        )

        val result = AheadFilter.filterAheadPoints(
            carPoint = LatLngPoint(location.latitude, location.longitude),
            bearingDeg = bearingDeg,
            speedMps = speedMps,
            routePoints = routePts,
            rawAlerts = activeRawAlerts,
            corridorWidthMeters = effectiveCorridorMeters,
            lookaheadMiles = effectiveLookaheadMiles
        )
        val aheadIds = result.alerts.map { it.id }.toHashSet()
        val newlyPassedIds = mutableSetOf<String>()
        activeRawAlerts.forEach { rawAlert ->
            val carPt = LatLngPoint(location.latitude, location.longitude)
            val distMeters = AheadFilter.haversineMeters(
                carPt,
                LatLngPoint(rawAlert.lat, rawAlert.lng)
            )
            val passedByBearing = WzSabreBannerManager.hasVehiclePassedAlert(
                carLat = location.latitude,
                carLng = location.longitude,
                carHeadingDeg = bearingDeg,
                alertLat = rawAlert.lat,
                alertLng = rawAlert.lng
            ) || (com.example.overlays.ZoneLabelBadgeOverlay.isHazardAlertType(rawAlert.type) &&
                com.example.overlays.ProximityRingStyle.isEventPassedBeyondFeet(
                    eventLat = rawAlert.lat,
                    eventLng = rawAlert.lng,
                    carPoint = carPt,
                    carHeadingDeg = bearingDeg,
                    routePoints = routePts,
                    routeProjection = routeProjectionCache,
                    eventKey = rawAlert.id
                ))
            val isAhead = !passedByBearing && rawAlert.id in aheadIds &&
                (bearingDeg == null || routePts.size >= 2 || VoiceAlertPolicy.isPointAheadOfVehicle(
                    carLat = location.latitude,
                    carLng = location.longitude,
                    bearingDeg = bearingDeg,
                    targetLat = rawAlert.lat,
                    targetLng = rawAlert.lng
                ))
            if (passedAlertTracker.updateAndCheckPassed(rawAlert.id, distMeters, isAhead, nowMs) || passedByBearing) {
                newlyPassedIds.add(rawAlert.id)
            }
        }

        if (newlyPassedIds.isNotEmpty()) {
            RadarAppState.markSabreAlertsPassed(newlyPassedIds)
        }

        val unpassedRaw = activeRawAlerts.filterNot {
            it.id in newlyPassedIds || passedAlertTracker.isMarkedPassed(it.id, nowMs)
        }
        val unpassedAhead = result.alerts.filterNot {
            it.id in newlyPassedIds || passedAlertTracker.isMarkedPassed(it.id, nowMs)
        }
        RadarAppState.updateSabreAlerts(unpassedRaw, unpassedAhead, result.mode)

        val effectiveSpeedLimitMph = RadarAppState.speedLimitMph.value
        val queueEval = WzSabreBannerManager.evaluateQueue(
            carLat = location.latitude,
            carLng = location.longitude,
            carHeadingDeg = bearingDeg,
            aheadAlerts = RadarAppState.filteredSabreAlerts.value,
            dismissedIds = RadarAppState.dismissedSabreIds.value,
            alertThresholdMiles = effectiveAlertThresholdMiles,
            speedMph = speedMph,
            speedLimitMph = effectiveSpeedLimitMph,
            settings = settings,
            nowMs = nowMs
        )
        if (queueEval.passedAlertIds.isNotEmpty()) {
            RadarAppState.markSabreAlertsPassed(queueEval.passedAlertIds)
        }
        RadarAppState.updateActiveSabreBannerQueue(queueEval.queuedBanners)

        val dismissedSabreIds = RadarAppState.dismissedSabreAlertIds.value
        val imminentAlerts = RadarAppState.filteredSabreAlerts.value.filter {
            it.distanceMiles <= effectiveAlertThresholdMiles && it.id !in dismissedSabreIds
        }
        val imminent = imminentAlerts.firstOrNull()
        if (imminentAlerts.isNotEmpty()) {
            var latestSnap = tripTracker.snapshot()
            imminentAlerts.forEach { alert ->
                latestSnap = tripTracker.onSabreAlert(
                    alertId = alert.id,
                    type = alert.type,
                    lat = alert.lat,
                    lng = alert.lng,
                    label = alert.label
                )
            }
            RadarAppState.updateActiveTrip(latestSnap)
        }
        if (imminent != null) {
            val activeBanner = queueEval.queuedBanners.firstOrNull { it.id == imminent.id }
                ?: WzSabreBannerManager.buildBannerForAlert(
                    alert = imminent,
                    distanceMeters = AheadFilter.haversineMeters(
                        LatLngPoint(location.latitude, location.longitude),
                        LatLngPoint(imminent.lat, imminent.lng)
                    ),
                    speedMph = speedMph,
                    speedLimitMph = effectiveSpeedLimitMph,
                    settings = settings,
                    queuedCount = (queueEval.queuedBanners.size - 1).coerceAtLeast(0),
                    nowMs = nowMs
                )
            val isSilentAlert = activeBanner.isSilent || RadarAppState.isAlertMuted(imminent.id, nowMs)
            val shouldAnnounce = if (isSilentAlert) {
                audioManager.shouldPostSilentSabreBanner(imminent, nowMs)
            } else {
                audioManager.shouldAnnounceSabre(imminent, nowMs)
            }
            if (shouldAnnounce) {
                RadarAppState.postThreatBanner(activeBanner)
                if (!isSilentAlert) {
                    audioManager.speakSabreAlert(imminent)
                }
                RadarAppState.appendLog(
                    if (isSilentAlert) "SILENT ALERT" else "ALERT",
                    "${activeBanner.title} • ${activeBanner.subtitle}",
                    isWarning = !isSilentAlert
                )
            }
        }
        if (refreshRiskImmediately) {
            refreshEnforcementRiskState()
        }
    }

    private fun refreshEnforcementRiskState() {
        val settings = RadarAppState.settings.value
        val nowMs = System.currentTimeMillis()
        val loc = RadarAppState.currentLocation.value
        val carPt = loc?.let { LatLngPoint(it.latitude, it.longitude) }
        val bearingDeg = loc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val speedMph = RadarAppState.currentSpeedMph.value
        val effectiveAlertThresholdMiles = if (RadarAppState.drivingEnvironmentMode.value == DrivingEnvironmentMode.HIGHWAY) {
            maxOf(settings.alertThresholdMiles.toDouble(), 2.0)
        } else {
            settings.alertThresholdMiles.toDouble()
        }

        val unifiedState = com.example.state.ActiveThreatResolver.resolve(
            carPoint = carPt,
            carHeadingDeg = bearingDeg,
            activeRadar = RadarAppState.activeRadarAlert.value,
            aheadAlerts = RadarAppState.filteredSabreAlerts.value,
            dismissedAlertIds = RadarAppState.dismissedSabreIds.value,
            dismissedHotspotIds = RadarAppState.dismissedHotspotIds.value,
            trafficIncidents = RadarAppState.trafficIncidents.value,
            upcomingHotspot = RadarAppState.activeHotspotAlert.value,
            clusters = cachedClusters,
            recentR8Telemetry = RadarAppState.recentR8Telemetry.value,
            aircraftTargets = RadarAppState.aircraftTargets.value,
            routePoints = RadarAppState.routePoints.value,
            speedMph = speedMph,
            speedLimitMph = RadarAppState.speedLimitMph.value,
            alertThresholdMiles = effectiveAlertThresholdMiles,
            settings = settings,
            mutedRemainingProvider = { id, isRadar ->
                maxOf(
                    RadarAppState.remainingAlertMuteSeconds(id, nowMs),
                    if (isRadar) {
                        maxOf(
                            RadarAppState.remainingInstantMuteSeconds(nowMs),
                            RadarAppState.remainingManualMuteSeconds(nowMs)
                        )
                    } else {
                        0
                    }
                )
            },
            nowMs = nowMs
        )
        RadarAppState.updateActiveThreatUiState(unifiedState)
    }

    private fun refreshThreatSegmentsIfNeeded() {
        val routePts = RadarAppState.routePoints.value
        if (routePts.size < 2 || !RadarAppState.settings.value.riskScoreEnabled) {
            if (RadarAppState.threatRouteSegments.value.isNotEmpty()) {
                RadarAppState.updateThreatRouteSegments(emptyList())
            }
            lastThreatSegmentsSig = 0L
            lastThreatSegmentsRouteRef = null
            return
        }
        val ahead = RadarAppState.filteredSabreAlerts.value
        val incidents = RadarAppState.trafficIncidents.value
        val clusters = cachedClusters
        val routeRefChanged = routePts !== lastThreatSegmentsRouteRef
        val sig = computeThreatSegmentsSignaturePure(routePts, ahead, incidents, clusters)
        if (!routeRefChanged &&
            sig == lastThreatSegmentsSig &&
            RadarAppState.threatRouteSegments.value.isNotEmpty()
        ) {
            return
        }
        lastThreatSegmentsSig = sig
        lastThreatSegmentsRouteRef = routePts
        val bearingDeg = RadarAppState.currentLocation.value?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val segments = EnforcementRiskEngine.segmentRouteByRisk(
            routePoints = routePts,
            clusters = clusters,
            alertsAhead = ahead,
            trafficIncidents = incidents,
            vehicleBearingDeg = bearingDeg
        )
        RadarAppState.updateThreatRouteSegments(segments)
    }

    /**
     * Live MRCD/GATSO fixed-camera confirmation hook invoked from [UnidenTelemetryCoordinator].
     * - Strictly ignores Ka, Laser, and POP (`isRadarBandProtected == true`).
     * - Queries cached SC/RLC pins within 100 m (honoring camera direction tag + `< 5 mph` guard).
     * - When an existing lockout rule/zone is confirmed: persists `mrcdConfirmed = true` via
     *   [AlertDatabaseRepository.markAutoMuteZoneMrcdConfirmed] and returns the confirmed rule
     *   so the live alert applies `MUTED · LOCKOUT` cleanly.
     * - When no lockout exists yet: surfaces the pass-1 approval-gated suggestion on
     *   [RadarAppState.pendingMrcdCameraSuggestions] and returns `null` (never silently auto-mutes).
     */
    private fun handleLiveMrcdCameraConfirmation(
        alert: com.example.state.UnidenAlert,
        location: Location,
        speedMph: Double,
        nowMs: Long = System.currentTimeMillis()
    ): GeoLockoutRule? {
        if (alert.isJunked || alert.isInstantOnHit) return null
        if (AutoMuteIntelligenceEngine.isRadarBandProtected(alert.band)) return null
        if (!LockoutEngine.isMrcdOrGatsoBand(alert.band)) return null
        if (!RadarAppState.isGpsLossRadarMuteActive()) {
            lastLiveMrcdRfSeenAtMs = nowMs
            if (location.latitude.isFinite() && location.longitude.isFinite()) {
                lastLiveMrcdRfPoint = LatLngPoint(location.latitude, location.longitude)
            }
            syncLiveMrcdRfTrackingAndCorroboratedPill(nowMs = nowMs, locationOverride = location)
        }

        val activeCameras = resolveMergedTrafficCamerasSnapshot(nowMs)
        if (activeCameras.isEmpty()) return null

        val headingDeg = if (location.hasBearing()) location.bearing.toDouble() else null
        val matchedCamera = TrafficCameraAlertEngine.findNearestCameraForMrcdConfirmation(
            lat = location.latitude,
            lng = location.longitude,
            headingDeg = headingDeg,
            cameras = activeCameras,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg
        ) ?: return null

        val liveEncounter = AlertEncounter(
            id = alert.id,
            lat = location.latitude,
            lng = location.longitude,
            bearingDeg = LockoutEngine.resolveEffectiveHeadingDeg(speedMph, headingDeg, lastValidHeadingDeg),
            roadName = RadarAppState.currentRoadName.value
                ?: RadarAppState.navStepPreview.value?.roadName
                ?: lastKnownStreet,
            band = alert.band,
            frequencyGhz = alert.frequencyGhz,
            initialBars = alert.signalBars,
            peakBars = alert.signalBars,
            maxBars = alert.maxBars,
            isInstantOn = alert.isInstantOnHit,
            direction = alert.direction,
            endDirection = alert.direction,
            speedMph = speedMph,
            speedLimitMph = RadarAppState.speedLimitMph.value,
            startedAtMs = nowMs,
            endedAtMs = nowMs,
            tripSessionId = currentTripSessionId,
            frequencyMhz = alert.frequencyMhz,
            isJunked = alert.isJunked
        )

        val result = AutoMuteIntelligenceEngine.evaluateMrcdCameraConfirmation(
            encounter = liveEncounter,
            cachedCameras = listOf(matchedCamera),
            existingLockouts = cachedLockoutRules,
            existingZones = cachedAutoMuteZones,
            rejectedSuggestions = cachedRejectedSuggestions,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg,
            nowMs = nowMs
        )

        val confirmedZoneId = result.updatedZone?.id ?: result.updatedLockout?.id
        if (confirmedZoneId != null) {
            if (lastMrcdConfirmPersistByZoneMs.tryAcquire(
                    key = confirmedZoneId,
                    nowMs = nowMs,
                    cooldownMs = MRCD_CONFIRM_PERSIST_COOLDOWN_MS
                )
            ) {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        alertDbRepository.markAutoMuteZoneMrcdConfirmed(
                            zoneId = confirmedZoneId,
                            linkedCameraId = matchedCamera.id,
                            matchedAtMs = nowMs
                        )
                    }
                }
                RadarAppState.appendLog(
                    "MRCD CAMERA",
                    "Confirmed fixed-camera ${alert.band.displayName} lockout at ${matchedCamera.roadName.ifBlank { matchedCamera.type.label }}"
                )
            }
            result.updatedLockout?.let { updatedRule ->
                cachedLockoutRules = cachedLockoutRules.map { if (it.id == updatedRule.id) updatedRule else it }
            }
            result.updatedZone?.let { updatedZone ->
                cachedAutoMuteZones = cachedAutoMuteZones.map { if (it.id == updatedZone.id) updatedZone else it }
            }
            return result.updatedLockout ?: result.updatedZone?.toGeoLockoutRule()
        }

        result.fastTrackSuggestion?.let { suggestion ->
            RadarAppState.upsertPendingMrcdCameraSuggestion(suggestion)
            if (lastMrcdSuggestionLogByKeyMs.tryAcquire(
                    key = suggestion.id,
                    nowMs = nowMs,
                    cooldownMs = MRCD_SUGGESTION_LOG_COOLDOWN_MS
                )
            ) {
                RadarAppState.appendLog(
                    "MRCD CAMERA",
                    "Confirmed fixed-camera ${alert.band.displayName} near ${matchedCamera.roadName.ifBlank { matchedCamera.type.label }} — approval suggestion ready (not auto-muted)"
                )
            }
        }
        return null
    }

    private fun handleCompletedEncounter(encounter: AlertEncounter) {
        if (encounter.isBsmFlagged || encounter.isJunked || encounter.isMovingFollowSource) {
            val miles = encounter.travelDistanceMeters / 1609.344
            val tag = if (encounter.isBsmFlagged || encounter.isJunked) "BSM FILTER" else "PACE FILTER"
            RadarAppState.appendLog(
                tag,
                "Dropped moving/BSM ${encounter.band.displayName} session (${String.format(Locale.US, "%.2f", miles)} mi)"
            )
            return
        }

        val mrcdConfirmation = if (!AutoMuteIntelligenceEngine.isRadarBandProtected(encounter.band) &&
            LockoutEngine.isMrcdOrGatsoBand(encounter.band)
        ) {
            val activeCameras = resolveMergedTrafficCamerasSnapshot()
            val matchedCamera = TrafficCameraAlertEngine.findNearestCameraForMrcdConfirmation(
                lat = encounter.lat,
                lng = encounter.lng,
                headingDeg = encounter.bearingDeg,
                cameras = activeCameras,
                speedMph = encounter.speedMph.takeIf { it > 0.0 },
                lastValidHeadingDeg = lastValidHeadingDeg
            )
            if (matchedCamera != null) {
                AutoMuteIntelligenceEngine.evaluateMrcdCameraConfirmation(
                    encounter = encounter,
                    cachedCameras = listOf(matchedCamera),
                    existingLockouts = cachedLockoutRules,
                    existingZones = cachedAutoMuteZones,
                    rejectedSuggestions = cachedRejectedSuggestions,
                    speedMph = encounter.speedMph.takeIf { it > 0.0 },
                    lastValidHeadingDeg = lastValidHeadingDeg,
                    nowMs = encounter.endedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                )
            } else {
                null
            }
        } else {
            null
        }
        val effectiveEncounter = mrcdConfirmation?.encounter ?: encounter

        val confirmedZoneId = mrcdConfirmation?.updatedZone?.id ?: mrcdConfirmation?.updatedLockout?.id
        val confirmedCameraId = mrcdConfirmation?.matchedCamera?.id
        if (confirmedZoneId != null && confirmedCameraId != null) {
            mrcdConfirmation?.updatedLockout?.let { updatedRule ->
                cachedLockoutRules = cachedLockoutRules.map { if (it.id == updatedRule.id) updatedRule else it }
            }
            mrcdConfirmation?.updatedZone?.let { updatedZone ->
                cachedAutoMuteZones = cachedAutoMuteZones.map { if (it.id == updatedZone.id) updatedZone else it }
            }
            serviceScope.launch(Dispatchers.IO) {
                runCatching {
                    alertDbRepository.markAutoMuteZoneMrcdConfirmed(
                        zoneId = confirmedZoneId,
                        linkedCameraId = confirmedCameraId,
                        matchedAtMs = effectiveEncounter.endedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                    )
                }
            }
            return
        }

        val matchedZone = AutoMuteIntelligenceEngine.findMatchingRadarEncounterMuteZone(
            effectiveEncounter,
            cachedAutoMuteZones
        )
        if (matchedZone != null) {
            if (confirmedCameraId != null && !AutoMuteIntelligenceEngine.isRadarBandProtected(effectiveEncounter.band)) {
                val updatedZone = matchedZone.copy(
                    mrcdConfirmed = true,
                    linkedCameraId = matchedZone.linkedCameraId ?: confirmedCameraId,
                    hitCount = matchedZone.hitCount.coerceAtLeast(1) + 1
                )
                cachedAutoMuteZones = cachedAutoMuteZones.map { if (it.id == updatedZone.id) updatedZone else it }
                cachedLockoutRules = cachedLockoutRules.map { rule ->
                    if (rule.id == updatedZone.id) updatedZone.toGeoLockoutRule() ?: rule else rule
                }
            }
            serviceScope.launch(Dispatchers.IO) {
                runCatching {
                    if (confirmedCameraId != null && !AutoMuteIntelligenceEngine.isRadarBandProtected(effectiveEncounter.band)) {
                        alertDbRepository.markAutoMuteZoneMrcdConfirmed(
                            zoneId = matchedZone.id,
                            linkedCameraId = confirmedCameraId,
                            matchedAtMs = effectiveEncounter.endedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                        )
                    } else {
                        alertDbRepository.touchAutoMuteZoneMatched(matchedZone.id)
                    }
                }
            }
            return
        }

        mrcdConfirmation?.fastTrackSuggestion?.let { suggestion ->
            RadarAppState.upsertPendingMrcdCameraSuggestion(suggestion)
            RadarAppState.appendLog(
                "MRCD CAMERA",
                "Fixed-camera ${effectiveEncounter.band.displayName} confirmed at ${suggestion.roadName} — ready for user approval"
            )
        }

        serviceScope.launch(Dispatchers.IO) {
            alertDbRepository.recordRadarEncounter(effectiveEncounter)
            val currentSettings = RadarAppState.settings.value
            val activeMode = RadarAppState.driverMode.value
            if (currentSettings.autoLockoutsEnabled &&
                LockoutEngine.isEligibleForAutoLockout(effectiveEncounter.band)
            ) {
                val effectiveFreqMhz = effectiveEncounter.frequencyMhz
                    ?: com.example.state.Bogey.normalizeGhzToMhz(effectiveEncounter.frequencyGhz)
                val anchorStorageKey = "${effectiveEncounter.band.name}:${effectiveFreqMhz ?: "any"}"
                val nowPassMs = effectiveEncounter.endedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                val currentOdoMeters = autoLockoutOdometerMeters
                val currentSpeedNowMph = RadarAppState.currentSpeedMph.value
                val effectiveRadiusMeters = DriverModeSilo
                    .effectiveDefaultLockoutRadiusMeters(activeMode, currentSettings)
                    .toDouble()
                val effectiveHeadingConeDeg = DriverModeSilo
                    .effectiveDefaultLockoutHeadingConeDeg(activeMode, currentSettings)
                    .toDouble()
                val learnedRule = synchronized(lockoutCandidates) {
                    val matchedMovementEntry = findMatchingAutoLockoutMovementRecord(
                        records = autoLockoutPassMovementBySignature,
                        band = effectiveEncounter.band,
                        frequencyMhz = effectiveFreqMhz,
                        frequencyGhz = effectiveEncounter.frequencyGhz
                    )
                    val previousPass = matchedMovementEntry?.second
                    val hasMoved = hasGenuineVehicleMovementForAutoLockout(
                        encounterLat = effectiveEncounter.lat,
                        encounterLng = effectiveEncounter.lng,
                        encounterSpeedMph = effectiveEncounter.speedMph,
                        encounterTravelDistanceMeters = effectiveEncounter.travelDistanceMeters,
                        currentSpeedMph = currentSpeedNowMph,
                        currentOdometerMeters = currentOdoMeters,
                        previousPass = previousPass
                    )
                    if (!hasMoved) {
                        RadarAppState.appendLog(
                            "AUTO-LOCKOUT",
                            "Skipped stationary ${effectiveEncounter.band.displayName} candidate pass (< ${AUTO_LOCKOUT_MIN_MOVEMENT_SPEED_MPH.toInt()} mph / < ${AUTO_LOCKOUT_MIN_DISPLACEMENT_METERS.toInt()} m movement)"
                        )
                        null
                    } else {
                        val learned = LockoutEngine.recordCandidatePass(
                            candidates = lockoutCandidates,
                            lat = effectiveEncounter.lat,
                            lng = effectiveEncounter.lng,
                            band = effectiveEncounter.band,
                            frequencyGhz = effectiveEncounter.frequencyGhz,
                            frequencyMhz = effectiveFreqMhz,
                            isJunked = effectiveEncounter.isJunked,
                            bearingDeg = effectiveEncounter.bearingDeg,
                            capabilities = RadarAppState.activeDetectorCapabilities.value,
                            roadName = effectiveEncounter.roadName,
                            sabreCorroborated = effectiveEncounter.sabreCorroborated,
                            existingRules = cachedLockoutRules,
                            requiredPassCount = currentSettings.autoLockoutPassCount,
                            nowMs = effectiveEncounter.endedAtMs,
                            defaultRadiusMeters = effectiveRadiusMeters,
                            headingToleranceDeg = effectiveHeadingConeDeg
                        )
                        if (shouldUpdateAutoLockoutMovementAnchor(
                                previousPass = previousPass,
                                learnedRulePresent = learned != null,
                                nowPassMs = nowPassMs
                            )
                        ) {
                            putBoundedAutoLockoutMovementRecord(
                                records = autoLockoutPassMovementBySignature,
                                anchorStorageKey = anchorStorageKey,
                                record = AutoLockoutPassMovementRecord(
                                    lat = effectiveEncounter.lat,
                                    lng = effectiveEncounter.lng,
                                    odometerMeters = currentOdoMeters,
                                    recordedAtMs = nowPassMs,
                                    band = effectiveEncounter.band,
                                    frequencyMhz = effectiveFreqMhz
                                ),
                                matchedOldKey = matchedMovementEntry?.first
                            )
                        }
                        learned
                    }
                }
                if (learnedRule != null) {
                    alertDbRepository.saveGeoLockoutRule(learnedRule, AutoMuteOrigin.LIVE_LOCKOUT)
                    adapterCoordinator.dispatchHardwareMuteMemoryIfEligible(
                        band = learnedRule.band,
                        frequencyGhz = learnedRule.frequencyGhz,
                        sourceLabel = "auto-lockout ${learnedRule.passCount} passes"
                    )
                    RadarAppState.appendLog(
                        "AUTO-LOCKOUT",
                        "Auto-locked ${learnedRule.band.displayName} after ${learnedRule.passCount} consistent passes"
                    )
                }
            }
            if (!effectiveEncounter.aiTagged && !effectiveEncounter.excludedWeakSignal) {
                triggerAiEncounterTagging(forceAll = false)
            }
        }
    }

    private fun triggerAiEncounterTagging(forceAll: Boolean) {
        if (aiTaggingJob?.isActive == true) return
        aiTaggingJob = serviceScope.launch {
            classifyUntaggedEncountersWithAi(forceAll = forceAll)
        }
    }

    private suspend fun classifyUntaggedEncountersWithAi(forceAll: Boolean) {
        val current = cachedEncounters.ifEmpty {
            runCatching { alertDbRepository.rollingRadarEncountersFlow.first() }.getOrDefault(emptyList())
        }
        val targets = if (forceAll) {
            current.filter { !it.aiTagged }.ifEmpty { current.take(8) }
        } else {
            current.filter { !it.aiTagged }.take(6)
        }
        if (targets.isEmpty()) return

        RadarAppState.setTaggingEncounters(true)
        RadarAppState.recordAiTriageAnalyzing(true)
        val startedMs = SystemClock.elapsedRealtime()
        try {
            val results = RadarAiRepository.classifyAlertEncounters(targets, current)
            RadarAppState.recordAiTriageResult(latencyMs = SystemClock.elapsedRealtime() - startedMs)
            val resultMap = results.associateBy { it.encounterId }
            val updated = targets.mapNotNull { enc ->
                val res = resultMap[enc.id] ?: return@mapNotNull null
                enc.copy(
                    tags = res.tags,
                    aiConfidence = res.confidence,
                    aiExplanation = res.explanation,
                    aiTagged = true
                )
            }
            if (updated.isNotEmpty()) {
                alertDbRepository.updateRadarEncounters(updated)
                RadarAppState.appendLog("AI TAG", "Tagged ${updated.size} radar encounter(s) on heat map")
            }
        } catch (err: com.example.ai.MissingGeminiApiKeyException) {
            val safeMsg = err.message ?: "Gemini API key not configured"
            RadarAppState.recordAiTriageResult(
                latencyMs = SystemClock.elapsedRealtime() - startedMs,
                errorMessage = safeMsg
            )
            RadarAppState.appendLog("AI TAG", "AI class tagging skipped: $safeMsg")
        } catch (err: Exception) {
            val safeMsg = com.example.service.ApiKeyVault.redactSecrets(err.localizedMessage ?: "offline")
            RadarAppState.recordAiTriageResult(
                latencyMs = SystemClock.elapsedRealtime() - startedMs,
                errorMessage = safeMsg
            )
            RadarAppState.appendLog("AI TAG", "AI class tagging skipped: $safeMsg")
        } finally {
            RadarAppState.setTaggingEncounters(false)
        }
    }

    private fun lockoutCurrentAlertManually() {
        val alert = RadarAppState.activeRadarAlert.value
        val loc = RadarAppState.currentLocation.value
        if (alert == null || loc == null) {
            RadarAppState.appendLog("LOCKOUT", "Active alert + GPS fix required for manual lockout", isWarning = true)
            return
        }
        if (!LockoutEngine.isEligibleForGeofenceMute(alert.band)) {
            RadarAppState.appendLog("LOCKOUT", "Ka/Laser alerts cannot be locked out for safety", isWarning = true)
            return
        }
        val capabilities = RadarAppState.activeDetectorCapabilities.value
        val alreadyLocked = LockoutEngine.findMatchingLockout(
            alert = alert,
            location = loc,
            lockouts = cachedLockoutRules,
            capabilities = capabilities,
            speedMph = RadarAppState.currentSpeedMph.value
        ) != null
        if (alreadyLocked) {
            adapterCoordinator.dispatchHardwareMuteMemoryIfEligible(
                band = alert.band,
                frequencyGhz = alert.frequencyGhz,
                sourceLabel = "manual lockout"
            )
            if (!alert.isMuted) adapterCoordinator.sendMuteCommand()
            RadarAppState.appendLog("LOCKOUT", "${alert.band.displayName} ${alert.formattedFrequency()} is already locked out here")
            return
        }
        val currentSettings = RadarAppState.settings.value
        val activeMode = RadarAppState.driverMode.value
        val effectiveRadiusMeters = DriverModeSilo
            .effectiveDefaultLockoutRadiusMeters(activeMode, currentSettings)
            .toDouble()
        val effectiveHeadingConeDeg = DriverModeSilo
            .effectiveDefaultLockoutHeadingConeDeg(activeMode, currentSettings)
            .toDouble()
        val useDirectionalHeading = capabilities.supportsArrows && alert.direction != com.example.state.RadarDirection.UNKNOWN
        val bearing = if (useDirectionalHeading) {
            loc.takeIf { it.hasBearing() }?.bearing?.toDouble()
        } else {
            null
        }
        val isMrcd = alert.band == RadarBand.MRCD
        val rule = GeoLockoutRule(
            id = java.util.UUID.randomUUID().toString(),
            lat = loc.latitude,
            lng = loc.longitude,
            radiusMeters = effectiveRadiusMeters,
            band = alert.band,
            frequencyGhz = alert.frequencyGhz,
            frequencyMhz = alert.frequencyMhz,
            frequencyToleranceGhz = if (isMrcd) AutoMuteIntelligenceEngine.MRCD_FREQ_TOLERANCE_GHZ else LockoutEngine.DEFAULT_FREQ_TOLERANCE_GHZ,
            bearingDeg = bearing,
            headingToleranceDeg = effectiveHeadingConeDeg,
            matchHeading = bearing != null,
            roadName = RadarAppState.navStepPreview.value?.roadName.orEmpty(),
            isAutoLearned = false,
            passCount = 1,
            enabled = true
        )
        serviceScope.launch(Dispatchers.IO) {
            alertDbRepository.saveGeoLockoutRule(rule, AutoMuteOrigin.LIVE_LOCKOUT)
            RadarAppState.appendLog("LOCKOUT", "Saved manual geofence mute for ${alert.band.displayName} ${alert.formattedFrequency()}")
        }
        adapterCoordinator.dispatchHardwareMuteMemoryIfEligible(
            band = alert.band,
            frequencyGhz = alert.frequencyGhz,
            sourceLabel = "manual lockout"
        )
        if (!alert.isMuted) {
            adapterCoordinator.sendMuteCommand()
        }
    }

    /**
     * Phase 7 Step 7.3: Evaluates saved GPS lockouts strictly against current vehicle position
     * (radius) and directional heading cone when NO BLE detector is connected (STANDALONE_GPS mode).
     * When entering a valid matching lockout zone:
     * - Suppresses phone threat audio/chimes for that known false zone.
     * - Publishes a calm, muted-contrast StandaloneLockoutCue pill for both Android Auto and Phone Cockpit.
     * - Auto-clears immediately upon exiting the lockout radius, turning outside the heading cone, or connecting BLE.
     */
    private fun evaluateAndPublishStandaloneLockoutCue(
        location: Location? = RadarAppState.currentLocation.value
    ) {
        val connState = RadarAppState.unidenConnectionState.value
        val sessionMode = RadarAppState.detectorSessionMode.value
        val settings = RadarAppState.settings.value
        // Suppress standalone lockout footer banner completely whenever a BLE detector is paired
        // or active (including transient BLE reconnects / scanning / error grace windows). Show ONLY
        // during true STANDALONE_GPS sessions with no paired BLE detector.
        val hasPairedOrActiveBleDetector = isStandaloneLockoutSuppressedByBleState(
            connState = connState,
            sessionMode = sessionMode,
            wasDetectorConnectedThisSession = RadarAppState.wasDetectorConnectedThisSession.value,
            adapterState = RadarAppState.detectorAdapterState.value,
            preferredR8Address = settings.preferredR8Address,
            lastPairedBleUuid = settings.lastPairedBleUuid,
            pairedDevices = RadarAppState.pairedDevices.value
        )

        val cue = LockoutEngine.evaluateStandaloneGpsLockoutCue(
            location = location,
            vehicleHeadingDeg = location?.takeIf { it.hasBearing() }?.bearing?.toDouble(),
            settings = settings,
            isBleDetectorConnected = hasPairedOrActiveBleDetector,
            autoMuteZones = cachedAutoMuteZones,
            lockoutRules = cachedLockoutRules,
            speedMph = RadarAppState.currentSpeedMph.value
        )
        val previousCue = RadarAppState.activeStandaloneLockoutCue.value
        if (cue != null && previousCue?.zoneId != cue.zoneId) {
            audioManager.silenceRadarSpeech()
            RadarAppState.appendLog(
                "LOCKOUT CUE",
                "Entered known lockout zone (${cue.band.displayName}) in STANDALONE_GPS mode — phone chimes muted"
            )
        }
        RadarAppState.updateActiveStandaloneLockoutCue(cue)
    }

    /**
     * Continuously tracks recorded radar heatmap hotspots ahead within 0.5 miles (2,640 ft)
     * and publishes live distance-in-feet telemetry for the silent flashing HUD banner.
     * All audio/voice announcements for heatmap hotspots are strictly disabled.
     */
    private fun evaluatePredictiveHotspots(location: Location) {
        val clusters = cachedClusters
        if (clusters.isEmpty()) {
            RadarAppState.updateActiveHotspotAlert(null)
            return
        }
        val routePoints = RadarAppState.routePoints.value
        val bearingDeg = location.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val nowMs = System.currentTimeMillis()
        val dismissedHotspots = RadarAppState.dismissedHotspotIds.value
        val upcoming = HeatmapClusterEngine.findUpcomingThreatClusters(
            carLocation = LatLngPoint(location.latitude, location.longitude),
            routePoints = routePoints,
            clusters = clusters,
            lookaheadMiles = 0.5, // 2,640 ft ahead
            bearingDeg = bearingDeg
        ).firstOrNull { (cluster, distMi) ->
            if (cluster.dominantBand == RadarBand.UNKNOWN) return@firstOrNull false
            val hotspotId = "hotspot_${cluster.id}"
            hotspotId !in dismissedHotspots &&
                !passedAlertTracker.updateAndCheckPassed(
                    alertId = hotspotId,
                    distanceMeters = distMi * 1609.344,
                    isAhead = true,
                    nowMs = nowMs
                )
        }

        if (upcoming == null) {
            RadarAppState.updateActiveHotspotAlert(null)
            return
        }

        val distanceMeters = (upcoming.second * 1609.344).coerceAtLeast(0.0)
        val alert = com.example.state.UpcomingHotspotAlert(
            cluster = upcoming.first,
            distanceMeters = distanceMeters
        )
        RadarAppState.updateActiveHotspotAlert(alert)

        // Log once per cluster approach window (zero audio / zero TTS)
        val shouldLogHotspotNow = synchronized(hotspotAnnounceLock) {
            if (shouldAnnounceHotspot(
                    lastAnnouncedId = lastHotspotAnnouncedId,
                    lastAnnouncedAtMs = lastHotspotAnnouncedAtMs,
                    hotspotId = upcoming.first.id,
                    nowMs = nowMs
                )
            ) {
                lastHotspotAnnouncedId = upcoming.first.id
                lastHotspotAnnouncedAtMs = nowMs
                true
            } else {
                false
            }
        }
        if (shouldLogHotspotNow) {
            val c = upcoming.first
            val validFreqGhz = com.example.state.sanitizeFrequencyGhzForBand(c.dominantBand, c.dominantFrequencyGhz)
            val freqHint = validFreqGhz?.let { String.format(Locale.US, " %.1f GHz", it) }.orEmpty()
            val msg = "Hotspot ahead (${alert.distanceFeet} ft): ${c.dominantBand.displayName}$freqHint on ${c.roadName} (${c.encounterCount} prior)"
            RadarAppState.appendLog("HEATMAP", msg, isWarning = true)
        }
    }

    private fun finishCurrentTripSession(forceSave: Boolean): com.example.state.TripSummary? {
        val settings = RadarAppState.settings.value
        val activeProfile = RadarAppState.activeVehicleProfile.value
        val (vehicleId, vehicleName) = if (!activeProfile.isStandaloneDefault) {
            com.example.state.PerformanceRunRecord.resolveTag(
                vehicleId = activeProfile.id,
                vehicleName = activeProfile.displayName
            )
        } else {
            com.example.state.PerformanceRunRecord.UNASSIGNED_VEHICLE_ID to
                com.example.state.PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME
        }
        val liveBucket = telemetryGaugeTracker.snapshot().liveBucket
        val hasGForce = liveBucket.hasGForceData
        val hasAlt = liveBucket.hasAltimeterData
        val evBatteryUsedPercent = RadarAppState.consumeCompletedTripEvBatteryUsedPercent()
        return tripTracker.finishSession(
            forceSave = forceSave,
            minDistanceMiles = settings.minTripDistanceMiles.toDouble(),
            minDurationMinutes = settings.minTripDurationMinutes,
            vehicleId = vehicleId,
            vehicleName = vehicleName,
            peakCombinedG = if (hasGForce) liveBucket.peakCombinedG else null,
            peakLateralG = if (hasGForce) liveBucket.peakLateralG else null,
            peakAccelG = if (hasGForce) liveBucket.peakAccelG else null,
            peakBrakeG = if (hasGForce) liveBucket.peakBrakeG else null,
            elevationGainMeters = if (hasAlt) liveBucket.totalClimbMeters else null,
            elevationLossMeters = if (hasAlt) liveBucket.totalDescentMeters else null,
            evBatteryUsedPercent = evBatteryUsedPercent
        )
    }

    private fun saveCurrentTripAndRestart(forceSave: Boolean) {
        if (RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        val summary = finishCurrentTripSession(forceSave = forceSave)
        currentTripSessionId = UUID.randomUUID().toString()
        val isDestinationArrivalRollover = !explicitTripEndPending &&
            (RadarAppState.tripCompleted.value || RadarAppState.completedTripSummary.value != null)
        explicitTripEndPending = false
        if (isDestinationArrivalRollover) {
            // Roll over breadcrumbTripSessionId cleanly on destination arrival so post-arrival
            // fixes never bleed into the completed trip's breadcrumb session, while preserving
            // the stationary cutoff tracker for post-arrival idle shutdown.
            arrivalBreadcrumbCutoffJob?.cancel()
            arrivalBreadcrumbCutoffJob = null
            clearPendingBreadcrumbQueue()
            val nowMs = System.currentTimeMillis()
            breadcrumbRepository.markDestinationApproached(nowMs)
            breadcrumbTripSessionId = currentTripSessionId
            evaluatePostArrivalBreadcrumbCutoff(RadarAppState.currentSpeedMph.value, nowMs)
            if (breadcrumbRepository.isAwaitingArrivalCutoff()) {
                startArrivalBreadcrumbCutoffWatcher()
            }
        } else {
            arrivalBreadcrumbCutoffJob?.cancel()
            arrivalBreadcrumbCutoffJob = null
            clearPendingBreadcrumbQueue()
            breadcrumbRepository.markTripExplicitlyEnded()
            breadcrumbTripSessionId = currentTripSessionId
        }
        // Retain completed trip Performance readouts and trip-based metrics until a new trip starts
        performanceEngine.markTripStopped()
        RadarAppState.updatePerformanceSummary(performanceEngine.buildSummary())
        tripTracker.holdCurrentTripUntilNextStart()
        unidenCoordinator.startNewTripSession()
        lastLiveMrcdRfSeenAtMs = 0L
        lastLiveMrcdRfPoint = null
        RadarAppState.updateCorroboratedRlcPillActive(false)
        RadarAppState.updateActiveTrip(tripTracker.snapshot())
        if (summary != null) {
            val activeOverlay = RadarAppState.completedTripSummary.value
            val resolvedEvUsedPct = summary.evBatteryUsedPercent ?: activeOverlay?.evBatteryUsedPercent
            val summaryToPersist = if (resolvedEvUsedPct != summary.evBatteryUsedPercent) {
                summary.copy(evBatteryUsedPercent = resolvedEvUsedPct)
            } else {
                summary
            }
            if (activeOverlay != null) {
                val mergedRoute = if (summaryToPersist.completedRoutePoints.size >= 2) {
                    summaryToPersist.completedRoutePoints
                } else {
                    activeOverlay.completedRoutePoints
                }
                val mergedPins = if (summaryToPersist.encounterPins.isNotEmpty()) {
                    summaryToPersist.encounterPins
                } else {
                    activeOverlay.encounterPins
                }
                RadarAppState.publishCompletedTripSummary(
                    summaryToPersist.copy(
                        destinationName = summaryToPersist.destinationName ?: activeOverlay.destinationName,
                        completedRoutePoints = mergedRoute,
                        encounterPins = mergedPins,
                        originPoint = summaryToPersist.originPoint ?: activeOverlay.originPoint ?: mergedRoute.firstOrNull(),
                        destinationPoint = activeOverlay.destinationPoint ?: summaryToPersist.destinationPoint ?: mergedRoute.lastOrNull(),
                        evBatteryUsedPercent = resolvedEvUsedPct
                    )
                )
            }
            val activeProfileForEv = RadarAppState.activeVehicleProfile.value
            val hwIsElectricForEv = RadarAppState.carHardwareIsElectric.value
            val endEvSocForEv = RadarAppState.evTelemetryState.value.batteryPercent
            serviceScope.launch(Dispatchers.IO) {
                tripSummaryStore.saveTrip(summaryToPersist)
                if (activeProfileForEv.isResolvedElectricVehicle(hwIsElectricForEv)) {
                    val updatedRolling = com.example.state.EvRangeEstimator.updateRollingEfficiencyFromCompletedTrip(
                        previousRolling = activeProfileForEv.evRollingMilesPerPercent,
                        distanceMiles = summaryToPersist.distanceMiles,
                        evBatteryUsedPercent = summaryToPersist.evBatteryUsedPercent
                    )
                    if (updatedRolling != null || endEvSocForEv != null) {
                        runCatching {
                            settingsStore.updateVehicleEvLearningState(
                                profileId = activeProfileForEv.id,
                                rollingMilesPerPercent = updatedRolling,
                                lastKnownBatteryPercent = endEvSocForEv,
                                updatedAtMs = System.currentTimeMillis(),
                                carHardwareIsElectric = hwIsElectricForEv
                            )
                        }
                    }
                }
                RadarAppState.appendLog(
                    "TRIP",
                    "Saved trip (${summaryToPersist.displayVehicleName}): ${String.format(Locale.US, "%.1f mi", summaryToPersist.distanceMiles)}, avg ${summaryToPersist.averageSpeedMph.toInt()} mph, ${summaryToPersist.alertedSpeedTrapsEncountered} speed traps"
                )
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isShuttingDown = true
        unidenCoordinator.forceFlush()?.let { pending ->
            if (AutoMuteIntelligenceEngine.findMatchingRadarEncounterMuteZone(pending, cachedAutoMuteZones) == null) {
                CoroutineScope(NonCancellable + Dispatchers.IO).launch {
                    runCatching { alertDbRepository.recordRadarEncounter(pending) }
                }
            }
        }
        val summary = finishCurrentTripSession(forceSave = false)
        if (summary != null) {
            CoroutineScope(NonCancellable + Dispatchers.IO).launch {
                runCatching { tripSummaryStore.saveTrip(summary) }
            }
        }
        RadarAppState.updateActiveTrip(com.example.state.ActiveTripTelemetry())
        RadarAppState.updateSpeedLimitMph(null)
        RadarAppState.updateCurrentRoadName(null)
        RadarAppState.setCommandCollectorAttached(false)
        RadarAppState.setServiceRunning(false)
        pollingCoordinator.cancelAll()
        aiTaggingJob?.cancel()
        gpsWatchdogJob?.cancel()
        deadReckoningJob?.cancel()
        drReconcileJob?.cancel()
        imuMotionTracker.stop()
        telemetryGaugeWatchdogJob?.cancel()
        telemetryGaugeWatchdogJob = null
        telemetryGaugeTracker.stopSensors()
        telemetryGaugeTracker.consumeBucketsToPersist(force = true)?.let { (t1, t2) ->
            telemetryLogRepository.enqueueTripPeakMetadata(
                trip1 = t1,
                trip2 = t2,
                windows = telemetryGaugeTracker.currentTripSlotWindows()
            )
            enqueueTelemetryBucketsPersist(t1, t2, nonCancellableFlush = true)
        }
        CoroutineScope(NonCancellable + Dispatchers.IO).launch {
            runCatching { telemetryLogRepository.shutdown() }
            runCatching { MapTileCacheManager.persistCountersNow() }
        }
        val dirtyGpsToFlush = synchronized(gpsPersistLock) {
            val pending = dirtyUnpersistedGpsFix
            dirtyUnpersistedGpsFix = null
            if (pending != null) {
                lastDiskPersistedGpsLat = pending.first
                lastDiskPersistedGpsLng = pending.second
                lastDiskPersistElapsedMs = SystemClock.elapsedRealtime()
            }
            pending
        }
        if (dirtyGpsToFlush != null && ::settingsStore.isInitialized) {
            CoroutineScope(NonCancellable + Dispatchers.IO).launch {
                runCatching {
                    settingsStore.saveLastValidGpsFix(dirtyGpsToFlush.first, dirtyGpsToFlush.second)
                }
            }
        }
        deadReckoningEngine.reset()
        RadarAppState.updateDeadReckoningState(com.example.state.DeadReckoningState())
        arrivalBreadcrumbCutoffJob?.cancel()
        arrivalBreadcrumbCutoffJob = null
        breadcrumbRefreshJob?.cancel()
        clearPendingBreadcrumbQueue()
        cameraRefreshJob?.cancel()
        cameraRefreshJob = null
        roadControlTickJob?.cancel()
        roadControlTickJob = null
        dropPendingIgnoredStopSignsPersist()
        ignoredStopSignsPersistJob?.cancel()
        ignoredStopSignsPersistJob = null
        roadControlRecomputeJob?.cancel()
        roadControlRecomputeJob = null
        lastRoadControlEvalAtMs = 0L
        mergedTrafficCamerasMemo = null
        synchronized(idea01RecomputeLock) {
            idea01PromotionRecomputeJob?.cancel()
            idea01PromotionRecomputeJob = null
            idea01TrailingDelayJob?.cancel()
            idea01TrailingDelayJob = null
            idea01RecomputeInFlight = false
            idea01RecomputePendingTrailing = false
            idea01RecomputeLastStartedAtMs = 0L
        }
        synchronized(serviceRouteProjectionLock) {
            activeServiceRouteProjectionCache = null
        }
        lastThreatSegmentsSig = 0L
        lastThreatSegmentsRouteRef = null
        lastActiveOrArrivedDestinationPoint = null
        synchronized(garageMuteDiagnosticLogLock) {
            garageMuteDiagnosticLastEmitByKey.clear()
        }
        roadControlOsmRefreshJob?.cancel()
        roadControlOsmRefreshJob = null
        roadControlOsmRefreshIsManual = false
        if (SettingsStore.roadControlCacheSyncState.value.isSyncing) {
            SettingsStore.updateRoadControlCacheSyncState { it.copy(isSyncing = false) }
        }
        residentialGeocodeJob?.cancel()
        residentialGeocodeJob = null
        instantMuteTimerJob?.cancel()
        gpsSignalLossMonitor.reset()
        phoneGnssSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
        carLocSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
        detectorGpsSolidLockStreak = GpsSignalLossMonitor.SolidLockSourceStreak()
        detectorGpsLostSinceMs = 0L
        lastRawPhoneGnssFixAtMs = 0L
        lastRawPhoneGnssAccuracyMeters = Float.NaN
        lastRawPhoneGnssLat = Double.NaN
        lastRawPhoneGnssLng = Double.NaN
        lastRawPhoneGnssSpeedMph = Double.NaN
        lastRawCarLocFixAtMs = 0L
        lastRawCarLocAccuracyMeters = Float.NaN
        lastSolidLockExitGatePassedAtMs = 0L
        activeGarageMuteAnchorPoint = null
        lastGarageMuteHoldoffLogAtMs = 0L
        lastGarageMuteHoldoffReasonKey = ""
        lastGarageMuteBleTxAtMs = 0L
        lastGarageMuteBleTxZoneId = null
        favoriteStreetLockState = FavoriteStreetLockState()
        garageLockedRoadName = null
        lastResolvedRoadUseTags = emptyList()
        committedStreetBearingDeg = null
        lastDebouncedActiveStepIndex = null
        lastObservedActiveNavStepIndex = null
        lastObservedActiveNavPlanRef = null
        movingParallelCandidateKey = ""
        movingParallelCandidateTicks = 0
        lastRejectedParallelStreetKey = ""
        lastTurnGeocodeResetAtMs = 0L
        streetSwitchDebouncer.reset()
        freeDriveGeocodeAnchorTracker.reset()
        lastLiveMrcdRfSeenAtMs = 0L
        lastLiveMrcdRfPoint = null
        RadarAppState.updateGpsLossMuteState(com.example.state.GpsLossMuteState())
        RadarAppState.updateLatchedMuteReason(null)
        RadarAppState.updateActiveStandaloneLockoutCue(null)
        RadarAppState.updateCorroboratedRlcPillActive(false)
        RadarAppState.updateActiveCameraAlert(null)
        lastMrcdConfirmPersistByZoneMs.clear()
        lastMrcdSuggestionLogByKeyMs.clear()
        synchronized(lockoutCandidates) {
            lockoutCandidates.clear()
            autoLockoutPassMovementBySignature.clear()
        }
        synchronized(hotspotAnnounceLock) {
            lastHotspotAnnouncedId = null
            lastHotspotAnnouncedAtMs = 0L
        }
        NavigatorHolder.onSimulatedLocationListener = null
        unregisterGnssStatusMonitor()
        locationController.stop()
        if (::vehicleProfileMonitor.isInitialized) {
            vehicleProfileMonitor.stop()
        }
        runCatching { carConnection?.type?.removeObserver(carConnectionObserver) }
        carConnection = null
        commandCollectorJob?.cancel()
        commandCollectorJob = null
        voiceCoordinator.destroy()
        unidenCoordinator.resetMuteReasonLatch()
        unidenCoordinator.cancelJobs()
        adapterCoordinator.onLaserJammerStateChanged = null
        adapterCoordinator.teardown()
        com.example.uniden.BlePacketLogger.flushToDiskNow()
        audioManager.shutdown()
        lastHealthyCarHardwareLocAtMs = 0L
        synchronized(postVehicleDisconnectLock) {
            postVehicleDisconnectAutoEndJob?.cancel()
            postVehicleDisconnectAutoEndJob = null
            trackedPostDisconnectRoutePlaceId = null
            hadVehicleTransportForActiveRoute = false
            postVehicleDisconnectSinceMs = null
            hasAutoEndedCurrentPostDisconnectWindow = false
        }
        NavigatorHolder.updatePostVehicleDisconnectState(false)
        NavigatorHolder.shutdownOfflineReturnRoutePrefetch()
        NavigatorHolder.cleanup()
        serviceScope.cancel()
        CoroutineScope(NonCancellable + Dispatchers.IO).launch {
            runCatching { AppActivityLogger.flushPending() }
        }
        super.onDestroy()
    }

    private fun maybePersistValidGpsFix(location: Location) {
        if (RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        if (!MachEHeadlightController.isValidGpsFix(location)) return
        val lat = location.latitude
        val lng = location.longitude
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val persistToDisk: Boolean
        synchronized(gpsPersistLock) {
            val prevLat = lastPersistedGpsLat
            val prevLng = lastPersistedGpsLng
            val movedEnough = if (prevLat == null || prevLng == null) {
                true
            } else {
                AheadFilter.haversineMeters(
                    LatLngPoint(prevLat, prevLng),
                    LatLngPoint(lat, lng)
                ) >= GPS_MEMORY_UPDATE_MIN_DISTANCE_METERS
            }
            if (!movedEnough) return
            lastPersistedGpsLat = lat
            lastPersistedGpsLng = lng
            persistToDisk = shouldPersistLastValidGpsFixToDisk(
                prevDiskLat = lastDiskPersistedGpsLat,
                prevDiskLng = lastDiskPersistedGpsLng,
                prevDiskPersistElapsedMs = lastDiskPersistElapsedMs,
                newLat = lat,
                newLng = lng,
                nowElapsedMs = nowElapsedMs
            )
            if (persistToDisk) {
                lastDiskPersistedGpsLat = lat
                lastDiskPersistedGpsLng = lng
                lastDiskPersistElapsedMs = nowElapsedMs
                dirtyUnpersistedGpsFix = null
            } else {
                dirtyUnpersistedGpsFix = lat to lng
            }
        }
        RadarAppState.updateLastValidGpsFixInMemory(lat, lng)
        if (persistToDisk) {
            serviceScope.launch(Dispatchers.IO) {
                withContext(NonCancellable) {
                    runCatching { settingsStore.saveLastValidGpsFix(lat, lng) }
                        .onFailure {
                            synchronized(gpsPersistLock) {
                                if (dirtyUnpersistedGpsFix == null &&
                                    lastPersistedGpsLat == lat &&
                                    lastPersistedGpsLng == lng
                                ) {
                                    dirtyUnpersistedGpsFix = lat to lng
                                }
                            }
                        }
                }
            }
        }
    }
}
