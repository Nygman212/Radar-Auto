package com.example.auto

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.car.app.CarToast
import com.example.R
import com.example.audio.AlertAudioManager
import com.example.phone.RouteOverviewGeometry
import com.example.sabre.AheadFilter
import com.example.service.AddressDisplayFormatter
import com.example.service.GpsSignalLossMonitor
import com.example.service.RadarForegroundService
import com.example.service.SelfModeDriveReplayEngine
import com.example.service.TrafficCameraAlertEngine
import com.example.service.TunnelDeadReckoningEngine
import com.example.service.WzSabreBannerManager
import com.example.state.AaDisplayShapeClass
import com.example.state.AaDisplayShapeOverride
import com.example.state.AaVehicleDisplayConfig
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.ActiveCameraAlert
import com.example.state.ActiveNavigationState
import com.example.state.ActiveTelemetryGauge
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatSource
import com.example.state.ActiveThreatUiState
import com.example.state.AverageSpeedZoneState
import com.example.state.Bogey
import com.example.state.BogeyTelemetryStatus
import com.example.state.CarVerticalAnchorPreviewState
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.EvEfficiencyUnit
import com.example.state.EvRangeAlertTier
import com.example.state.EvRangeEstimator
import com.example.state.EvTelemetryState
import com.example.state.GpsLossMuteState
import com.example.state.HeatMapCluster
import com.example.state.LaserJammerState
import com.example.state.LatLngPoint
import com.example.state.MapViewTheme
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.RadarMuteReason
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.state.SettingsStore
import com.example.state.StandaloneLockoutCue
import com.example.state.TelemetrySlotMode
import com.example.state.ThreatBanner
import com.example.state.ThreatDistanceFormatter
import com.example.state.TimeDisplayFormatter
import com.example.state.TrackedBogey
import com.example.state.TrafficCameraType
import com.example.state.TrafficIncident
import com.example.state.TrafficIncidentCategory
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UpcomingHotspotAlert
import com.example.state.ViewportBoundsPx
import com.example.state.buildAaActiveVehicleKey
import com.example.state.resolveBandForFrequencyMhz
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import org.osmdroid.views.MapView
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Cohesive HUD view inflation, viewport-metrics layout/anchoring, collision clamping, overlay
 * update binding, and touch hit-testing helper extracted from [RadarNavScreen].
 *
 * Preserves all exact v49 layout geometry (`topInset + 8.dp`, `68dp` ActionStrip clearances,
 * right-rail / bottom-pod collision clamping, and 3-tier telemetry pod policy).
 */
internal class RadarNavHudBinder(
    private val screen: RadarNavScreen
) {
    companion object {
        private val STALE_RADAR_TAG_REGEX = Regex("\\bR\\d{1,3}\\b")
        private val MULTI_BULLET_REGEX = Regex("\\s*•\\s*•\\s*")
        private val EDGE_BULLET_REGEX = Regex("\\s{2,}")
        private const val TOP_LEFT_INSET_SLIDE_DURATION_MS = 180L
        internal const val POST_SURFACE_REANCHOR_DELAY_MS = 400L
        const val SESSION_ALERT_HIDE_CUSHION_MS: Long = 6_000L
        const val SECONDARY_ALERT_CLEAR_BUFFER_MS: Long = 2_500L
        internal const val VOICE_STATUS_AUTO_DISMISS_DELAY_MS: Long = 4000L
        private const val MAX_CUSTOM_FULLSCREEN_TOP_SYSTEM_BAR_DP = 32f
        internal const val DIALOG_MIN_EDGE_PAD_DP: Float = 4f

        /**
         * Pure-JVM sanitizer stripping `**` Markdown bold tokens from HUD voice status text
         * and normalizing whitespace for single-line head-unit presentation.
         */
        internal fun sanitizeVoiceStatusText(raw: String): String =
            raw.replace("**", "")
                .replace(Regex("\\s+"), " ")
                .trim()

        /**
         * Pure-JVM formatter mapping [voiceState] to its sanitized Android Auto HUD display string,
         * or `null` when the voice status row should be hidden (`View.GONE`).
         */
        internal fun formatVoiceStatusDisplayText(voiceState: VoiceListeningState): String? =
            when (voiceState) {
                is VoiceListeningState.Listening -> {
                    val cleanedPartial = sanitizeVoiceStatusText(voiceState.partialTranscript)
                    if (cleanedPartial.isBlank()) {
                        "MIC LISTENING..."
                    } else {
                        "\"$cleanedPartial\""
                    }
                }
                is VoiceListeningState.Executed -> {
                    val cleanedFeedback = sanitizeVoiceStatusText(voiceState.feedback)
                    if (cleanedFeedback.isBlank()) null else "VOICE: $cleanedFeedback"
                }
                else -> null
            }

        /**
         * Pure-JVM AA arrival clock formatter routed through [TimeDisplayFormatter] using
         * [RadarAppState.settings] `use24HourTime` by default (matching [TurnManeuverHudView]).
         */
        internal fun formatAaArrivalClockPlain(
            arrivalEpochMillis: Long,
            use24HourTime: Boolean = RadarAppState.settings.value.use24HourTime,
            zoneId: ZoneId = ZoneId.systemDefault()
        ): String = TimeDisplayFormatter.formatClockTimePlain(
            epochMillis = arrivalEpochMillis,
            use24HourTime = use24HourTime,
            zoneId = zoneId
        )

        /**
         * Pure-JVM AA combined ETA duration and arrival clock formatter routed through
         * [TimeDisplayFormatter] using [RadarAppState.settings] `use24HourTime` by default.
         */
        internal fun formatAaEtaDurationAndArrivalPlain(
            durationSeconds: Long,
            nowEpochMillis: Long = System.currentTimeMillis(),
            use24HourTime: Boolean = RadarAppState.settings.value.use24HourTime,
            zoneId: ZoneId = ZoneId.systemDefault()
        ): String {
            val arrivalEpochMs = TimeDisplayFormatter.resolveArrivalEpochMillis(
                durationSeconds = durationSeconds,
                nowEpochMillis = nowEpochMillis
            )
            return TimeDisplayFormatter.formatEtaDurationAndClockPlain(
                durationSeconds = durationSeconds,
                arrivalEpochMillis = arrivalEpochMs,
                use24HourTime = use24HourTime,
                zoneId = zoneId
            )
        }

        /**
         * Pure-JVM AA trip timestamp formatter routed through [TimeDisplayFormatter] using
         * [RadarAppState.settings] `use24HourTime` by default.
         */
        internal fun formatAaTripTimestampPlain(
            epochMillis: Long,
            use24HourTime: Boolean = RadarAppState.settings.value.use24HourTime,
            zoneId: ZoneId = ZoneId.systemDefault()
        ): String = TimeDisplayFormatter.formatClockTimePlain(
            epochMillis = epochMillis,
            use24HourTime = use24HourTime,
            zoneId = zoneId
        )

        internal fun formatAvgZoneTopLeftText(
            avgZone: AverageSpeedZoneState,
            leadIncident: TrafficIncident?
        ): String {
            val avgInt = kotlin.math.round(avgZone.currentAverageMph).toInt()
            val recInt = kotlin.math.round(
                avgZone.recommendedExitSpeedMph ?: avgZone.speedLimitMph.toDouble()
            ).toInt()
            val base = "AVG ZONE $avgInt mph (Lim ${avgZone.speedLimitMph}) • Exit ≤ $recInt mph"
            if (leadIncident == null) return base
            val delayMin = if (leadIncident.delaySeconds >= 60) {
                " +${(leadIncident.delaySeconds + 30) / 60}m"
            } else {
                ""
            }
            return "$base • ⚠ ${leadIncident.category.shortLabel}$delayMin"
        }

        internal fun isNearActiveHeatmapZone(
            location: Location?,
            activeHotspotAlert: UpcomingHotspotAlert?,
            rfClusters: List<HeatMapCluster>,
            sabreZones: List<SabreHeatZone>,
            proximityMeters: Double = RadarNavScreen.HEATMAP_PROXIMITY_METERS
        ): Boolean {
            if (activeHotspotAlert != null) return true
            val loc = location ?: return false
            val carPt = LatLngPoint(loc.latitude, loc.longitude)
            if (rfClusters.any {
                    AheadFilter.haversineMeters(carPt, LatLngPoint(it.centerLat, it.centerLng)) <= proximityMeters
                }
            ) {
                return true
            }
            return sabreZones.any {
                AheadFilter.haversineMeters(carPt, LatLngPoint(it.centerLat, it.centerLng)) <= proximityMeters
            }
        }

        internal fun resolveCorridorStatusLevel(
            riskScore: Int,
            riskScoreEnabled: Boolean = true,
            isInHotspotZone: Boolean = false,
            activeRadarBandLabel: String? = null,
            nearestAlertLabel: String? = null,
            nearestAlertDistanceMiles: Double? = null
        ): RadarNavScreen.Companion.CorridorStatusLevel {
            if (!nearestAlertLabel.isNullOrBlank() && nearestAlertDistanceMiles != null) {
                return RadarNavScreen.Companion.CorridorStatusLevel.LIVE_ALERT
            }
            if (isInHotspotZone || !activeRadarBandLabel.isNullOrBlank()) {
                return RadarNavScreen.Companion.CorridorStatusLevel.HOTSPOT
            }
            if (!riskScoreEnabled) {
                return RadarNavScreen.Companion.CorridorStatusLevel.CLEAR
            }
            return when {
                riskScore >= 55 -> RadarNavScreen.Companion.CorridorStatusLevel.HIGH_RISK
                riskScore >= 30 -> RadarNavScreen.Companion.CorridorStatusLevel.MODERATE_RISK
                else -> RadarNavScreen.Companion.CorridorStatusLevel.CLEAR
            }
        }

        private const val STATIC_CAMERA_BANNER_DEDUP_RADIUS_METERS = 60.0

        /**
         * Pure-JVM predicate returning `true` when [activeCameraAlert] is actively deduplicated
         * by live or recent (`15 s / 150 m`) MRCD/GATSO RF so Android Auto suppresses rendering a
         * duplicate static GPS camera banner alongside the `"RLC"`-badged radar card.
         */
        internal fun shouldSuppressStaticCameraBannerForLiveMrcdRf(
            activeCameraAlert: ActiveCameraAlert?
        ): Boolean = activeCameraAlert?.suppressedByLiveMrcdRf == true

        /**
         * Pure-JVM predicate returning `true` when a static `<= 650 m` GPS camera alert should be
         * rendered on the AA hazard/camera banner slot (detector silent / not suppressed by live
         * MRCD RF, enabled in [settings], and not trip-dismissed).
         */
        internal fun shouldRenderStaticCameraBanner(
            activeCameraAlert: ActiveCameraAlert?,
            settings: RadarHudSettings = RadarHudSettings(),
            isDismissed: Boolean = false
        ): Boolean {
            val alert = activeCameraAlert ?: return false
            if (shouldSuppressStaticCameraBannerForLiveMrcdRf(alert)) return false
            if (isDismissed) return false
            if (!TrafficCameraAlertEngine.isCameraTypeEnabled(alert.camera.type, settings)) return false
            val maxMeters = TrafficCameraAlertEngine.ALERT_LOOKAHEAD_METERS.roundToInt()
            return alert.distanceMeters in 0..maxMeters
        }

        internal fun isThreatSuppressedByLiveMrcdCameraDedup(
            threat: ActiveThreatItem,
            matchedRoadAlert: RoadAlert?,
            activeCameraAlert: ActiveCameraAlert?
        ): Boolean {
            if (!shouldSuppressStaticCameraBannerForLiveMrcdRf(activeCameraAlert)) return false
            val suppressedCam = activeCameraAlert?.camera ?: return false
            if (threat.id == suppressedCam.id || "sabre_${threat.id}" == suppressedCam.id) {
                return true
            }
            if (threat.sabreAlertType == SabreAlertType.CAMERA &&
                matchedRoadAlert != null &&
                matchedRoadAlert.lat.isFinite() &&
                matchedRoadAlert.lng.isFinite() &&
                suppressedCam.lat.isFinite() &&
                suppressedCam.lng.isFinite()
            ) {
                val dist = AheadFilter.haversineMeters(
                    LatLngPoint(matchedRoadAlert.lat, matchedRoadAlert.lng),
                    LatLngPoint(suppressedCam.lat, suppressedCam.lng)
                )
                if (dist.isFinite() && dist <= STATIC_CAMERA_BANNER_DEDUP_RADIUS_METERS) {
                    return true
                }
            }
            return false
        }

        internal fun isBannerSuppressedByLiveMrcdCameraDedup(
            banner: ThreatBanner,
            matchedRoadAlert: RoadAlert?,
            activeCameraAlert: ActiveCameraAlert?
        ): Boolean {
            if (!shouldSuppressStaticCameraBannerForLiveMrcdRf(activeCameraAlert)) return false
            val suppressedCam = activeCameraAlert?.camera ?: return false
            if (banner.id == suppressedCam.id || "sabre_${banner.id}" == suppressedCam.id) {
                return true
            }
            if (banner.sabreAlertType == SabreAlertType.CAMERA &&
                matchedRoadAlert != null &&
                matchedRoadAlert.lat.isFinite() &&
                matchedRoadAlert.lng.isFinite() &&
                suppressedCam.lat.isFinite() &&
                suppressedCam.lng.isFinite()
            ) {
                val dist = AheadFilter.haversineMeters(
                    LatLngPoint(matchedRoadAlert.lat, matchedRoadAlert.lng),
                    LatLngPoint(suppressedCam.lat, suppressedCam.lng)
                )
                if (dist.isFinite() && dist <= STATIC_CAMERA_BANNER_DEDUP_RADIUS_METERS) {
                    return true
                }
            }
            return false
        }

        internal fun formatCameraTypeBadgeLabel(type: TrafficCameraType): String = when (type) {
            TrafficCameraType.RED_LIGHT_CAMERA -> "RED LIGHT"
            TrafficCameraType.SPEED_CAMERA -> "SPEED CAM"
            TrafficCameraType.COMBINED -> "RLC + SPEED"
        }

        internal fun isStaticCameraBadgeLabel(badgeLabel: String?): Boolean {
            val normalized = badgeLabel?.trim()?.uppercase(Locale.US) ?: return false
            return normalized == "CAMERA" ||
                normalized == "RED LIGHT" ||
                normalized == "SPEED CAM" ||
                normalized == "RLC + SPEED"
        }

        internal fun formatCameraSourceBadgeLabel(
            rawSource: String?,
            detectorShortName: String? = null
        ): String {
            val trimmed = rawSource?.trim().orEmpty()
            if (trimmed.isEmpty()) return "OSM"
            return when (trimmed.uppercase(Locale.US)) {
                "DETECTOR_GPS",
                "DETECTOR_GPS_LEARNED" -> {
                    if (!detectorShortName.isNullOrBlank()) {
                        "${detectorShortName.trim()} GPS"
                    } else {
                        "Detector GPS"
                    }
                }
                "MRCD VERIFIED",
                "MRCD_VERIFIED" -> "MRCD"
                "WZSABRE",
                "SABRE",
                "WAZE" -> "Waze"
                "OSM",
                "OPENSTREETMAP" -> "OSM"
                else -> trimmed.replace('_', ' ')
            }
        }

        /**
         * Pure-JVM synthesizer converting an unsuppressed `<= 650 m` [ActiveCameraAlert] into an
         * [ActiveThreatItem] for Android Auto's hazard/camera banner slot when the detector is silent.
         */
        internal fun buildStaticCameraThreatItem(
            cameraAlert: ActiveCameraAlert,
            speedMph: Double = 0.0,
            speedLimitMph: Int? = null,
            settings: RadarHudSettings = RadarHudSettings(),
            detectorShortName: String? = RadarAppState.activeDetectorCapabilities.value.shortName.takeIf { it.isNotBlank() }
        ): ActiveThreatItem {
            val cam = cameraAlert.camera
            val distMeters = cameraAlert.distanceMeters.toDouble().coerceAtLeast(0.0)
            val distFeet = ThreatDistanceFormatter.metersToFeet(distMeters)
            val formattedDist = cameraAlert.formattedDistance()
            val badgeLabel = formatCameraTypeBadgeLabel(cam.type)
            val roadPart = cam.roadName.trim().takeIf { it.isNotBlank() }
            val cleanSource = formatCameraSourceBadgeLabel(
                rawSource = cam.source,
                detectorShortName = detectorShortName
            )
            val primaryHeader = "$formattedDist • ${roadPart ?: cleanSource}"
            val shortLockoutPart = when {
                cameraAlert.isSuppressedByLockout && cameraAlert.mrcdConfirmed -> "MRCD · Muted"
                cameraAlert.isSuppressedByLockout -> "Muted"
                else -> null
            }
            val contextSubtitle = listOfNotNull(
                if (roadPart != null) cleanSource else null,
                shortLockoutPart ?: cam.speedLimitMph?.let { "$it mph" }
            ).take(2).joinToString(" • ")
            val effectiveLimit = cam.speedLimitMph ?: speedLimitMph
            val underLimitMuted = AlertAudioManager.shouldMuteAllAudioForSpeedLimit(
                settings = settings,
                currentSpeedMph = speedMph,
                speedLimitMph = effectiveLimit
            )
            val isSilent = cameraAlert.isSuppressedByLockout || underLimitMuted
            val isCritical = !isSilent && cameraAlert.distanceMeters <= 320
            return ActiveThreatItem(
                id = cam.id,
                category = ActiveThreatCategory.POLICE,
                badgeLabel = badgeLabel,
                shortLabel = cam.type.label,
                primaryHeader = primaryHeader,
                contextSubtitle = contextSubtitle,
                source = ActiveThreatSource.WAZE,
                distanceMeters = distMeters,
                distanceFeet = distFeet,
                distanceMiles = cameraAlert.distanceMiles,
                formattedDistance = formattedDist,
                isSabreAlert = true,
                isSilent = isSilent,
                isCritical = isCritical,
                sabreAlertType = SabreAlertType.CAMERA,
                mutedRemainingSeconds = 0
            )
        }

        /**
         * Pure-JVM render-key builder for static camera banner emissions, capturing both the
         * `<= 320 m` critical threshold and live `underLimitMuted` transitions while collapsing
         * sub-step distance ticks that format identically.
         */
        internal fun buildStaticCameraBannerRenderKey(
            activeCameraAlert: ActiveCameraAlert?,
            speedMph: Double = 0.0,
            speedLimitMph: Int? = null,
            settings: RadarHudSettings = RadarHudSettings(),
            isDismissed: Boolean = false
        ): StaticCameraBannerRenderKey {
            if (activeCameraAlert == null ||
                !shouldRenderStaticCameraBanner(
                    activeCameraAlert = activeCameraAlert,
                    settings = settings,
                    isDismissed = isDismissed
                )
            ) {
                return StaticCameraBannerRenderKey(
                    shouldRender = false,
                    cameraId = null,
                    type = null,
                    formattedDistance = null,
                    isSuppressedByLockout = false,
                    mrcdConfirmed = false,
                    isWithinCritical320m = false,
                    underLimitMuted = false
                )
            }
            val cam = activeCameraAlert.camera
            val effectiveLimit = cam.speedLimitMph ?: speedLimitMph
            val underLimitMuted = AlertAudioManager.shouldMuteAllAudioForSpeedLimit(
                settings = settings,
                currentSpeedMph = speedMph,
                speedLimitMph = effectiveLimit
            )
            return StaticCameraBannerRenderKey(
                shouldRender = true,
                cameraId = cam.id,
                type = cam.type,
                formattedDistance = activeCameraAlert.formattedDistance(),
                isSuppressedByLockout = activeCameraAlert.isSuppressedByLockout,
                mrcdConfirmed = activeCameraAlert.mrcdConfirmed,
                isWithinCritical320m = activeCameraAlert.distanceMeters <= 320,
                underLimitMuted = underLimitMuted
            )
        }

        /**
         * Pure-JVM calm-cruise gate deciding whether `updateHudOverlay()` must refresh the alert
         * overlay on a speed/limit tick. Returns `true` whenever any live or buffered alert,
         * static camera, radar bogey, hotspot, or active mute countdown is present.
         */
        internal fun shouldRefreshTopRightAlertOnHudTick(
            anyAlertCardVisible: Boolean = false,
            hasPrimaryThreat: Boolean = false,
            hasTopBanner: Boolean = false,
            hasTrackedBogeys: Boolean = false,
            hasActiveRadar: Boolean = false,
            hasHotspotAlert: Boolean = false,
            hasActiveCameraAlert: Boolean = false,
            anyClearBufferHolding: Boolean = false,
            muteCountdownActive: Boolean = false
        ): Boolean =
            anyAlertCardVisible ||
                hasPrimaryThreat ||
                hasTopBanner ||
                hasTrackedBogeys ||
                hasActiveRadar ||
                hasHotspotAlert ||
                hasActiveCameraAlert ||
                anyClearBufferHolding ||
                muteCountdownActive

        /**
         * Pure-JVM builder for [ViewportComputeInputKey] using only primitive int/bit/enum/config
         * inputs with zero `android.graphics.Rect` fields.
         */
        internal fun buildViewportComputeInputKey(
            visLeft: Int = 0,
            visTop: Int = 0,
            visRight: Int = 0,
            visBottom: Int = 0,
            stableLeft: Int = 0,
            stableTop: Int = 0,
            stableRight: Int = 0,
            stableBottom: Int = 0,
            surfaceW: Int = 0,
            surfaceH: Int = 0,
            surfaceDpi: Int = 0,
            fallbackDensity: Float = 1.5f,
            topHudFontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE,
            playCompliant: Boolean = false,
            displayConfig: AaVehicleDisplayConfig = AaVehicleDisplayConfig.DEFAULT,
            shapeLatch: AaShapeLatch? = null
        ): ViewportComputeInputKey = ViewportComputeInputKey(
            visLeft = visLeft,
            visTop = visTop,
            visRight = visRight,
            visBottom = visBottom,
            stableLeft = stableLeft,
            stableTop = stableTop,
            stableRight = stableRight,
            stableBottom = stableBottom,
            surfaceW = surfaceW,
            surfaceH = surfaceH,
            surfaceDpi = surfaceDpi,
            fallbackDensityBits = fallbackDensity.toRawBits(),
            fontScaleBits = topHudFontScale.toRawBits(),
            playCompliant = playCompliant,
            displayConfig = displayConfig,
            latchedSurfaceKey = shapeLatch?.surfaceKey?.toString().orEmpty(),
            latchedShape = shapeLatch?.classification?.detectedShape ?: AaDisplayShapeClass.STANDARD_RECT,
            latchedVisRight = shapeLatch?.latchedVisibleRightPx ?: 0,
            latchedStableBounds = shapeLatch?.latchedStableBounds ?: ViewportBoundsPx.EMPTY
        )

        /**
         * Pure-JVM semantic display-key builder for gating redundant `evTelemetryState` Turn Card
         * refreshes when only `updatedAtMs` or sub-display floating-point values drift.
         */
        internal fun buildEvTurnHudDisplayKey(
            evTelemetry: EvTelemetryState?,
            useMetricUnits: Boolean = RadarAppState.settings.value.useMetricUnits,
            efficiencyUnit: EvEfficiencyUnit = RadarAppState.resolveActiveEvEfficiencyUnit(useMetricUnits),
            nowMs: Long = System.currentTimeMillis()
        ): EvTurnHudDisplayKey {
            val isFresh = TurnSubPillBinder.hasActiveEvEfficiencyReadout(evTelemetry, nowMs)
            if (!isFresh) {
                return EvTurnHudDisplayKey(
                    isFreshActive = false,
                    freeDriveTelemetryText = "",
                    freeDriveAlertTier = EvRangeAlertTier.NORMAL,
                    arrivalPercentText = "",
                    arrivalAlertTier = EvRangeAlertTier.NORMAL,
                    efficiencySummaryText = ""
                )
            }
            return EvTurnHudDisplayKey(
                isFreshActive = true,
                freeDriveTelemetryText = TurnSubPillBinder.formatFreeDriveEvTelemetry(
                    evTelemetry = evTelemetry,
                    useMetricUnits = useMetricUnits,
                    nowMs = nowMs
                ),
                freeDriveAlertTier = TurnSubPillBinder.resolveFreeDriveEvAlertTier(
                    evTelemetry = evTelemetry,
                    useMetricUnits = useMetricUnits
                ),
                arrivalPercentText = TurnSubPillBinder.formatActiveTripArrivalEvPercent(
                    evTelemetry = evTelemetry,
                    nowMs = nowMs,
                    useMetricUnits = useMetricUnits
                ),
                arrivalAlertTier = TurnSubPillBinder.resolveArrivalEvAlertTier(evTelemetry),
                efficiencySummaryText = TurnSubPillBinder.formatEvEfficiencySummary(
                    evTelemetry = evTelemetry,
                    useMetricUnits = useMetricUnits,
                    nowMs = nowMs,
                    efficiencyUnit = efficiencyUnit
                )
            )
        }

        internal fun computeWazeCompositeKeys(
            alertId: String?,
            alertType: SabreAlertType?,
            lat: Double?,
            lng: Double?
        ): Set<String> {
            val keys = LinkedHashSet<String>(2)
            val cleanId = alertId?.trim().orEmpty()
            if (cleanId.isNotEmpty()) {
                keys.add("id:$cleanId")
            }
            if (alertType != null && lat != null && lng != null && lat.isFinite() && lng.isFinite()) {
                val cellLat = (lat * 1000.0).roundToInt()
                val cellLng = (lng * 1000.0).roundToInt()
                keys.add("cell:${alertType.name}:$cellLat:$cellLng")
            }
            return keys
        }

        internal fun stripStaleRadarFooterTag(text: String): String =
            text.replace(STALE_RADAR_TAG_REGEX, "")
                .replace(MULTI_BULLET_REGEX, " • ")
                .replace(EDGE_BULLET_REGEX, " ")
                .trim()
                .trim('•')
                .trim()

        internal fun formatGaugeFooterStatus(
            themeShort: String,
            riskScore: Int,
            riskScoreEnabled: Boolean,
            isMapPanned: Boolean,
            isInPanMode: Boolean,
            isAutoZoomPaused: Boolean,
            speedAutoZoomEnabled: Boolean,
            nearestAlertLabel: String?,
            nearestAlertDistanceMiles: Double?,
            isInHotspotZone: Boolean = false,
            activeRadarBandLabel: String? = null,
            primaryThreat: ActiveThreatItem? = null,
            hasActiveRadarLock: Boolean = false,
            suppressHotspotTicker: Boolean = false,
            suppressRadarTicker: Boolean = false,
            driverMode: DriverMode = DriverMode.ENTHUSIAST,
            standaloneLockoutCue: StandaloneLockoutCue? = null,
            activeTopLeftWazeKeys: Set<String> = emptySet(),
            primaryThreatCoordinate: LatLngPoint? = null,
            gpsLossMuteState: GpsLossMuteState = GpsLossMuteState()
        ): String {
            val panTag = when {
                isMapPanned || isInPanMode -> " • PANNED"
                isAutoZoomPaused && speedAutoZoomEnabled -> " • ZOOM PAUSED"
                else -> ""
            }

            if (primaryThreat != null) {
                if (!suppressRadarTicker && (primaryThreat.isRadar || hasActiveRadarLock)) {
                    val radarTitle = if (primaryThreat.isRadar) {
                        DriverModeSilo.formatThreatHeaderForMode(driverMode, primaryThreat)
                    } else {
                        activeRadarBandLabel ?: primaryThreat.shortLabel
                    }
                    return "$radarTitle • RADAR$panTag"
                }
                if (!primaryThreat.isRadar) {
                    // Suppress duplicate bottom-bar Hotspot ticker whenever right-side Hotspot card is active
                    if (suppressHotspotTicker && primaryThreat.category == ActiveThreatCategory.HOTSPOT) {
                        return if (panTag.isNotEmpty()) "$themeShort$panTag" else ""
                    }
                    // Deduplicate against active top-left Waze banner by composite key (id or type + cell)
                    val primaryKeys = computeWazeCompositeKeys(
                        alertId = primaryThreat.id,
                        alertType = primaryThreat.sabreAlertType,
                        lat = primaryThreatCoordinate?.lat,
                        lng = primaryThreatCoordinate?.lng
                    )
                    val mirroredByTopLeft = activeTopLeftWazeKeys.isNotEmpty() &&
                        primaryKeys.any { it in activeTopLeftWazeKeys }
                    if (!mirroredByTopLeft) {
                        val distText = when {
                            primaryThreat.distanceMeters != null ->
                                ThreatDistanceFormatter.formatDistanceMeters(primaryThreat.distanceMeters)
                            primaryThreat.distanceFeet != null ->
                                ThreatDistanceFormatter.formatDistanceFeet(primaryThreat.distanceFeet)
                            primaryThreat.distanceMiles != null ->
                                ThreatDistanceFormatter.formatDistanceMiles(primaryThreat.distanceMiles)
                            else -> primaryThreat.formattedDistance
                        }
                        val distPart = distText?.let { " • $it" }.orEmpty()
                        val cleanLabel = stripStaleRadarFooterTag(primaryThreat.shortLabel)
                            .ifBlank { primaryThreat.shortLabel }
                        return stripStaleRadarFooterTag("$cleanLabel$distPart • ${primaryThreat.source.footerTag}$panTag")
                    }
                }
            }

            if (!nearestAlertLabel.isNullOrBlank() && nearestAlertDistanceMiles != null) {
                val distText = ThreatDistanceFormatter.formatDistanceMiles(nearestAlertDistanceMiles)
                val cleanLabel = stripStaleRadarFooterTag(nearestAlertLabel)
                return stripStaleRadarFooterTag("$cleanLabel • $distText • WAZE$panTag")
            }

            if (standaloneLockoutCue != null) {
                return "${DriverModeSilo.formatStandaloneLockoutPillText(driverMode, standaloneLockoutCue)}$panTag"
            }

            if (gpsLossMuteState.isMutedForGpsLoss) {
                val garageTag = if (!gpsLossMuteState.matchedZoneId.isNullOrBlank() ||
                    !gpsLossMuteState.matchedZoneLabel.isNullOrBlank()
                ) {
                    "GARAGE MUTE"
                } else {
                    "GPS-LOSS MUTE"
                }
                return "$themeShort$panTag • $garageTag"
            }

            val resolvedLevel = resolveCorridorStatusLevel(
                riskScore = riskScore,
                riskScoreEnabled = riskScoreEnabled,
                isInHotspotZone = isInHotspotZone,
                activeRadarBandLabel = if (hasActiveRadarLock && !suppressRadarTicker) activeRadarBandLabel else null
            )
            if (suppressHotspotTicker && resolvedLevel == RadarNavScreen.Companion.CorridorStatusLevel.HOTSPOT) {
                return if (panTag.isNotEmpty()) "$themeShort$panTag" else ""
            }
            val statusText = when (resolvedLevel) {
                RadarNavScreen.Companion.CorridorStatusLevel.HOTSPOT -> "Hotspot Zone"
                RadarNavScreen.Companion.CorridorStatusLevel.HIGH_RISK -> "High Risk"
                RadarNavScreen.Companion.CorridorStatusLevel.MODERATE_RISK -> "Moderate Risk"
                RadarNavScreen.Companion.CorridorStatusLevel.CLEAR,
                RadarNavScreen.Companion.CorridorStatusLevel.LIVE_ALERT -> "Corridor Clear"
            }
            return "$themeShort$panTag • $statusText"
        }

        internal fun shouldForceGarageModeBannerInFreeDrive(
            gpsLossMuteState: GpsLossMuteState
        ): Boolean = gpsLossMuteState.isMutedForGpsLoss || gpsLossMuteState.shouldPromptSaveZone

        internal fun computeFlushRightMarginPx(
            surfaceWidth: Int,
            visibleAreaRight: Int,
            density: Float
        ): Int {
            val bezelPad = (8f * density).toInt()
            return if (surfaceWidth > 0 && visibleAreaRight in 1 until surfaceWidth) {
                (surfaceWidth - visibleAreaRight) + bezelPad
            } else {
                bezelPad
            }
        }

        internal fun computeLockedTopHudMarginsPx(density: Float): Rect {
            val bezelPad = (8f * density).toInt()
            return Rect(bezelPad, bezelPad, bezelPad, bezelPad)
        }

        /**
         * Resolves a single clean top margin for the top HUD container:
         * - In Play-Compliant mode (`playCompliantModeEnabled == true`), preserves the top-right
         *   ActionStrip clearance computed in [AutoViewportMetrics.topContainerTopMarginPx].
         * - In custom full-screen canvas mode (`!playCompliantModeEnabled`), preserves persistent
         *   non-rectangular top overhangs when `metrics.effectiveShapeClass != AaDisplayShapeClass.STANDARD_RECT`
         *   (e.g. `CIRCULAR_OR_FOUR_CORNER`) while filtering out transient pre-settle Coolwalk /
         *   NavigationTemplate top header insets (~68dp / 80-100px), adds `metrics.topTrimPx`, and
         *   clamps within `[dp(4f) .. surfaceHeightPx / 3]`.
         */
        internal fun resolveTopHudTopMarginPx(
            metrics: AutoViewportMetrics,
            playCompliantModeEnabled: Boolean
        ): Int {
            val density = metrics.surfaceDensity.coerceAtLeast(1f)
            val minTopPx = (4f * density).roundToInt()
            val maxTopPx = if (metrics.surfaceHeightPx > 0) {
                maxOf(minTopPx, metrics.surfaceHeightPx / 3)
            } else {
                Int.MAX_VALUE
            }
            if (playCompliantModeEnabled) {
                return metrics.topContainerTopMarginPx.coerceIn(minTopPx, maxTopPx)
            }
            val bezelPad = computeLockedTopHudMarginsPx(density).top
            val visTop = metrics.visibleTopInsetPx.coerceAtLeast(0)
            val stableTop = metrics.stableRect.top.coerceAtLeast(0)
            val rawTopInset = when {
                visTop > 0 && stableTop > 0 -> minOf(visTop, stableTop)
                visTop > 0 -> visTop
                else -> 0
            }
            val maxSystemTopBarPx = (MAX_CUSTOM_FULLSCREEN_TOP_SYSTEM_BAR_DP * density).roundToInt()
            val persistentNonRectTopPx = maxOf(
                (metrics.persistentTopOverhangDp * density).roundToInt(),
                if (visTop > 0 && stableTop > 0) minOf(visTop, stableTop) else 0
            )
            val cleanTopSafeInset = when {
                metrics.effectiveShapeClass != AaDisplayShapeClass.STANDARD_RECT && persistentNonRectTopPx > 0 ->
                    persistentNonRectTopPx
                rawTopInset in 1..maxSystemTopBarPx -> rawTopInset
                else -> 0
            }
            return (cleanTopSafeInset + bezelPad + metrics.topTrimPx).coerceIn(minTopPx, maxTopPx)
        }

        internal fun computeTopHudActionStripClearancePx(density: Float): Int {
            return (68f * density).toInt()
        }

        internal fun computeBottomSafeMarginPx(
            surfaceHeight: Int,
            stableAreaBottom: Int,
            visibleAreaBottom: Int,
            density: Float,
            playCompliantModeEnabled: Boolean = false,
            bottomTrimPx: Int = 0
        ): Int {
            val safeDensity = density.coerceAtLeast(1f)
            val effVisibleBottom = if (surfaceHeight > 0 && visibleAreaBottom in 1..surfaceHeight) {
                visibleAreaBottom
            } else {
                surfaceHeight
            }
            val minVisibleFloorPx = if (surfaceHeight > 0) {
                (surfaceHeight - effVisibleBottom).coerceAtLeast(0) + (4f * safeDensity).roundToInt()
            } else {
                (4f * safeDensity).roundToInt()
            }
            if (!playCompliantModeEnabled) {
                return AutoViewportMetrics.computeBottomLeftClusterTotalMarginPx(
                    surfaceHeightPx = surfaceHeight,
                    visibleAreaBottomPx = visibleAreaBottom,
                    stableAreaBottomPx = stableAreaBottom,
                    density = safeDensity,
                    hasNativeTravelEstimate = false,
                    bottomTrimPx = bottomTrimPx
                ).coerceAtLeast(minVisibleFloorPx)
            }
            val visibleInset = if (surfaceHeight > 0 && visibleAreaBottom in 1 until surfaceHeight) {
                surfaceHeight - visibleAreaBottom
            } else {
                0
            }
            // Step 9.9.5b-2 & Step 10.2b-2: In Play-Compliant mode, visibleArea.bottom / stableArea.bottom
            // may include the bottom-left native Travel Estimate card (68dp), which is cleared per-corner
            // on bottomLeftContainer. The shared row clears full-width system bars (<= 32dp) + 16dp float.
            val maxSystemBarPx = kotlin.math.round(32f * safeDensity).toInt()
            val systemBottomInset = if (visibleInset in 1..maxSystemBarPx) visibleInset else 0
            val floatMarginPx = kotlin.math.round(
                maxOf(RadarNavScreen.BOTTOM_FLOAT_MARGIN_DP, AutoViewportMetrics.MIN_BOTTOM_CLUSTER_FLOAT_DP) * safeDensity
            ).toInt()
            val playMinFloorPx = if (surfaceHeight > 0 && visibleInset in 1..maxSystemBarPx) {
                minVisibleFloorPx
            } else {
                (4f * safeDensity).roundToInt()
            }
            return (systemBottomInset + floatMarginPx + bottomTrimPx).coerceAtLeast(playMinFloorPx)
        }

        internal fun computeHudExclusionRects(
            rawBounds: List<RectF>,
            padPx: Float
        ): List<RectF> {
            val safePad = padPx.coerceAtLeast(0f)
            return rawBounds.mapNotNull { rect ->
                if (rect.width() <= 0f || rect.height() <= 0f) {
                    null
                } else {
                    RectF(
                        rect.left - safePad,
                        rect.top - safePad,
                        rect.right + safePad,
                        rect.bottom + safePad
                    )
                }
            }
        }

        internal fun computeCameraSafeZoneOffsetY(
            surfaceHeight: Int,
            topOccupiedPx: Int,
            bottomOccupiedPx: Int
        ): Int {
            if (surfaceHeight <= 0) return 0
            val maxShift = (surfaceHeight / 5).coerceAtLeast(0)
            val rawShift = (topOccupiedPx.coerceAtLeast(0) - bottomOccupiedPx.coerceAtLeast(0)) / 2
            return rawShift.coerceIn(-maxShift, maxShift)
        }

        /**
         * Pure-JVM HUD safe-zone camera focal offset resolver aligned 1:1 with
         * [RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx].
         *
         * - Gates focal offset strictly to `CameraFocalOffsetPx(0, 0)` whenever `!mapHeadingUp ||
         *   isMapPanned || isInPanMode || isRouteOverviewMode || hasCompletedTripSummary` (or
         *   `canvasHeightPx <= 0`).
         * - When active Heading-Up follow is locked, resolves hysteresis stationary vs. moving
         *   focal offset (and blends fractional [previewAnchorPct] smoothly between `stationaryFocal`
         *   at `50f` and `movingTargetFocal` at `targetPct`).
         */
        internal fun resolveHudSafeZoneCameraFocalOffsetPx(
            mapHeadingUp: Boolean,
            isMapPanned: Boolean,
            isInPanMode: Boolean,
            isRouteOverviewMode: Boolean = false,
            hasCompletedTripSummary: Boolean = false,
            canvasWidthPx: Int = Int.MIN_VALUE,
            canvasHeightPx: Int,
            liveSpeedMph: Double = 0.0,
            isCompactLowDpi: Boolean = false,
            aaCarVerticalAnchorPct: Int = AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT,
            stableBoundsPx: ViewportBoundsPx = ViewportBoundsPx(
                left = 0,
                top = 0,
                right = (if (canvasWidthPx != Int.MIN_VALUE) canvasWidthPx else canvasHeightPx).coerceAtLeast(0),
                bottom = canvasHeightPx.coerceAtLeast(0)
            ),
            visibleTopInsetPx: Int = 0,
            topContainerTopMarginPx: Int = 0,
            visibleBottomInsetPx: Int = 0,
            safeBottomInsetPx: Int = 0,
            bottomSafeMarginPx: Int = 0,
            measuredTopOccupiedPx: Int = 0,
            measuredBottomOccupiedPx: Int = 0,
            measuredLeftOccupiedPx: Int = 0,
            measuredRightOccupiedPx: Int = 0,
            previousIsStationary: Boolean? = null,
            previewAnchorPct: Float? = null
        ): CameraFocalOffsetPx {
            val effectiveWidthPx = if (canvasWidthPx != Int.MIN_VALUE) canvasWidthPx else canvasHeightPx.coerceAtLeast(0)
            val isFollowLocked = !isMapPanned &&
                !isInPanMode &&
                !isRouteOverviewMode &&
                !hasCompletedTripSummary
            return RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
                mapHeadingUp = mapHeadingUp,
                isFollowLocked = isFollowLocked,
                isOverviewMode = isRouteOverviewMode,
                hasCompletedTripSummary = hasCompletedTripSummary,
                canvasWidthPx = effectiveWidthPx,
                canvasHeightPx = canvasHeightPx,
                liveSpeedMph = liveSpeedMph,
                isCompactLowDpi = isCompactLowDpi,
                aaCarVerticalAnchorPct = aaCarVerticalAnchorPct,
                stableBoundsPx = stableBoundsPx,
                visibleTopInsetPx = visibleTopInsetPx,
                topContainerTopMarginPx = topContainerTopMarginPx,
                visibleBottomInsetPx = visibleBottomInsetPx,
                safeBottomInsetPx = safeBottomInsetPx,
                bottomSafeMarginPx = bottomSafeMarginPx,
                measuredTopOccupiedPx = measuredTopOccupiedPx,
                measuredBottomOccupiedPx = measuredBottomOccupiedPx,
                measuredLeftOccupiedPx = measuredLeftOccupiedPx,
                measuredRightOccupiedPx = measuredRightOccupiedPx,
                previousIsStationary = previousIsStationary,
                previewAnchorPct = previewAnchorPct
            )
        }

        /**
         * HUD safe-zone camera focal offset resolver backed directly by [AutoViewportMetrics] and
         * [RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx].
         */
        internal fun resolveHudSafeZoneCameraFocalOffsetPx(
            metrics: AutoViewportMetrics,
            mapHeadingUp: Boolean,
            isMapPanned: Boolean,
            isInPanMode: Boolean,
            isRouteOverviewMode: Boolean = false,
            hasCompletedTripSummary: Boolean = false,
            canvasHeightPx: Int = metrics.surfaceHeightPx,
            liveSpeedMph: Double = 0.0,
            aaCarVerticalAnchorPct: Int = metrics.appliedDisplayConfig.carVerticalAnchorPct,
            measuredTopOccupiedPx: Int = 0,
            measuredBottomOccupiedPx: Int = 0,
            measuredLeftOccupiedPx: Int = 0,
            measuredRightOccupiedPx: Int = 0,
            previousIsStationary: Boolean? = null,
            previewAnchorPct: Float? = null
        ): CameraFocalOffsetPx {
            val isFollowLocked = !isMapPanned &&
                !isInPanMode &&
                !isRouteOverviewMode &&
                !hasCompletedTripSummary
            return RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
                metrics = metrics,
                mapHeadingUp = mapHeadingUp,
                isFollowLocked = isFollowLocked,
                isOverviewMode = isRouteOverviewMode,
                hasCompletedTripSummary = hasCompletedTripSummary,
                canvasHeightPx = canvasHeightPx,
                liveSpeedMph = liveSpeedMph,
                aaCarVerticalAnchorPct = aaCarVerticalAnchorPct,
                measuredTopOccupiedPx = measuredTopOccupiedPx,
                measuredBottomOccupiedPx = measuredBottomOccupiedPx,
                measuredLeftOccupiedPx = measuredLeftOccupiedPx,
                measuredRightOccupiedPx = measuredRightOccupiedPx,
                previousIsStationary = previousIsStationary,
                previewAnchorPct = previewAnchorPct
            )
        }

        /**
         * Pure-JVM left-column tucked `SESSION` card width resolver (`Opus §A.2`), capping width
         * to `minOf(topRightSessionCardMaxWidthPx, topLeftTurnColumnMaxWidthPx)` so the tucked pill
         * never extends rightward under sloping upper bezels (e.g. Lucid Gravity).
         */
        internal fun resolveLeftTuckedSessionWidthPx(
            topRightSessionCardMaxWidthPx: Int,
            topLeftTurnColumnMaxWidthPx: Int
        ): Int {
            val clamped = minOf(topRightSessionCardMaxWidthPx, topLeftTurnColumnMaxWidthPx)
            return if (clamped > 0) clamped else ViewGroup.LayoutParams.WRAP_CONTENT
        }

        /**
         * Pure-JVM top-clearance calculator backing [computeDynamicTopClearancePx].
         *
         * When [forRightRailOnly] is `true` and [useCompactLeftTuckedSession] is active
         * (`!playCompliantModeEnabled`), returns [resolvedTopMarginPx] directly without adding
         * [sessionHeightPx] or [topBarHeightPx], because `SESSION` is tucked in the left column
         * rather than above the right alert/rail column. When [forRightRailOnly] is `false`,
         * [topBarHeightPx] naturally includes the tucked `SESSION` child in `topBarStack`.
         */
        internal fun resolveDynamicTopClearanceFromMeasurementsPx(
            resolvedTopMarginPx: Int,
            adjustedBaselinePx: Int,
            density: Float,
            surfaceHeightPx: Int,
            forRightRailOnly: Boolean,
            useCompactLeftTuckedSession: Boolean,
            playCompliantModeEnabled: Boolean,
            isTopBarVisible: Boolean,
            topBarHeightPx: Int,
            topBarBottomPx: Int,
            isSessionVisible: Boolean,
            sessionHeightPx: Int
        ): Int {
            if (forRightRailOnly && !playCompliantModeEnabled && useCompactLeftTuckedSession) {
                return resolvedTopMarginPx
            }
            val safeDensity = density.coerceAtLeast(1f)
            val measuredBottom = if (
                forRightRailOnly &&
                isTopBarVisible &&
                isSessionVisible &&
                sessionHeightPx > 0
            ) {
                resolvedTopMarginPx + sessionHeightPx
            } else {
                when {
                    isTopBarVisible && topBarHeightPx > 0 -> resolvedTopMarginPx + topBarHeightPx
                    isTopBarVisible && topBarBottomPx > 0 -> topBarBottomPx
                    else -> 0
                }
            }
            val gapPx = (8f * safeDensity).roundToInt()
            val desiredTop = if (measuredBottom > 0) {
                maxOf(adjustedBaselinePx, measuredBottom + gapPx)
            } else {
                adjustedBaselinePx
            }
            val maxSafeTop = if (surfaceHeightPx > 0) {
                (surfaceHeightPx - (140f * safeDensity).roundToInt()).coerceAtLeast(adjustedBaselinePx)
            } else {
                desiredTop
            }
            return desiredTop.coerceAtMost(maxSafeTop)
        }

        /**
         * Pure-JVM predicate evaluating whether the right-side threat stack promotes directly to
         * the top-right slot (`resolveTopHudTopMarginPx`), either because `SESSION` is permanently
         * tucked in the left column ([useCompactLeftTuckedSession]) or because compact-session
         * alert-hide is active during a live radar/laser bogey or restore cushion.
         */
        internal fun shouldPromoteRightAlertToTopSlot(
            useCompactSessionWithAlertHide: Boolean,
            useCompactLeftTuckedSession: Boolean,
            playCompliantModeEnabled: Boolean,
            hasLiveBogeys: Boolean,
            isSessionHiddenForAlert: Boolean
        ): Boolean =
            (!playCompliantModeEnabled && useCompactLeftTuckedSession) ||
                (useCompactSessionWithAlertHide && (hasLiveBogeys || isSessionHiddenForAlert))

        /**
         * Pure-JVM right-column vertical ceiling & available radar card height resolver.
         *
         * When [isHorizontalRightRail] is active inside the safe box (`!useRightWingOverhang ||
         * wingFallbackToSafeBoxActive`), caps the lower boundary with
         * `minOf(bottomPodTopPx, horizontalRailTopPx)` so multi-bogey radar cards never overlap
         * the horizontal 3-button action rail docked above the bottom-right pod.
         */
        internal fun resolveRightColumnBottomCeilingPx(
            bottomPodTopPx: Int,
            horizontalRailTopPx: Int,
            isHorizontalRightRail: Boolean,
            useRightWingOverhang: Boolean,
            wingFallbackToSafeBoxActive: Boolean,
            playCompliantModeEnabled: Boolean
        ): Int {
            val capByHorizontalRail = !playCompliantModeEnabled &&
                isHorizontalRightRail &&
                (!useRightWingOverhang || wingFallbackToSafeBoxActive) &&
                horizontalRailTopPx in 1 until Int.MAX_VALUE
            return when {
                capByHorizontalRail && bottomPodTopPx > 0 -> minOf(bottomPodTopPx, horizontalRailTopPx)
                capByHorizontalRail -> horizontalRailTopPx
                else -> bottomPodTopPx
            }
        }

        internal fun resolveRightAlertAvailableHeightPx(
            radarStackTopPx: Int,
            bottomPodTopPx: Int,
            horizontalRailTopPx: Int,
            isHorizontalRightRail: Boolean,
            useRightWingOverhang: Boolean,
            wingFallbackToSafeBoxActive: Boolean,
            playCompliantModeEnabled: Boolean,
            density: Float
        ): Int {
            val safeDensity = density.coerceAtLeast(1f)
            val ceilingPx = resolveRightColumnBottomCeilingPx(
                bottomPodTopPx = bottomPodTopPx,
                horizontalRailTopPx = horizontalRailTopPx,
                isHorizontalRightRail = isHorizontalRightRail,
                useRightWingOverhang = useRightWingOverhang,
                wingFallbackToSafeBoxActive = wingFallbackToSafeBoxActive,
                playCompliantModeEnabled = playCompliantModeEnabled
            )
            return if (ceilingPx > 0 && radarStackTopPx > 0) {
                (ceilingPx - radarStackTopPx - (8f * safeDensity).roundToInt()).coerceAtLeast(0)
            } else {
                Int.MAX_VALUE
            }
        }

        /**
         * Pure-JVM extractor converting [AutoViewportMetrics] into [ViewportBoundsPx] without
         * calling Android `Rect` methods (safe on bare JVM unit tests as well as live surfaces).
         */
        internal fun resolveVisibleBoundsPx(metrics: AutoViewportMetrics): ViewportBoundsPx {
            val safeW = metrics.surfaceWidthPx.coerceAtLeast(0)
            val safeH = metrics.surfaceHeightPx.coerceAtLeast(0)
            val rectLeft = metrics.visibleRect.left
            val rectTop = metrics.visibleRect.top
            val rectRight = metrics.visibleRect.right
            val rectBottom = metrics.visibleRect.bottom
            if (safeW <= 0 || safeH <= 0) {
                return ViewportBoundsPx(
                    left = rectLeft,
                    top = rectTop,
                    right = rectRight,
                    bottom = rectBottom
                )
            }
            if (rectRight > rectLeft && rectBottom > rectTop) {
                return ViewportBoundsPx(
                    left = rectLeft.coerceIn(0, safeW),
                    top = rectTop.coerceIn(0, safeH),
                    right = rectRight.coerceIn(0, safeW),
                    bottom = rectBottom.coerceIn(0, safeH)
                )
            }
            val left = metrics.visibleLeftInsetPx.coerceIn(0, safeW)
            val top = metrics.visibleTopInsetPx.coerceIn(0, safeH)
            val right = (safeW - metrics.visibleRightInsetPx.coerceAtLeast(0)).coerceIn(left, safeW)
            val bottom = (safeH - metrics.visibleBottomInsetPx.coerceAtLeast(0)).coerceIn(top, safeH)
            return ViewportBoundsPx(
                left = left,
                top = top,
                right = right,
                bottom = bottom
            )
        }

        /**
         * Resolves clamp bounds for non-threat transient/modal overlays (`topCenterTransientStack`,
         * `tripSummaryOverlay`, `routeOverviewOverlay`, `incidentReportOverlay`):
         * - [visibleBoundsPx] whenever [playCompliantModeEnabled] is `true` or
         *   `effectiveShapeClass != AaDisplayShapeClass.STANDARD_RECT`
         * - Full-surface bounds (`0, 0, containerWidthPx, containerHeightPx`) otherwise.
         */
        internal fun resolveModalDialogClampBoundsPx(
            containerWidthPx: Int,
            containerHeightPx: Int,
            visibleBoundsPx: ViewportBoundsPx,
            playCompliantModeEnabled: Boolean,
            effectiveShapeClass: AaDisplayShapeClass
        ): ViewportBoundsPx {
            if (playCompliantModeEnabled || effectiveShapeClass != AaDisplayShapeClass.STANDARD_RECT) {
                return visibleBoundsPx
            }
            val safeW = containerWidthPx.coerceAtLeast(0)
            val safeH = containerHeightPx.coerceAtLeast(0)
            return if (safeW > 0 && safeH > 0) {
                ViewportBoundsPx(left = 0, top = 0, right = safeW, bottom = safeH)
            } else {
                ViewportBoundsPx.EMPTY
            }
        }

        /**
         * P0 Threat-Card `visibleBounds` Guard: clamps `rightAlertStackContainer`
         * ([DialogAnchorGravity.TOP_END]) strictly inside [visibleBoundsPx] **ALWAYS** (never
         * full-surface bounds) so Ka/Laser threat cards stay on visible glass and cannot clip left
         * or under a sloping upper-right teardrop bezel.
         */
        internal fun computeClampedRightAlertStackMarginsPx(
            containerWidthPx: Int,
            containerHeightPx: Int,
            cardWidthPx: Int,
            baseLeftMarginPx: Int,
            baseTopMarginPx: Int,
            baseRightMarginPx: Int,
            offsetXPx: Int,
            offsetYPx: Int,
            density: Float,
            isCompactLowDpi: Boolean,
            visibleBoundsPx: ViewportBoundsPx
        ): ClampedDialogMarginsPx {
            val safeDensity = density.coerceAtLeast(1f)
            val estHeightDp = if (isCompactLowDpi) 64f else 76f
            return AaDisplayGeometryResolver.applyClampedDialogOffset(
                anchorGravity = DialogAnchorGravity.TOP_END,
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                cardWidthPx = cardWidthPx,
                estimatedCardHeightPx = (estHeightDp * safeDensity).roundToInt(),
                baseLeftMarginPx = baseLeftMarginPx,
                baseTopMarginPx = baseTopMarginPx,
                baseRightMarginPx = baseRightMarginPx,
                baseBottomMarginPx = 0,
                offsetXPx = offsetXPx,
                offsetYPx = offsetYPx,
                minEdgePadPx = (DIALOG_MIN_EDGE_PAD_DP * safeDensity).roundToInt(),
                clampBounds = visibleBoundsPx
            )
        }

        internal fun computeClampedTopCenterTransientMarginsPx(
            containerWidthPx: Int,
            containerHeightPx: Int,
            cardWidthPx: Int,
            baseLeftMarginPx: Int,
            baseTopMarginPx: Int,
            baseRightMarginPx: Int,
            offsetXPx: Int,
            offsetYPx: Int,
            density: Float,
            visibleBoundsPx: ViewportBoundsPx,
            playCompliantModeEnabled: Boolean,
            effectiveShapeClass: AaDisplayShapeClass
        ): ClampedDialogMarginsPx {
            val safeDensity = density.coerceAtLeast(1f)
            val clampBounds = resolveModalDialogClampBoundsPx(
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                visibleBoundsPx = visibleBoundsPx,
                playCompliantModeEnabled = playCompliantModeEnabled,
                effectiveShapeClass = effectiveShapeClass
            )
            return AaDisplayGeometryResolver.applyClampedDialogOffset(
                anchorGravity = DialogAnchorGravity.TOP_CENTER,
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                cardWidthPx = cardWidthPx,
                estimatedCardHeightPx = (56f * safeDensity).roundToInt(),
                baseLeftMarginPx = baseLeftMarginPx,
                baseTopMarginPx = baseTopMarginPx,
                baseRightMarginPx = baseRightMarginPx,
                baseBottomMarginPx = 0,
                offsetXPx = offsetXPx,
                offsetYPx = offsetYPx,
                minEdgePadPx = (DIALOG_MIN_EDGE_PAD_DP * safeDensity).roundToInt(),
                clampBounds = clampBounds
            )
        }

        internal fun computeClampedTripSummaryMarginsPx(
            containerWidthPx: Int,
            containerHeightPx: Int,
            cardWidthPx: Int,
            baseLeftMarginPx: Int,
            baseTopMarginPx: Int,
            baseRightMarginPx: Int,
            baseBottomMarginPx: Int,
            offsetXPx: Int,
            offsetYPx: Int,
            density: Float,
            isCompactLowDpi: Boolean,
            visibleBoundsPx: ViewportBoundsPx,
            playCompliantModeEnabled: Boolean,
            effectiveShapeClass: AaDisplayShapeClass
        ): ClampedDialogMarginsPx {
            val safeDensity = density.coerceAtLeast(1f)
            val estHeightDp = if (isCompactLowDpi) 180f else 210f
            val clampBounds = resolveModalDialogClampBoundsPx(
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                visibleBoundsPx = visibleBoundsPx,
                playCompliantModeEnabled = playCompliantModeEnabled,
                effectiveShapeClass = effectiveShapeClass
            )
            return AaDisplayGeometryResolver.applyClampedDialogOffset(
                anchorGravity = DialogAnchorGravity.BOTTOM_CENTER,
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                cardWidthPx = cardWidthPx,
                estimatedCardHeightPx = (estHeightDp * safeDensity).roundToInt(),
                baseLeftMarginPx = baseLeftMarginPx,
                baseTopMarginPx = baseTopMarginPx,
                baseRightMarginPx = baseRightMarginPx,
                baseBottomMarginPx = baseBottomMarginPx,
                offsetXPx = offsetXPx,
                offsetYPx = offsetYPx,
                minEdgePadPx = (DIALOG_MIN_EDGE_PAD_DP * safeDensity).roundToInt(),
                clampBounds = clampBounds
            )
        }

        internal fun computeClampedRouteOverviewMarginsPx(
            containerWidthPx: Int,
            containerHeightPx: Int,
            cardWidthPx: Int,
            baseLeftMarginPx: Int,
            baseTopMarginPx: Int,
            baseRightMarginPx: Int,
            baseBottomMarginPx: Int,
            offsetXPx: Int,
            offsetYPx: Int,
            density: Float,
            isCompactLowDpi: Boolean,
            visibleBoundsPx: ViewportBoundsPx,
            playCompliantModeEnabled: Boolean,
            effectiveShapeClass: AaDisplayShapeClass
        ): ClampedDialogMarginsPx {
            val safeDensity = density.coerceAtLeast(1f)
            val estHeightDp = if (isCompactLowDpi) 164f else 188f
            val clampBounds = resolveModalDialogClampBoundsPx(
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                visibleBoundsPx = visibleBoundsPx,
                playCompliantModeEnabled = playCompliantModeEnabled,
                effectiveShapeClass = effectiveShapeClass
            )
            return AaDisplayGeometryResolver.applyClampedDialogOffset(
                anchorGravity = DialogAnchorGravity.BOTTOM_START,
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                cardWidthPx = cardWidthPx,
                estimatedCardHeightPx = (estHeightDp * safeDensity).roundToInt(),
                baseLeftMarginPx = baseLeftMarginPx,
                baseTopMarginPx = baseTopMarginPx,
                baseRightMarginPx = baseRightMarginPx,
                baseBottomMarginPx = baseBottomMarginPx,
                offsetXPx = offsetXPx,
                offsetYPx = offsetYPx,
                minEdgePadPx = (DIALOG_MIN_EDGE_PAD_DP * safeDensity).roundToInt(),
                clampBounds = clampBounds
            )
        }

        internal fun computeClampedIncidentReportMarginsPx(
            containerWidthPx: Int,
            containerHeightPx: Int,
            cardWidthPx: Int,
            baseLeftMarginPx: Int,
            baseTopMarginPx: Int,
            baseRightMarginPx: Int,
            baseBottomMarginPx: Int,
            offsetXPx: Int,
            offsetYPx: Int,
            density: Float,
            isCompactLowDpi: Boolean,
            visibleBoundsPx: ViewportBoundsPx,
            playCompliantModeEnabled: Boolean,
            effectiveShapeClass: AaDisplayShapeClass
        ): ClampedDialogMarginsPx {
            val safeDensity = density.coerceAtLeast(1f)
            val estHeightDp = if (isCompactLowDpi) 196f else 220f
            val clampBounds = resolveModalDialogClampBoundsPx(
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                visibleBoundsPx = visibleBoundsPx,
                playCompliantModeEnabled = playCompliantModeEnabled,
                effectiveShapeClass = effectiveShapeClass
            )
            return AaDisplayGeometryResolver.applyClampedDialogOffset(
                anchorGravity = DialogAnchorGravity.BOTTOM_START,
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                cardWidthPx = cardWidthPx,
                estimatedCardHeightPx = (estHeightDp * safeDensity).roundToInt(),
                baseLeftMarginPx = baseLeftMarginPx,
                baseTopMarginPx = baseTopMarginPx,
                baseRightMarginPx = baseRightMarginPx,
                baseBottomMarginPx = baseBottomMarginPx,
                offsetXPx = offsetXPx,
                offsetYPx = offsetYPx,
                minEdgePadPx = (DIALOG_MIN_EDGE_PAD_DP * safeDensity).roundToInt(),
                clampBounds = clampBounds
            )
        }

        internal fun hasFrameLayoutMarginsOrSizeChanged(
            curWidth: Int,
            curHeight: Int,
            curGravity: Int,
            curLeftMargin: Int,
            curTopMargin: Int,
            curRightMargin: Int,
            curBottomMargin: Int,
            desiredWidth: Int,
            desiredHeight: Int,
            desiredGravity: Int,
            desiredLeftMargin: Int,
            desiredTopMargin: Int,
            desiredRightMargin: Int,
            desiredBottomMargin: Int
        ): Boolean =
            curWidth != desiredWidth ||
                curHeight != desiredHeight ||
                curGravity != desiredGravity ||
                curLeftMargin != desiredLeftMargin ||
                curTopMargin != desiredTopMargin ||
                curRightMargin != desiredRightMargin ||
                curBottomMargin != desiredBottomMargin

        internal val THIN_NAV_HIGH_PRIORITY_RF_BANDS: Set<RadarBand> = setOf(
            RadarBand.KA,
            RadarBand.LASER,
            RadarBand.POP,
            RadarBand.MRCD,
            RadarBand.GATSO
        )

        /**
         * Pure-JVM highway wake lookahead resolver for [ThinNavStateMachine.evaluate], mapping
         * [RadarHudSettings.TURN_PREVIEW_ALWAYS] (`<= -0.5f`) to `1.5f` miles and preserving
         * [RadarHudSettings.clampedHighwayPreGateLookaheadMiles] otherwise.
         */
        internal fun resolveThinNavConfiguredHighwayWakeMiles(
            settings: RadarHudSettings
        ): Float {
            val clamped = settings.clampedHighwayPreGateLookaheadMiles
            return if (RadarHudSettings.isTurnPreviewAlways(clamped)) 1.5f else clamped
        }

        /**
         * Pure-JVM remaining delay calculator for `ThinNavHudState.NEW_LEG_HOLD_5S` expiry on
         * `mainHandler`, returning `(newLegHoldUntilElapsedMs - nowElapsedMs).coerceAtLeast(16L)`
         * while the 5-second hold is active or `null` when no expiry callback should be scheduled.
         */
        internal fun computeThinNavHoldExpiryDelayMs(
            state: ThinNavHudState,
            newLegHoldUntilElapsedMs: Long,
            nowElapsedMs: Long
        ): Long? = if (state == ThinNavHudState.NEW_LEG_HOLD_5S) {
            (newLegHoldUntilElapsedMs - nowElapsedMs).coerceAtLeast(16L)
        } else {
            null
        }

        /**
         * Pure-JVM Quick Reroute `+/-` ETA delta badge resolver: prefers [cycleDeltaNotice] while
         * a transient cycle notice is active, falling back to [candidateDelta] when
         * [routeAlternativesCount] > 1 during active navigation.
         */
        internal fun resolveActiveQuickRerouteDeltaBadge(
            isNavigationActive: Boolean = true,
            routeAlternativesCount: Int,
            candidateDelta: QuickRerouteDeltaBadge?,
            cycleDeltaNotice: QuickRerouteDeltaBadge?
        ): QuickRerouteDeltaBadge? {
            if (!isNavigationActive) return null
            if (cycleDeltaNotice != null) return cycleDeltaNotice
            return if (routeAlternativesCount > 1) candidateDelta else null
        }

        /**
         * `AUD-10`: Pure-JVM right-margin resolver for `topCenterTransientStack`
         * (`AutoFasterRoutePromptView`) delegating to [AutoViewportMetrics.computeRightAlertRightMarginPx]
         * so the prompt never encroaches on `rightActionRailView` or `DrivingSessionPanelView` at
         * `1.15x–1.30x` font scales.
         */
        internal fun resolveTopCenterTransientRightMarginPx(
            metrics: AutoViewportMetrics,
            actionRailLeftPx: Int = 0,
            actionRailWidthPx: Int = 0,
            isRailVisible: Boolean = actionRailLeftPx > 0 || actionRailWidthPx > 0,
            viewDensity: Float = metrics.surfaceDensity,
            containerWidthPx: Int = metrics.surfaceWidthPx
        ): Int = metrics.computeRightAlertRightMarginPx(
            actionRailLeftPx = actionRailLeftPx,
            actionRailWidthPx = actionRailWidthPx,
            isRailVisible = isRailVisible,
            viewDensity = viewDensity,
            containerWidthPx = containerWidthPx
        )

        private fun isLockoutExemptThreatBand(band: RadarBand): Boolean =
            band == RadarBand.KA || band == RadarBand.LASER || band == RadarBand.POP

        /**
         * Pure-JVM Option 1A RF predicate for [ThinNavStateMachine.evaluate]: returns `true` when
         * any live, non-junked, unmuted threat-band bogey (`KA`, `LASER`, `POP`, `MRCD`, `GATSO`)
         * or Instant-On ghost tail is active.
         */
        internal fun hasActiveThinNavHighPriorityRfAlert(
            isDetectorConnected: Boolean = true,
            trackedBogeys: List<TrackedBogey> = emptyList(),
            activeRadar: UnidenAlert? = null,
            activeThreatUiState: ActiveThreatUiState = ActiveThreatUiState(),
            gpsLossMuteState: GpsLossMuteState = GpsLossMuteState(),
            settings: RadarHudSettings = RadarHudSettings(),
            isDetectorHardwareMuted: Boolean = false,
            isManualOrInstantMuteActive: Boolean = false,
            isAlertIdMuted: (String) -> Boolean = { false }
        ): Boolean {
            if (!isDetectorConnected) return false
            if (isDetectorHardwareMuted || isManualOrInstantMuteActive) return false

            val threatCandidates = if (
                activeThreatUiState.primaryThreat != null &&
                activeThreatUiState.rankedThreats.none { it.id == activeThreatUiState.primaryThreat.id }
            ) {
                listOf(activeThreatUiState.primaryThreat) + activeThreatUiState.rankedThreats
            } else {
                activeThreatUiState.rankedThreats
            }

            fun isRadarMutedInThreatUi(alertId: String, band: RadarBand): Boolean {
                if (alertId.isBlank()) return false
                val matched = threatCandidates.firstOrNull { it.isRadar && it.id == alertId }
                    ?: return false
                val lockoutExempt = isLockoutExemptThreatBand(band)
                if (lockoutExempt && matched.muteReason == RadarMuteReason.LOCKOUT) {
                    return false
                }
                return matched.isMuted || matched.muteReason != null
            }

            val cleanActiveRadar = activeRadar?.takeUnless { it.isJunked }
            if (cleanActiveRadar != null) {
                val rFreqMhz = cleanActiveRadar.frequencyMhz
                    ?: Bogey.normalizeGhzToMhz(cleanActiveRadar.frequencyGhz)
                val rBand = resolveBandForFrequencyMhz(cleanActiveRadar.band, rFreqMhz)
                val isThreatOrGhost = rBand in THIN_NAV_HIGH_PRIORITY_RF_BANDS || cleanActiveRadar.isGhostTail
                if (isThreatOrGhost) {
                    val lockoutExempt = isLockoutExemptThreatBand(rBand)
                    val hwReasonMuted = cleanActiveRadar.hardwareMuteReason != null &&
                        !(lockoutExempt && cleanActiveRadar.hardwareMuteReason == RadarMuteReason.LOCKOUT)
                    val isMuted = cleanActiveRadar.isMuted ||
                        hwReasonMuted ||
                        (cleanActiveRadar.id.isNotBlank() && isAlertIdMuted(cleanActiveRadar.id)) ||
                        GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(gpsLossMuteState, rBand, settings) ||
                        isRadarMutedInThreatUi(cleanActiveRadar.id, rBand)
                    if (!isMuted) {
                        return true
                    }
                }
            }

            for (bogey in trackedBogeys) {
                if (bogey.isJunked) continue
                val bBand = resolveBandForFrequencyMhz(
                    bogey.band,
                    Bogey.normalizeGhzToMhz(bogey.frequencyGhz)
                )
                if (bBand !in THIN_NAV_HIGH_PRIORITY_RF_BANDS) continue
                val lockoutExempt = isLockoutExemptThreatBand(bBand)
                if (!lockoutExempt && bogey.status == BogeyTelemetryStatus.LOCKED_OUT) continue
                if (!lockoutExempt &&
                    bogey.detailLabel?.let { TopRightAlertHudView.hasExplicitMuteReasonKeyword(it) } == true
                ) {
                    continue
                }
                if (bogey.alertId.isNotBlank() && isAlertIdMuted(bogey.alertId)) continue
                if (GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(gpsLossMuteState, bBand, settings)) {
                    continue
                }
                if (cleanActiveRadar != null &&
                    (bogey.alertId == cleanActiveRadar.id || bogey.key == cleanActiveRadar.id) &&
                    cleanActiveRadar.isMuted
                ) {
                    continue
                }
                if (bogey.alertId.isNotBlank() && isRadarMutedInThreatUi(bogey.alertId, bBand)) {
                    continue
                }
                return true
            }

            for (item in threatCandidates) {
                if (!item.isRadar && !item.isGhostTail) continue
                val itemBand = item.radarBand ?: RadarBand.UNKNOWN
                val isThreatOrGhost = item.isGhostTail || itemBand in THIN_NAV_HIGH_PRIORITY_RF_BANDS
                if (!isThreatOrGhost) continue
                val lockoutExempt = isLockoutExemptThreatBand(itemBand)
                val itemMuted = (item.isMuted && !(lockoutExempt && item.muteReason == RadarMuteReason.LOCKOUT)) ||
                    (item.muteReason != null && !(lockoutExempt && item.muteReason == RadarMuteReason.LOCKOUT)) ||
                    (!lockoutExempt && !item.muteReasonLabel.isNullOrBlank()) ||
                    (item.id.isNotBlank() && isAlertIdMuted(item.id)) ||
                    (itemBand != RadarBand.UNKNOWN &&
                        GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(gpsLossMuteState, itemBand, settings))
                if (!itemMuted) {
                    return true
                }
            }

            return false
        }

        private fun hasRoadClosedToken(raw: String?): Boolean {
            val norm = raw?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return false
            return norm.contains("ROAD_CLOSED") ||
                norm.contains("ROAD CLOSED") ||
                norm.contains("ROAD CLOSURE")
        }

        /**
         * Pure-JVM Option 1A crowd-hazard classifier returning `true` only for high-priority
         * Waze/SABRE and corridor closure alerts (`POLICE`, `SPEED_TRAP`, `ACCIDENT`, `ROAD_CLOSED`).
         */
        internal fun isThinNavHighPriorityCrowdThreat(
            sabreAlertType: SabreAlertType?,
            matchedRoadAlert: RoadAlert? = null,
            matchedIncident: TrafficIncident? = null,
            labelOrTitle: String? = null,
            subtitle: String? = null
        ): Boolean {
            val resolvedType = sabreAlertType ?: matchedRoadAlert?.type
            if (resolvedType == SabreAlertType.POLICE ||
                resolvedType == SabreAlertType.SPEED_TRAP ||
                resolvedType == SabreAlertType.ACCIDENT
            ) {
                return true
            }
            if (matchedIncident != null &&
                (matchedIncident.category == TrafficIncidentCategory.ACCIDENT ||
                    matchedIncident.category == TrafficIncidentCategory.ROAD_CLOSED)
            ) {
                return true
            }
            if (matchedRoadAlert != null && (
                    matchedRoadAlert.type == SabreAlertType.POLICE ||
                        matchedRoadAlert.type == SabreAlertType.SPEED_TRAP ||
                        matchedRoadAlert.type == SabreAlertType.ACCIDENT ||
                        hasRoadClosedToken(matchedRoadAlert.rawSubtype) ||
                        hasRoadClosedToken(matchedRoadAlert.label) ||
                        hasRoadClosedToken(matchedRoadAlert.description)
                    )
            ) {
                return true
            }
            if (hasRoadClosedToken(labelOrTitle) ||
                hasRoadClosedToken(subtitle) ||
                labelOrTitle?.trim()?.equals(TrafficIncidentCategory.ROAD_CLOSED.label, ignoreCase = true) == true
            ) {
                return true
            }
            return false
        }

        /**
         * Pure-JVM Option 1A crowd predicate for [ThinNavStateMachine.evaluate] aligned with
         * Build 113's deduplicated stream: returns `true` when any active, non-dismissed,
         * non-MRCD-deduplicated high-priority Waze/SABRE or corridor alert (`POLICE`, `SPEED_TRAP`,
         * `ACCIDENT`, `ROAD_CLOSED`) is active.
         */
        internal fun hasActiveThinNavHighPriorityCrowdAlert(
            rankedThreats: List<ActiveThreatItem>,
            fallbackBanner: ThreatBanner? = null,
            activeCameraAlert: ActiveCameraAlert? = null,
            roadAlertLookup: (String) -> RoadAlert? = { null },
            incidentLookup: (String) -> TrafficIncident? = { null },
            isRoadAlertDismissed: (RoadAlert) -> Boolean = { false },
            isAlertIdDismissed: (id: String, type: SabreAlertType?) -> Boolean = { _, _ -> false }
        ): Boolean {
            for (threat in rankedThreats) {
                if (threat.isRadar || threat.isHotspot || threat.category == ActiveThreatCategory.HOTSPOT) {
                    continue
                }
                val matchedRoad = roadAlertLookup(threat.id)
                if (isThreatSuppressedByLiveMrcdCameraDedup(threat, matchedRoad, activeCameraAlert)) {
                    continue
                }
                val dismissed = if (matchedRoad != null) {
                    isRoadAlertDismissed(matchedRoad)
                } else {
                    isAlertIdDismissed(threat.id, threat.sabreAlertType)
                }
                if (dismissed) continue
                val matchedIncident = incidentLookup(threat.id)
                if (isThinNavHighPriorityCrowdThreat(
                        sabreAlertType = threat.sabreAlertType,
                        matchedRoadAlert = matchedRoad,
                        matchedIncident = matchedIncident,
                        labelOrTitle = threat.shortLabel.ifBlank { threat.primaryHeader },
                        subtitle = threat.contextSubtitle
                    )
                ) {
                    return true
                }
            }

            if (fallbackBanner != null && !fallbackBanner.isRadar && fallbackBanner.isSabreAlert) {
                val matchedRoad = roadAlertLookup(fallbackBanner.id)
                if (!isBannerSuppressedByLiveMrcdCameraDedup(fallbackBanner, matchedRoad, activeCameraAlert)) {
                    val dismissed = if (matchedRoad != null) {
                        isRoadAlertDismissed(matchedRoad)
                    } else {
                        isAlertIdDismissed(fallbackBanner.id, fallbackBanner.sabreAlertType)
                    }
                    if (!dismissed &&
                        isThinNavHighPriorityCrowdThreat(
                            sabreAlertType = fallbackBanner.sabreAlertType,
                            matchedRoadAlert = matchedRoad,
                            matchedIncident = incidentLookup(fallbackBanner.id),
                            labelOrTitle = fallbackBanner.title,
                            subtitle = fallbackBanner.subtitle
                        )
                    ) {
                        return true
                    }
                }
            }

            return false
        }
    }

    internal val arrivalSummaryLayoutListener =
        View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val newH = bottom - top
            val oldH = oldBottom - oldTop
            if (screen.completedTripSummary != null && newH > 0 && newH != oldH) {
                screen.surfaceController.frameArrivalFullRouteCamera(animate = false)
            }
        }

    private data class BoundWazeBannerTarget(
        val alertId: String,
        val roadAlert: RoadAlert?,
        val alertType: SabreAlertType?,
        val lat: Double?,
        val lng: Double?
    )

    private var boundWazeBannerTarget: BoundWazeBannerTarget? = null
    private val secondaryBogeyClearBuffer = SecondaryAlertClearBuffer<List<TrackedBogey>>(
        scope = screen.screenScope,
        clearBufferMs = SECONDARY_ALERT_CLEAR_BUFFER_MS,
        coroutineContext = Dispatchers.Main.immediate,
        keySelector = { bogeys ->
            bogeys.joinToString(separator = "|") { bogey ->
                bogey.key.ifBlank { "${bogey.band.name}:${bogey.alertId}" }
            }
        },
        onBufferExpired = {
            if (screen.topRightAlertView != null) {
                updateTopRightAlertOverlay(syncBottomTicker = false)
            }
        }
    )
    private val hazardAlertClearBuffer = SecondaryAlertClearBuffer<BufferedHazardAlert>(
        scope = screen.screenScope,
        clearBufferMs = SECONDARY_ALERT_CLEAR_BUFFER_MS,
        coroutineContext = Dispatchers.Main.immediate,
        keySelector = { hazard -> hazard.alertId },
        onBufferExpired = {
            if (screen.topLeftWazeHazardView != null || screen.playCompliantWazeAlertView != null) {
                updateTopRightAlertOverlay(syncBottomTicker = true)
            }
        }
    )
    private var podBottomRowView: LinearLayout? = null
    private var laserJammerStateObserverJob: Job? = null
    private var rlcCameraAlertStateObserverJob: Job? = null
    private var evTelemetryStateObserverJob: Job? = null
    private var aaDisplayConfigObserverJob: Job? = null
    private var quickRerouteDeltaObserverJob: Job? = null
    private var thinNavMemory = ThinNavMemory()
    private var pendingManualQuickRerouteCycleTick: Boolean = false
    private var activeShapeLatch: AaShapeLatch? = null
    private var lastLatchedStableRect: Rect? = null
    private var lastLatchHadVisibleArea: Boolean = false
    private var wingFallbackToSafeBoxActive: Boolean = false
    private var lastViewportComputeKey: ViewportComputeInputKey? = null
    private var lastMemoShapeLatch: AaShapeLatch? = null
    private var lastComputedMetrics: AutoViewportMetrics? = null
    private var lastAppliedTopLeftEvExpanded: Boolean = false
    private var cachedRouteOverviewEvKey: String? = null
    private var cachedRouteOverviewEvEstimate: EvRangeEstimator.RouteEvUsageEstimate? = null
    private var cachedRouteOverviewEvTier: EvRangeAlertTier = EvRangeAlertTier.NORMAL
    private val telemetrySettingsStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SettingsStore(screen.carContext.applicationContext)
    }
    private val telemetryGaugePersistMutex = Mutex()
    private val thinNavPersistMutex = Mutex()
    /**
     * Pure-JVM state controller for Android Auto HUD voice status text presentation and
     * single-timer 4000ms auto-dismissal (`removeCallbacks(Runnable)` before `postDelayed(Runnable, 4000)`).
     */
    internal class VoiceStatusHudController(
        private val removeCallbacks: (Runnable) -> Unit,
        private val postDelayed: (Runnable, Long) -> Unit,
        private val onApplyPresentation: (text: String?, visible: Boolean) -> Unit
    ) {
        private var lastPresentedState: VoiceListeningState? = null
        private var isVisible: Boolean = false

        internal val autoDismissRunnable: Runnable = Runnable {
            if (isVisible) {
                isVisible = false
                onApplyPresentation(null, false)
            }
        }

        fun onVoiceStateObserved(voiceState: VoiceListeningState) {
            when (voiceState) {
                is VoiceListeningState.Listening -> {
                    removeCallbacks(autoDismissRunnable)
                    lastPresentedState = voiceState
                    val text = formatVoiceStatusDisplayText(voiceState)
                    isVisible = text != null
                    onApplyPresentation(text, isVisible)
                }
                is VoiceListeningState.Executed -> {
                    if (voiceState == lastPresentedState) {
                        return
                    }
                    lastPresentedState = voiceState
                    removeCallbacks(autoDismissRunnable)
                    val text = formatVoiceStatusDisplayText(voiceState)
                    if (text != null) {
                        isVisible = true
                        onApplyPresentation(text, true)
                        postDelayed(autoDismissRunnable, VOICE_STATUS_AUTO_DISMISS_DELAY_MS)
                    } else {
                        isVisible = false
                        onApplyPresentation(null, false)
                    }
                }
                else -> {
                    removeCallbacks(autoDismissRunnable)
                    lastPresentedState = voiceState
                    isVisible = false
                    onApplyPresentation(null, false)
                }
            }
        }

        fun onViewReleased() {
            val wasVisible = isVisible
            removeCallbacks(autoDismissRunnable)
            isVisible = false
            if (wasVisible) {
                lastPresentedState = null
            }
        }

        fun reset() {
            removeCallbacks(autoDismissRunnable)
            lastPresentedState = null
            isVisible = false
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val voiceStatusHudController = VoiceStatusHudController(
        removeCallbacks = { runnable ->
            screen.hudVoiceText?.removeCallbacks(runnable)
            mainHandler.removeCallbacks(runnable)
        },
        postDelayed = { runnable, delayMs ->
            mainHandler.postDelayed(runnable, delayMs)
        },
        onApplyPresentation = { text, visible ->
            screen.hudVoiceText?.let { voiceView ->
                if (visible && text != null) {
                    voiceView.text = text
                    voiceView.visibility = View.VISIBLE
                } else {
                    voiceView.visibility = View.GONE
                }
            }
        }
    )
    private var isSyncingHudSafeZones: Boolean = false
    private var isSyncingBottomHudLayout: Boolean = false
    private var isHudSafeZoneSyncPending: Boolean = false
    private var pendingAutoTelemetrySlotSync: Boolean = false
    private var isBottomHudLayoutSyncPending: Boolean = false
    private var hasExecutedPostSurfaceReanchor: Boolean = false
    private var isPostSurfaceReanchorPending: Boolean = false

    private val postSurfaceReanchorRunnable: Runnable = object : Runnable {
        override fun run() {
            isPostSurfaceReanchorPending = false
            if (hasExecutedPostSurfaceReanchor) return
            val map = screen.osmMapView ?: return
            val topStack = screen.topRightContainer ?: return
            if (screen.persistentHudLayer == null) return
            if (isSyncingHudSafeZones || isSyncingBottomHudLayout || isHudHierarchyInLayout()) {
                isPostSurfaceReanchorPending = true
                mainHandler.post(this)
                return
            }
            hasExecutedPostSurfaceReanchor = true
            isSyncingHudSafeZones = true
            try {
                recomputeViewportMetrics(isStableAreaChange = true)
                syncSessionPanelParentingAndLayoutParams()
                applyCompactLowDpiToHudViews()
                applyFrameLayoutParamsIfChanged(screen.bottomHudBarRow, buildBottomHudBarLayoutParams())
                syncPlayCompliantBottomLeftClearance(
                    playCompliantModeEnabled = RadarAppState.playCompliantAaLayoutEnabled.value,
                    isActiveNavigation = RadarAppState.activeDestination.value != null
                )
                if (topStack.paddingTop != 0) {
                    topStack.setPadding(topStack.paddingLeft, 0, topStack.paddingRight, topStack.paddingBottom)
                }
                if (topStack.translationY != 0f) {
                    topStack.translationY = 0f
                }
                applyFrameLayoutParamsIfChanged(topStack, buildTopRightStackLayoutParams())
                applyFrameLayoutParamsIfChanged(screen.tripSummaryOverlay, buildTripSummaryLayoutParams())
                applyFrameLayoutParamsIfChanged(screen.routeOverviewOverlay, buildRouteOverviewOverlayLayoutParams())
                applyFrameLayoutParamsIfChanged(screen.incidentReportOverlay, buildIncidentReportOverlayLayoutParams())
                syncDynamicTopClearance()
                syncCompactBottomTickerVisibility()
                if (map.width > 0 && map.height > 0) {
                    syncHudSafeZonesInternal(allowDeferBottomLayout = true)
                }
                publishViewportDiagnosticsIfChanged()
            } finally {
                isSyncingHudSafeZones = false
            }
        }
    }

    internal fun scheduleOneShotPostSurfaceReanchor(delayMs: Long = POST_SURFACE_REANCHOR_DELAY_MS) {
        mainHandler.removeCallbacks(postSurfaceReanchorRunnable)
        hasExecutedPostSurfaceReanchor = false
        isPostSurfaceReanchorPending = true
        mainHandler.postDelayed(postSurfaceReanchorRunnable, delayMs.coerceIn(300L, 500L))
    }

    private val deferredHudSafeZoneSyncRunnable = Runnable {
        isHudSafeZoneSyncPending = false
        if (isSyncingHudSafeZones || isSyncingBottomHudLayout) {
            if (pendingAutoTelemetrySlotSync) {
                scheduleDeferredHudSafeZoneSync()
            }
            return@Runnable
        }
        if (screen.osmMapView == null) {
            pendingAutoTelemetrySlotSync = false
            return@Runnable
        }
        if (isHudHierarchyInLayout()) {
            scheduleDeferredHudSafeZoneSync()
            return@Runnable
        }
        val shouldSyncTelemetrySlot = pendingAutoTelemetrySlotSync
        pendingAutoTelemetrySlotSync = false
        isSyncingHudSafeZones = true
        try {
            syncDynamicTopClearance()
            if (shouldSyncTelemetrySlot) {
                syncAutoTelemetrySlotLayout()
            }
            syncCompactBottomTickerVisibility()
            syncHudSafeZonesInternal(allowDeferBottomLayout = true)
        } finally {
            isSyncingHudSafeZones = false
        }
    }

    private val deferredBottomHudLayoutSyncRunnable = Runnable {
        isBottomHudLayoutSyncPending = false
        if (isSyncingBottomHudLayout || isSyncingHudSafeZones) return@Runnable
        if (screen.persistentHudLayer == null || screen.bottomHudBarRow == null) return@Runnable
        if (isHudHierarchyInLayout()) {
            scheduleDeferredBottomHudLayoutSync()
            return@Runnable
        }
        performBottomHudLayoutSyncNow()
        if (screen.osmMapView != null && !isSyncingHudSafeZones) {
            isSyncingHudSafeZones = true
            try {
                syncHudSafeZonesInternal(allowDeferBottomLayout = false)
            } finally {
                isSyncingHudSafeZones = false
            }
        }
    }

    private fun isHudHierarchyInLayout(): Boolean {
        return screen.osmMapView?.isInLayout == true ||
            screen.persistentHudLayer?.isInLayout == true ||
            screen.bottomHudBarRow?.isInLayout == true ||
            screen.bottomLeftContainer?.isInLayout == true ||
            screen.hudContainer?.isInLayout == true
    }

    internal fun scheduleDeferredHudSafeZoneSync(includeTelemetrySlotSync: Boolean = false) {
        if (includeTelemetrySlotSync) {
            pendingAutoTelemetrySlotSync = true
        }
        if (isHudSafeZoneSyncPending) return
        isHudSafeZoneSyncPending = true
        mainHandler.post(deferredHudSafeZoneSyncRunnable)
    }

    private fun scheduleDeferredBottomHudLayoutSync() {
        if (isBottomHudLayoutSyncPending) return
        isBottomHudLayoutSyncPending = true
        mainHandler.post(deferredBottomHudLayoutSyncRunnable)
    }

    private fun attachHudSafeZoneListener(view: View) {
        view.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        view.addOnLayoutChangeListener(hudSafeZoneLayoutListener)
    }

    private fun attachTopClearanceLayoutListener(view: View) {
        view.removeOnLayoutChangeListener(topClearanceLayoutListener)
        view.addOnLayoutChangeListener(topClearanceLayoutListener)
    }

    private var isSyncingTopClearanceFromLayout: Boolean = false
    private var isPostLayoutTopClearanceReconcilePending: Boolean = false

    private val postLayoutTopClearanceReconcileRunnable = Runnable {
        isPostLayoutTopClearanceReconcilePending = false
        if (screen.topRightContainer == null || isSyncingTopClearanceFromLayout) return@Runnable
        if (isHudHierarchyInLayout()) {
            schedulePostLayoutTopClearanceReconcile()
            return@Runnable
        }
        syncDynamicTopClearance()
    }

    private fun schedulePostLayoutTopClearanceReconcile() {
        if (isPostLayoutTopClearanceReconcilePending) return
        isPostLayoutTopClearanceReconcilePending = true
        mainHandler.post(postLayoutTopClearanceReconcileRunnable)
    }

    private val thinNavHoldExpiryRunnable = Runnable {
        if (screen.turnManeuverView != null) {
            updateTurnManeuverOverlay()
        }
    }

    private fun cancelThinNavHoldExpiry() {
        mainHandler.removeCallbacks(thinNavHoldExpiryRunnable)
    }

    /**
     * `AUD-10`: Same-frame layout listener attached to `screen.topRightContainer` and
     * `screen.topLeftTurnStackView` so `AutoFasterRoutePromptView` (`topCenterTransientStack`)
     * and `rightActionRailView` track Thin Nav expand/collapse immediately without 1-frame overlap.
     */
    internal val topClearanceLayoutListener =
        View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (isSyncingTopClearanceFromLayout) return@OnLayoutChangeListener
            val sizeOrVerticalSpanChanged =
                (bottom - top) != (oldBottom - oldTop) ||
                    top != oldTop ||
                    bottom != oldBottom ||
                    (right - left) != (oldRight - oldLeft)
            if (!sizeOrVerticalSpanChanged) return@OnLayoutChangeListener
            isSyncingTopClearanceFromLayout = true
            try {
                syncDynamicTopClearance()
                if (isHudHierarchyInLayout()) {
                    schedulePostLayoutTopClearanceReconcile()
                }
            } finally {
                isSyncingTopClearanceFromLayout = false
            }
        }

    internal val hudSafeZoneLayoutListener =
        View.OnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (isSyncingHudSafeZones || isSyncingBottomHudLayout) {
                return@OnLayoutChangeListener
            }
            val boundsChanged = left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom
            if (!boundsChanged && !view.isLayoutRequested) {
                return@OnLayoutChangeListener
            }
            scheduleDeferredHudSafeZoneSync()
        }

    internal fun attachHudHierarchy(
        root: FrameLayout,
        mapView: MapView,
        initialIsDark: Boolean
    ) {
        val carContext = screen.carContext

        // ── Layer 1: Persistent HUD Layer strictly pinned to stableArea edges ──
        val persistentLayer = FrameLayout(carContext).apply {
            setPadding(0, 0, 0, 0)
            clipToPadding = false
            clipChildren = false
        }
        screen.persistentHudLayer = persistentLayer
        root.addView(
            persistentLayer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // ── Layer 2: Independent Transient Overlay Layer floating above the HUD ──
        // Decouples alert banners, faster-route notices, route overview, report picker,
        // and trip debrief from persistent HUD layout containers so zero reflow occurs.
        val transientLayer = FrameLayout(carContext).apply {
            setPadding(0, 0, 0, 0)
            clipToPadding = false
            clipChildren = false
        }
        screen.transientOverlayLayer = transientLayer
        root.addView(
            transientLayer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val overlay = buildHudOverlayView(carContext)
        screen.hudContainer = overlay

        val density = screen.viewportMetrics.surfaceDensity

        // ── 1.1 Persistent Top Row (Top-Left Turn + NEXT/THEN + Hazard Column | 16-24dp Gap | Top-Right SESSION Card) ──
        val topBarStack = LinearLayout(carContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            setPadding(0, 0, 0, 0)
        }
        val topMergedRow = LinearLayout(carContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, 0, 0, 0)
            layoutParams = buildTopMergedRowLayoutParams()
        }
        screen.topMergedRowView = topMergedRow
        val initialSatelliteHalo = RadarAppState.settings.value.mapViewTheme == MapViewTheme.SATELLITE
        val turnCard = TurnManeuverHudView(carContext).apply {
            setCompactTopBarMode(true)
            setSatelliteHaloEnabled(initialSatelliteHalo)
            refreshTheme(initialIsDark)
            visibility = View.VISIBLE
        }
        val secondaryPill = SecondaryTurnPreviewHudView(carContext).apply {
            setSatelliteHaloEnabled(initialSatelliteHalo)
            refreshTheme(initialIsDark)
            visibility = View.GONE
        }
        val thenPill = SecondaryTurnPreviewHudView(carContext).apply {
            setSatelliteHaloEnabled(initialSatelliteHalo)
            refreshTheme(initialIsDark)
            visibility = View.GONE
        }
        val wazeHazardCard = TopLeftWazeHazardHudView(carContext).apply {
            onDismissWazeAlert = { handleWazeBannerTap() }
            visibility = View.GONE
        }
        val expandLeftForEv = TurnSubPillBinder.hasActiveEvEfficiencyReadout(RadarAppState.evTelemetryState.value)
        val playCompliantClamp = RadarAppState.playCompliantAaLayoutEnabled.value
        lastAppliedTopLeftEvExpanded = expandLeftForEv
        val turnStack = TopLeftCascadingTurnStackView(
            context = carContext,
            primaryTurnView = turnCard,
            secondaryPillView = secondaryPill,
            hazardAlertView = wazeHazardCard,
            thenPillView = thenPill
        ).apply {
            setSatelliteHaloEnabled(initialSatelliteHalo)
            applyViewportConstraints(
                metrics = screen.viewportMetrics,
                expandForEvTelemetry = expandLeftForEv,
                playCompliantClamp = playCompliantClamp
            )
        }
        screen.topLeftTurnStackView = turnStack
        screen.startupDestinationChipsView = turnStack.startupChipsView
        screen.topLeftWazeHazardView = wazeHazardCard
        screen.turnManeuverView = turnCard
        screen.secondaryTurnPreviewView = secondaryPill
        screen.thenTurnPreviewView = thenPill
        RadarAppState.requestRefreshFavoriteEtas(force = false)
        startStartupChipsTimeoutLoop()
        topMergedRow.addView(
            turnStack,
            buildTopLeftTurnColumnLayoutParams()
        )

        // Flexible middle spacer with minimum width >= 16dp (20dp on SYNC 4A, >= 16dp on compact)
        // so the top-left Turn column and top-right SESSION card always maintain >= 16dp horizontal clearance.
        val topRowGapSpacer = View(carContext).apply {
            val minTurnSessionGapPx = (AutoViewportMetrics.MIN_TURN_SESSION_CLEARANCE_DP *
                screen.viewportMetrics.surfaceDensity.coerceAtLeast(1f)).roundToInt()
            minimumWidth = maxOf(screen.viewportMetrics.topRowInterCardGapPx, minTurnSessionGapPx)
        }
        topMergedRow.addView(
            topRowGapSpacer,
            LinearLayout.LayoutParams(
                0,
                1,
                1.0f
            )
        )

        val sessionPanel = DrivingSessionPanelView(carContext).apply {
            setCompactTopBarMode(true)
            setUltraCompactSingleRowMode(screen.viewportMetrics.useCompactSessionWithAlertHide)
            setSatelliteHaloEnabled(initialSatelliteHalo)
            visibility = View.VISIBLE
        }
        screen.drivingSessionPanelView = sessionPanel
        topMergedRow.addView(
            sessionPanel,
            buildTopRightSessionCardLayoutParams()
        )
        topBarStack.addView(topMergedRow)
        screen.topRightContainer = topBarStack
        syncSessionPanelParentingAndLayoutParams()
        persistentLayer.addView(topBarStack, buildTopRightStackLayoutParams())

        // ── 1.2 Decoupled 3-Button Action Pill pinned to right edge or above bottom-right pod ──
        val actionRail = AutoRightActionRailView(carContext).apply {
            setCompactLowDpiMode(screen.viewportMetrics.isCompactLowDpi)
            setHorizontalMode(screen.viewportMetrics.isHorizontalRightRail)
            updateState(
                isNight = initialIsDark,
                isNavigating = RadarAppState.activeDestination.value != null
            )
            visibility = View.VISIBLE
        }
        screen.rightActionRailView = actionRail
        persistentLayer.addView(actionRail, buildRightActionRailLayoutParams())

        // ── 1.2b Right-Side Multi-Bogey Radar Card + Play-Compliant Waze Slot + Hotspot Countdown Column (below SESSION) ──
        val radarAlertCard = TopRightAlertHudView(carContext).apply {
            applyCapabilities(screen.activeDetectorCapabilities)
            setCompactHeightMode(screen.viewportMetrics.isCompactHeightViewport)
            onDisarmLaserJammer = { dispatchOneWayLaserJammerDisarm() }
            onMuteAlert = { dispatchRadarAlertMuteFromCard() }
            onUnmuteAlert = { dispatchRadarAlertUnmuteFromCard() }
            visibility = View.GONE
        }
        laserJammerStateObserverJob?.cancel()
        laserJammerStateObserverJob = screen.screenScope.launch(Dispatchers.Main.immediate) {
            RadarAppState.laserJammerState.drop(1).collect {
                updateTopRightAlertOverlay(syncBottomTicker = false)
            }
        }
        rlcCameraAlertStateObserverJob?.cancel()
        rlcCameraAlertStateObserverJob = screen.screenScope.launch(Dispatchers.Main.immediate) {
            launch {
                RadarAppState.corroboratedRlcPillActive.drop(1).collect {
                    updateTopRightAlertOverlay(syncBottomTicker = false)
                }
            }
            launch {
                val initAlert = RadarAppState.activeCameraAlert.value
                var lastCameraBannerKey: StaticCameraBannerRenderKey? = buildStaticCameraBannerRenderKey(
                    activeCameraAlert = initAlert,
                    speedMph = screen.speedMph,
                    speedLimitMph = screen.speedLimitMph,
                    settings = RadarAppState.settings.value,
                    isDismissed = initAlert != null &&
                        RadarAppState.isSabreAlertDismissed(
                            alertId = initAlert.camera.id,
                            type = SabreAlertType.CAMERA
                        )
                )
                var lastMrcdSuppressedCamId: String? = initAlert?.camera?.id?.takeIf {
                    shouldSuppressStaticCameraBannerForLiveMrcdRf(initAlert)
                }
                RadarAppState.activeCameraAlert.drop(1).collect { alert ->
                    val currentSettings = RadarAppState.settings.value
                    val isDismissed = alert != null &&
                        RadarAppState.isSabreAlertDismissed(
                            alertId = alert.camera.id,
                            type = SabreAlertType.CAMERA
                        )
                    val nextKey = buildStaticCameraBannerRenderKey(
                        activeCameraAlert = alert,
                        speedMph = screen.speedMph,
                        speedLimitMph = screen.speedLimitMph,
                        settings = currentSettings,
                        isDismissed = isDismissed
                    )
                    val nextMrcdSuppressedCamId = alert?.camera?.id?.takeIf {
                        shouldSuppressStaticCameraBannerForLiveMrcdRf(alert)
                    }
                    if (nextKey != lastCameraBannerKey || nextMrcdSuppressedCamId != lastMrcdSuppressedCamId) {
                        lastCameraBannerKey = nextKey
                        lastMrcdSuppressedCamId = nextMrcdSuppressedCamId
                        updateTopRightAlertOverlay(syncBottomTicker = true)
                    }
                }
            }
        }
        evTelemetryStateObserverJob?.cancel()
        evTelemetryStateObserverJob = screen.screenScope.launch(Dispatchers.Main.immediate) {
            var lastEvDisplayKey: EvTurnHudDisplayKey? = buildEvTurnHudDisplayKey(
                evTelemetry = RadarAppState.evTelemetryState.value
            )
            launch {
                RadarAppState.evTelemetryState.drop(1).collect { evState ->
                    val nextEvDisplayKey = buildEvTurnHudDisplayKey(evTelemetry = evState)
                    if (nextEvDisplayKey != lastEvDisplayKey) {
                        lastEvDisplayKey = nextEvDisplayKey
                        updateTurnManeuverOverlay()
                    }
                    if (screen.isRouteOverviewMode) {
                        updateRouteOverviewOverlay()
                    }
                }
            }
            launch {
                combine(
                    RadarAppState.activeVehicleProfile.map { it.evEfficiencyUnit },
                    RadarAppState.settings.map { it.useMetricUnits }
                ) { pref, metric ->
                    pref to metric
                }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { (pref, metric) ->
                        lastEvDisplayKey = buildEvTurnHudDisplayKey(
                            evTelemetry = RadarAppState.evTelemetryState.value,
                            useMetricUnits = metric,
                            efficiencyUnit = EvEfficiencyUnit.resolve(pref, metric)
                        )
                        updateTurnManeuverOverlay()
                    }
            }
        }
        aaDisplayConfigObserverJob?.cancel()
        aaDisplayConfigObserverJob = screen.screenScope.launch(Dispatchers.Main.immediate) {
            RadarAppState.activeVehicleProfile
                .map { it.toAaDisplayConfig() }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    refreshAllOverlayBounds()
                    updateDrivingSessionOverlay()
                    updateTopRightAlertOverlay(syncBottomTicker = false)
                    updateRightActionRail()
                    scheduleDeferredHudSafeZoneSync()
                }
        }
        quickRerouteDeltaObserverJob?.cancel()
        quickRerouteDeltaObserverJob = screen.screenScope.launch(Dispatchers.Main.immediate) {
            launch {
                RadarAppState.quickRerouteCandidateDelta.drop(1).collect {
                    updateTurnManeuverOverlay()
                }
            }
            launch {
                RadarAppState.quickRerouteCycleDeltaNotice.drop(1).collect {
                    updateTurnManeuverOverlay()
                }
            }
            launch {
                RadarAppState.corridorSwapGeneration.drop(1).collect {
                    updateTurnManeuverOverlay()
                }
            }
            launch {
                RadarAppState.routeAlternatives
                    .map { it.size > 1 }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect {
                        updateTurnManeuverOverlay()
                    }
            }
        }
        val playCompliantWazeCard = TopLeftWazeHazardHudView(carContext).apply {
            useRightSlotWidth = true
            onDismissWazeAlert = { handleWazeBannerTap() }
            visibility = View.GONE
        }
        val hotspotCard = HotspotCountdownAlertView(carContext).apply {
            visibility = View.GONE
        }
        val rightAlertStack = LinearLayout(carContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            clipChildren = true
            clipToPadding = true
            addView(
                radarAlertCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                playCompliantWazeCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                hotspotCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (6f * density).roundToInt()
                }
            )
        }
        screen.topRightAlertView = radarAlertCard
        screen.playCompliantWazeAlertView = playCompliantWazeCard
        screen.hotspotCountdownAlertView = hotspotCard
        screen.rightAlertStackContainer = rightAlertStack
        persistentLayer.addView(rightAlertStack, buildRightAlertStackLayoutParams())

        // ── 1.3 Unified Bottom HUD Bar Row (REPORT + Risk/Mute + Traffic | Flex Slot | SPEED/LIMIT/R8) ──
        val uniformRowHeightPx = (48f * density).roundToInt()
        val rowGapPx = (8f * density).roundToInt()
        val bottomControlsRow = LinearLayout(carContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            minimumHeight = uniformRowHeightPx
        }
        val reportTrigger = AutoQuickReportButtonView(carContext).apply {
            applyTheme(initialIsDark)
            visibility = if (RadarAppState.isWzSabreInstalled.value) View.VISIBLE else View.GONE
        }
        screen.quickReportButton = reportTrigger
        bottomControlsRow.addView(
            reportTrigger,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                uniformRowHeightPx
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = rowGapPx
            }
        )

        val riskBadge = RiskCircleBadgeView(carContext).apply {
            setBottomBarCompactMode(true)
            minimumWidth = uniformRowHeightPx
            minimumHeight = uniformRowHeightPx
            updateRisk(
                score = screen.enforcementRisk.score,
                isNight = initialIsDark,
                isMuted = resolveRiskBadgeMutedState()
            )
            visibility = View.VISIBLE
        }
        screen.riskCircleBadgeView = riskBadge
        bottomControlsRow.addView(
            riskBadge,
            LinearLayout.LayoutParams(
                uniformRowHeightPx,
                uniformRowHeightPx
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = rowGapPx
                weight = 0f
            }
        )

        val trafficBox = TrafficStatusBoxView(carContext).apply {
            setBottomBarCompactMode(true)
            visibility = View.VISIBLE
        }
        screen.trafficStatusBoxView = trafficBox
        bottomControlsRow.addView(
            trafficBox,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                uniformRowHeightPx
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
        )
        screen.bottomLeftContainer = bottomControlsRow

        val compactTickerText = TextView(carContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(
                (10f * density).roundToInt(),
                (5f * density).roundToInt(),
                (10f * density).roundToInt(),
                (5f * density).roundToInt()
            )
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                // High-contrast dark translucent pill/scrim (#CC0B0F17) for satellite legibility
                setColor(0xCC0B0F17.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(145, 56, 189, 248))
            }
            visibility = View.GONE
        }
        screen.compactBottomTickerText = compactTickerText

        val middleTickerSlot = LinearLayout(carContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            addView(
                compactTickerText,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        screen.compactBottomTickerSlot = middleTickerSlot

        val unifiedBottomRow = LinearLayout(carContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            clipChildren = false
            clipToPadding = false
            addView(
                bottomControlsRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.BOTTOM
                }
            )
            addView(
                middleTickerSlot,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    gravity = Gravity.BOTTOM
                    marginStart = (8f * density).roundToInt()
                    marginEnd = (8f * density).roundToInt()
                }
            )
            addView(
                overlay,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.BOTTOM
                }
            )
        }
        screen.bottomHudBarRow = unifiedBottomRow
        persistentLayer.addView(unifiedBottomRow, buildBottomHudBarLayoutParams())
        syncPlayCompliantBottomLeftClearance(
            playCompliantModeEnabled = RadarAppState.playCompliantAaLayoutEnabled.value,
            isActiveNavigation = RadarAppState.activeDestination.value != null
        )

        // ── 2.1 Independent Top-Center Transient Overlay Stack (Faster Route Prompt below top row) ──
        screen.topAlertSubStack = null
        val transientCenterStack = LinearLayout(carContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            clipChildren = false
            clipToPadding = false
        }

        val fasterRoutePrompt = AutoFasterRoutePromptView(carContext).apply {
            applyTheme(initialIsDark)
            visibility = View.GONE
        }
        screen.fasterRoutePromptView = fasterRoutePrompt
        transientCenterStack.addView(
            fasterRoutePrompt,
            buildFasterRoutePromptLayoutParams()
        )
        screen.topCenterTransientStack = transientCenterStack
        transientLayer.addView(transientCenterStack, buildTopCenterTransientStackLayoutParams())

        // ── 2.2 Modal / Floating Overlays in Transient Layer ──
        val summaryOverlay = TripSummaryOverlayView(carContext).apply {
            visibility = View.GONE
            addOnLayoutChangeListener(arrivalSummaryLayoutListener)
        }
        screen.tripSummaryOverlay = summaryOverlay
        transientLayer.addView(summaryOverlay, buildTripSummaryLayoutParams())

        val overviewOverlay = AutoRouteOverviewOverlayView(carContext).apply {
            applyTheme(initialIsDark)
            visibility = View.GONE
        }
        val fallbackNoticeView = TextView(carContext).apply {
            textSize = 12f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            visibility = View.GONE
            val density = carContext.resources.displayMetrics.density
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2f * density).roundToInt()
            }
        }
        (overviewOverlay.getChildAt(0) as? LinearLayout)?.let { leftCol ->
            leftCol.addView(fallbackNoticeView, minOf(3, leftCol.childCount))
        }
        screen.routeOverviewOverlay = overviewOverlay
        screen.routeOverviewFallbackNoticeView = fallbackNoticeView
        transientLayer.addView(overviewOverlay, buildRouteOverviewOverlayLayoutParams())

        val reportOverlay = AutoIncidentReportOverlayView(carContext).apply {
            applyTheme(initialIsDark)
            visibility = View.GONE
        }
        screen.incidentReportOverlay = reportOverlay
        transientLayer.addView(reportOverlay, buildIncidentReportOverlayLayoutParams())

        applyCompactLowDpiToHudViews()

        attachTopClearanceLayoutListener(topBarStack)
        attachTopClearanceLayoutListener(turnStack)

        attachHudSafeZoneListener(mapView)
        attachHudSafeZoneListener(overlay)
        attachHudSafeZoneListener(actionRail)
        attachHudSafeZoneListener(unifiedBottomRow)
        attachHudSafeZoneListener(topBarStack)
        attachHudSafeZoneListener(turnStack)
        attachHudSafeZoneListener(sessionPanel)
        attachHudSafeZoneListener(rightAlertStack)
        attachHudSafeZoneListener(radarAlertCard)
        attachHudSafeZoneListener(playCompliantWazeCard)
        attachHudSafeZoneListener(hotspotCard)
        attachHudSafeZoneListener(wazeHazardCard)
        attachHudSafeZoneListener(transientCenterStack)
        attachHudSafeZoneListener(bottomControlsRow)
        attachHudSafeZoneListener(middleTickerSlot)
    }

    internal fun syncInitialOverlaysAfterShow(root: FrameLayout) {
        recomputeViewportMetrics()
        syncSessionPanelParentingAndLayoutParams()
        applyCompactLowDpiToHudViews()
        updateHudOverlay()
        updateTopCornerBadges()
        updateTurnManeuverOverlay()
        updateDrivingSessionOverlay()
        updateHotspotCountdownOverlay()
        updateTopRightAlertOverlay()
        updateRightActionRail()
        updateFasterRoutePromptOverlay()
        updateTripSummaryOverlay()
        updateRouteOverviewOverlay()
        publishViewportDiagnosticsIfChanged()
        scheduleDeferredHudSafeZoneSync()
        if (screen.completedTripSummary != null) {
            root.post {
                if (screen.completedTripSummary != null) {
                    screen.surfaceController.frameArrivalFullRouteCamera(animate = true)
                }
            }
        }
        scheduleOneShotPostSurfaceReanchor()
    }

    internal fun recomputeViewportMetrics(isStableAreaChange: Boolean = false): AutoViewportMetrics {
        val rawW = screen.surfaceWidth
        val rawH = screen.surfaceHeight
        val rawDpi = screen.surfaceDpi
        val safeW = rawW.coerceAtLeast(0)
        val safeH = rawH.coerceAtLeast(0)
        val safeDpi = rawDpi.coerceAtLeast(0)
        val fallbackDensity = screen.carContext.resources.displayMetrics.density
        val resolvedDensity = if (safeDpi > 0) {
            (safeDpi / 160f).coerceIn(0.75f, 4.0f)
        } else {
            fallbackDensity.coerceIn(0.75f, 4.0f)
        }
        val rawVis = screen.lastVisibleArea
        val rawStable = screen.lastStableArea
        val visLeft = rawVis.left
        val visTop = rawVis.top
        val visRight = rawVis.right
        val visBottom = rawVis.bottom
        val stableLeft = rawStable.left
        val stableTop = rawStable.top
        val stableRight = rawStable.right
        val stableBottom = rawStable.bottom

        val hasVisibleArea = visLeft < visRight && visTop < visBottom
        val hasStableArea = stableLeft < stableRight && stableTop < stableBottom
        val currentStableCopy = if (hasStableArea) Rect(stableLeft, stableTop, stableRight, stableBottom) else null
        val becameVisibleForFirstTime = hasVisibleArea && !lastLatchHadVisibleArea
        val effectiveIsStableChange = isStableAreaChange ||
            lastLatchedStableRect != currentStableCopy ||
            becameVisibleForFirstTime
        lastLatchedStableRect = currentStableCopy
        lastLatchHadVisibleArea = hasVisibleArea

        val visibleBounds = if (hasVisibleArea) {
            ViewportBoundsPx(
                left = visLeft,
                top = visTop,
                right = visRight,
                bottom = visBottom
            )
        } else {
            ViewportBoundsPx.EMPTY
        }
        val stableBounds = if (hasStableArea) {
            ViewportBoundsPx(
                left = stableLeft,
                top = stableTop,
                right = stableRight,
                bottom = stableBottom
            )
        } else {
            null
        }
        activeShapeLatch = AaDisplayGeometryResolver.resolveLatchedShape(
            previous = activeShapeLatch,
            surfaceWidthPx = safeW,
            surfaceHeightPx = safeH,
            surfaceDpi = safeDpi,
            density = resolvedDensity,
            visibleBounds = visibleBounds,
            stableBounds = stableBounds,
            isStableAreaChange = effectiveIsStableChange
        )
        val topHudFontScale = RadarAppState.topHudFontScale.value
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val aaDisplayConfig = RadarAppState.activeVehicleProfile.value.toAaDisplayConfig()
        val effectiveShapeForWing = aaDisplayConfig.shapeOverride.resolve(
            activeShapeLatch?.classification?.detectedShape ?: AaDisplayShapeClass.STANDARD_RECT
        )
        val willUseRightWingOverhang = effectiveShapeForWing == AaDisplayShapeClass.RIGHT_WING_TEARDROP &&
            !playCompliant &&
            (aaDisplayConfig.shapeOverride == AaDisplayShapeOverride.RIGHT_WING_TEARDROP ||
                aaDisplayConfig.autoWingConfirmed)
        if (!willUseRightWingOverhang) {
            wingFallbackToSafeBoxActive = false
        }

        val inputKey = buildViewportComputeInputKey(
            visLeft = visLeft,
            visTop = visTop,
            visRight = visRight,
            visBottom = visBottom,
            stableLeft = stableLeft,
            stableTop = stableTop,
            stableRight = stableRight,
            stableBottom = stableBottom,
            surfaceW = rawW,
            surfaceH = rawH,
            surfaceDpi = rawDpi,
            fallbackDensity = fallbackDensity,
            topHudFontScale = topHudFontScale,
            playCompliant = playCompliant,
            displayConfig = aaDisplayConfig,
            shapeLatch = activeShapeLatch
        )
        val cached = lastComputedMetrics
        if (cached != null &&
            inputKey == lastViewportComputeKey &&
            activeShapeLatch === lastMemoShapeLatch &&
            screen.viewportMetrics === cached
        ) {
            if (!cached.useRightWingOverhang) {
                wingFallbackToSafeBoxActive = false
            }
            return cached
        }

        val computed = AutoViewportMetrics.compute(
            surfaceWidthPx = rawW,
            surfaceHeightPx = rawH,
            surfaceDpi = rawDpi,
            visibleArea = rawVis,
            stableArea = rawStable,
            fallbackDensity = fallbackDensity,
            topHudFontScale = topHudFontScale,
            playCompliantModeEnabled = playCompliant,
            aaDisplayConfig = aaDisplayConfig,
            shapeLatch = activeShapeLatch
        )
        if (!computed.useRightWingOverhang) {
            wingFallbackToSafeBoxActive = false
        }
        lastViewportComputeKey = inputKey
        lastMemoShapeLatch = activeShapeLatch
        lastComputedMetrics = computed
        screen.viewportMetrics = computed
        return computed
    }

    internal fun publishViewportDiagnosticsIfChanged() {
        val metrics = screen.viewportMetrics
        if (metrics.surfaceWidthPx <= 0 || metrics.surfaceHeightPx <= 0) return
        val profile = RadarAppState.activeVehicleProfile.value
        val visibleBounds = ViewportBoundsPx(
            left = metrics.visibleRect.left,
            top = metrics.visibleRect.top,
            right = metrics.visibleRect.right,
            bottom = metrics.visibleRect.bottom
        )
        val stableBounds = if (!screen.lastStableArea.isEmpty) {
            ViewportBoundsPx(
                left = metrics.stableRect.left,
                top = metrics.stableRect.top,
                right = metrics.stableRect.right,
                bottom = metrics.stableRect.bottom
            )
        } else {
            ViewportBoundsPx.EMPTY
        }
        val snap = AaViewportDiagnosticsSnapshot(
            isLiveSession = true,
            capturedAtMs = System.currentTimeMillis(),
            surfaceWidthPx = metrics.surfaceWidthPx,
            surfaceHeightPx = metrics.surfaceHeightPx,
            surfaceDpi = metrics.surfaceDpi,
            surfaceDensity = metrics.surfaceDensity,
            visibleBounds = visibleBounds,
            stableBounds = stableBounds,
            leftOverhangRatio = metrics.leftOverhangRatio,
            topOverhangRatio = metrics.topOverhangRatio,
            rightOverhangRatio = metrics.rightOverhangRatio,
            bottomOverhangRatio = metrics.bottomOverhangRatio,
            persistentLeftOverhangDp = metrics.persistentLeftOverhangDp,
            persistentTopOverhangDp = metrics.persistentTopOverhangDp,
            persistentRightOverhangDp = metrics.persistentRightOverhangDp,
            persistentBottomOverhangDp = metrics.persistentBottomOverhangDp,
            detectedShape = metrics.detectedShapeClass,
            effectiveShape = metrics.effectiveShapeClass,
            effectiveSessionBarMode = metrics.effectiveSessionBarMode,
            effectiveRightControlsLayout = metrics.effectiveRightControlsLayout,
            useRightWingOverhang = metrics.useRightWingOverhang && !wingFallbackToSafeBoxActive,
            isCompactLowDpi = metrics.isCompactLowDpi,
            isCompactHeightViewport = metrics.isCompactHeightViewport,
            playCompliantModeActive = RadarAppState.playCompliantAaLayoutEnabled.value,
            activeVehicleKey = buildAaActiveVehicleKey(profile.avatarModel.name, profile.id),
            activeDisplayConfig = metrics.appliedDisplayConfig
        )
        if (RadarAppState.publishLiveAaViewportDiagnostics(snap)) {
            SettingsStore.persistLastSeenAaViewportAsync(
                screen.carContext.applicationContext,
                snap
            )
            CarHardwareSnoopLogger.recordViewportGeometry(snap)
        }
    }

    internal fun applyCompactLowDpiToHudViews() {
        val lowDpi = screen.viewportMetrics.isCompactLowDpi
        val compactHeight = screen.viewportMetrics.isCompactHeightViewport
        val compactSession = screen.viewportMetrics.useCompactSessionWithAlertHide
        val topFontScale = screen.viewportMetrics.topHudFontScale
        val density = screen.viewportMetrics.surfaceDensity
        screen.hudGaugeView?.setCompactLowDpiMode(lowDpi)
        screen.rightActionRailView?.setCompactLowDpiMode(lowDpi)
        screen.rightActionRailView?.setHorizontalMode(screen.viewportMetrics.isHorizontalRightRail)
        screen.hudContainer?.let { container ->
            if (lowDpi) {
                val hPad = (AutoHudTextFit.COMPACT_CARD_PADDING_DP * density).roundToInt()
                val vPad = (AutoHudTextFit.COMPACT_CARD_VERTICAL_PADDING_DP * density).roundToInt()
                container.setPadding(hPad, vPad, hPad, vPad)
            } else {
                container.setPadding(
                    (12f * density).roundToInt(),
                    (8f * density).roundToInt(),
                    (12f * density).roundToInt(),
                    (8f * density).roundToInt()
                )
            }
        }
        screen.hudSabreText?.let { AutoHudTextFit.applyScaledSingleLineText(it, 13f, isCompactLowDpi = lowDpi) }
        screen.hudVoiceText?.let { AutoHudTextFit.applyScaledSingleLineText(it, 13.5f, isCompactLowDpi = lowDpi) }
        screen.compactBottomTickerText?.let {
            AutoHudTextFit.applyScaledSingleLineText(it, 12.5f, isCompactLowDpi = lowDpi)
        }
        screen.detectorStatusPillView?.setCompactLowDpiMode(lowDpi)
        screen.riskCircleBadgeView?.setCompactLowDpiMode(lowDpi)
        screen.trafficStatusBoxView?.setCompactLowDpiMode(lowDpi)
        screen.quickReportButton?.setCompactLowDpiMode(lowDpi)
        screen.topRightAlertView?.setCompactLowDpiMode(lowDpi)
        screen.topRightAlertView?.setCompactHeightMode(compactHeight)
        screen.topRightAlertView?.setTopHudFontScale(topFontScale)
        screen.topLeftWazeHazardView?.setCompactLowDpiMode(lowDpi)
        screen.topLeftWazeHazardView?.setTopHudFontScale(topFontScale)
        screen.playCompliantWazeAlertView?.setCompactLowDpiMode(lowDpi)
        screen.playCompliantWazeAlertView?.setTopHudFontScale(topFontScale)
        screen.hotspotCountdownAlertView?.setCompactLowDpiMode(lowDpi)
        screen.hotspotCountdownAlertView?.setTopHudFontScale(topFontScale)
        screen.drivingSessionPanelView?.setCompactLowDpiMode(lowDpi)
        screen.drivingSessionPanelView?.setUltraCompactSingleRowMode(compactSession)
        screen.drivingSessionPanelView?.setTopHudFontScale(topFontScale)
        if (!compactSession && (screen.isSessionHiddenForAlert || screen.sessionAlertRestoreJob != null)) {
            syncSessionVisibilityForActiveAlert(isRadarOrLaserAlertVisible = false)
        }
        screen.topLeftTurnStackView?.setCompactLowDpiMode(lowDpi)
        screen.topLeftTurnStackView?.setTopHudFontScale(topFontScale)
        screen.turnManeuverView?.setCompactLowDpiMode(lowDpi)
        screen.turnManeuverView?.setTopHudFontScale(topFontScale)
        screen.secondaryTurnPreviewView?.setCompactLowDpiMode(lowDpi)
        screen.secondaryTurnPreviewView?.setTopHudFontScale(topFontScale)
        screen.thenTurnPreviewView?.setCompactLowDpiMode(lowDpi)
        screen.thenTurnPreviewView?.setTopHudFontScale(topFontScale)
        screen.fasterRoutePromptView?.setCompactLowDpiMode(lowDpi)
        screen.routeOverviewOverlay?.setCompactLowDpiMode(lowDpi)
        screen.routeOverviewFallbackNoticeView?.let {
            AutoHudTextFit.applyScaledSingleLineText(it, 12f, isCompactLowDpi = lowDpi)
        }
        syncAutoTelemetrySlotLayout()
        syncCompactBottomTickerVisibility()
    }

    private fun applyFrameLayoutParamsIfChanged(
        view: View?,
        desiredLp: FrameLayout.LayoutParams
    ): Boolean {
        val target = view ?: return false
        val curLp = target.layoutParams as? FrameLayout.LayoutParams
        val changed = curLp == null || hasFrameLayoutMarginsOrSizeChanged(
            curWidth = curLp.width,
            curHeight = curLp.height,
            curGravity = curLp.gravity,
            curLeftMargin = curLp.leftMargin,
            curTopMargin = curLp.topMargin,
            curRightMargin = curLp.rightMargin,
            curBottomMargin = curLp.bottomMargin,
            desiredWidth = desiredLp.width,
            desiredHeight = desiredLp.height,
            desiredGravity = desiredLp.gravity,
            desiredLeftMargin = desiredLp.leftMargin,
            desiredTopMargin = desiredLp.topMargin,
            desiredRightMargin = desiredLp.rightMargin,
            desiredBottomMargin = desiredLp.bottomMargin
        )
        if (changed) {
            target.layoutParams = desiredLp
            target.requestLayout()
        }
        return changed
    }

    /**
     * Idempotently parents [DrivingSessionPanelView] (`SESSION`) either:
     * - Directly below `topMergedRow` inside `topBarStack` (left-aligned, `6dp` top margin, width
     *   capped to `minOf(topRightSessionCardMaxWidthPx, topLeftTurnColumnMaxWidthPx)`) when
     *   `metrics.useCompactLeftTuckedSession && !playCompliant` (`Opus §A.2` upper-bezel fix), or
     * - Inside `topMergedRow` at index 2 (after the `weight = 1.0f` `topRowGapSpacer`) with
     *   standard [buildTopRightSessionCardLayoutParams] otherwise.
     */
    internal fun syncSessionPanelParentingAndLayoutParams() {
        val topBarStack = screen.topRightContainer ?: return
        val topMergedRow = screen.topMergedRowView ?: return
        val sessionPanel = screen.drivingSessionPanelView ?: return
        val metrics = screen.viewportMetrics
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val tuckLeft = !playCompliant && metrics.useCompactLeftTuckedSession
        if (tuckLeft) {
            val desiredLp = LinearLayout.LayoutParams(
                resolveLeftTuckedSessionWidthPx(
                    topRightSessionCardMaxWidthPx = metrics.topRightSessionCardMaxWidthPx,
                    topLeftTurnColumnMaxWidthPx = metrics.topLeftTurnColumnMaxWidthPx
                ),
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.START
                topMargin = (6f * density).roundToInt()
            }
            if (sessionPanel.parent !== topBarStack) {
                (sessionPanel.parent as? ViewGroup)?.removeView(sessionPanel)
                val rowIdx = topBarStack.indexOfChild(topMergedRow)
                val insertIdx = if (rowIdx >= 0) {
                    (rowIdx + 1).coerceAtMost(topBarStack.childCount)
                } else {
                    topBarStack.childCount
                }
                topBarStack.addView(sessionPanel, insertIdx, desiredLp)
            } else {
                val curLp = sessionPanel.layoutParams as? LinearLayout.LayoutParams
                if (curLp == null ||
                    curLp.width != desiredLp.width ||
                    curLp.height != desiredLp.height ||
                    curLp.weight != desiredLp.weight ||
                    curLp.gravity != desiredLp.gravity ||
                    curLp.topMargin != desiredLp.topMargin ||
                    curLp.leftMargin != desiredLp.leftMargin ||
                    curLp.rightMargin != desiredLp.rightMargin ||
                    curLp.bottomMargin != desiredLp.bottomMargin
                ) {
                    sessionPanel.layoutParams = desiredLp
                }
            }
        } else {
            val desiredLp = buildTopRightSessionCardLayoutParams()
            if (sessionPanel.parent !== topMergedRow) {
                (sessionPanel.parent as? ViewGroup)?.removeView(sessionPanel)
                topMergedRow.addView(sessionPanel, minOf(2, topMergedRow.childCount), desiredLp)
            } else {
                val curIdx = topMergedRow.indexOfChild(sessionPanel)
                if (curIdx != 2 && topMergedRow.childCount >= 3) {
                    topMergedRow.removeView(sessionPanel)
                    topMergedRow.addView(sessionPanel, minOf(2, topMergedRow.childCount), desiredLp)
                } else {
                    val curLp = sessionPanel.layoutParams as? LinearLayout.LayoutParams
                    if (curLp == null ||
                        curLp.width != desiredLp.width ||
                        curLp.height != desiredLp.height ||
                        curLp.weight != desiredLp.weight ||
                        curLp.gravity != desiredLp.gravity ||
                        curLp.topMargin != desiredLp.topMargin ||
                        curLp.leftMargin != desiredLp.leftMargin ||
                        curLp.rightMargin != desiredLp.rightMargin ||
                        curLp.bottomMargin != desiredLp.bottomMargin
                    ) {
                        sessionPanel.layoutParams = desiredLp
                    }
                }
            }
        }
    }

    internal fun refreshAllOverlayBounds() {
        recomputeViewportMetrics()
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val isActiveNavigation = RadarAppState.activeDestination.value != null
        applyCompactLowDpiToHudViews()
        applyFrameLayoutParamsIfChanged(screen.bottomHudBarRow, buildBottomHudBarLayoutParams())
        syncPlayCompliantBottomLeftClearance(
            playCompliantModeEnabled = playCompliant,
            isActiveNavigation = isActiveNavigation
        )
        screen.topRightContainer?.let { topStack ->
            if (topStack.paddingTop != 0) {
                topStack.setPadding(topStack.paddingLeft, 0, topStack.paddingRight, topStack.paddingBottom)
            }
            if (topStack.translationY != 0f) {
                topStack.translationY = 0f
            }
            val oldLeftMargin = (topStack.layoutParams as? FrameLayout.LayoutParams)?.leftMargin
            val newLp = buildTopRightStackLayoutParams()
            val newLeftMargin = newLp.leftMargin
            val marginDelta = if (oldLeftMargin != null && topStack.width > 0 && oldLeftMargin != newLeftMargin) {
                oldLeftMargin - newLeftMargin
            } else {
                0
            }
            applyFrameLayoutParamsIfChanged(topStack, newLp)
            if (marginDelta != 0) {
                topStack.animate().cancel()
                topStack.translationX = topStack.translationX + marginDelta.toFloat()
                topStack.animate()
                    .translationX(0f)
                    .setDuration(TOP_LEFT_INSET_SLIDE_DURATION_MS)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .withEndAction {
                        topStack.translationX = 0f
                        syncHudSafeZones()
                    }
                    .start()
            }
        }
        screen.topMergedRowView?.let { row ->
            row.layoutParams = buildTopMergedRowLayoutParams()
            if (row.childCount >= 2) {
                val minTurnSessionGapPx = (AutoViewportMetrics.MIN_TURN_SESSION_CLEARANCE_DP *
                    screen.viewportMetrics.surfaceDensity.coerceAtLeast(1f)).roundToInt()
                row.getChildAt(1)?.minimumWidth =
                    maxOf(screen.viewportMetrics.topRowInterCardGapPx, minTurnSessionGapPx)
            }
        }
        val expandLeftForEv = TurnSubPillBinder.hasActiveEvEfficiencyReadout(RadarAppState.evTelemetryState.value)
        val playCompliantClamp = RadarAppState.playCompliantAaLayoutEnabled.value
        lastAppliedTopLeftEvExpanded = expandLeftForEv
        screen.topLeftTurnStackView?.layoutParams = buildTopLeftTurnColumnLayoutParams(
            expandForEvTelemetry = expandLeftForEv,
            playCompliantClamp = playCompliantClamp
        )
        screen.topLeftTurnStackView?.applyViewportConstraints(
            metrics = screen.viewportMetrics,
            measuredBottomControlsHeightPx = screen.bottomLeftContainer?.height ?: 0,
            expandForEvTelemetry = expandLeftForEv,
            playCompliantClamp = playCompliantClamp
        )
        syncSessionPanelParentingAndLayoutParams()
        screen.topRightContainer?.requestLayout()
        applyFrameLayoutParamsIfChanged(screen.rightActionRailView, buildRightActionRailLayoutParams())
        applyFrameLayoutParamsIfChanged(screen.rightAlertStackContainer, buildRightAlertStackLayoutParams())
        screen.topAlertSubStack?.layoutParams = buildTopAlertSubStackLayoutParams()
        screen.fasterRoutePromptView?.layoutParams = buildFasterRoutePromptLayoutParams()
        applyFrameLayoutParamsIfChanged(screen.topCenterTransientStack, buildTopCenterTransientStackLayoutParams())
        applyFrameLayoutParamsIfChanged(screen.tripSummaryOverlay, buildTripSummaryLayoutParams())
        applyFrameLayoutParamsIfChanged(screen.routeOverviewOverlay, buildRouteOverviewOverlayLayoutParams())
        applyFrameLayoutParamsIfChanged(screen.incidentReportOverlay, buildIncidentReportOverlayLayoutParams())
        publishViewportDiagnosticsIfChanged()
        scheduleDeferredHudSafeZoneSync(includeTelemetrySlotSync = true)
    }

    private fun resolveBaselineBelowTopHudPx(metrics: AutoViewportMetrics, rawBaselinePx: Int): Int {
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val resolvedTop = resolveTopHudTopMarginPx(metrics, playCompliant)
        val topDelta = (metrics.topContainerTopMarginPx - resolvedTop).coerceAtLeast(0)
        return (rawBaselinePx - topDelta).coerceAtLeast(resolvedTop)
    }

    internal fun computeDynamicTopClearancePx(
        metrics: AutoViewportMetrics,
        baselineTopPx: Int,
        forRightRailOnly: Boolean = false
    ): Int {
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val resolvedTopMarginPx = resolveTopHudTopMarginPx(metrics, playCompliant)
        val adjustedBaselinePx = resolveBaselineBelowTopHudPx(metrics, baselineTopPx)
        val topBar = screen.topRightContainer
        val sessionPanel = screen.drivingSessionPanelView
        return resolveDynamicTopClearanceFromMeasurementsPx(
            resolvedTopMarginPx = resolvedTopMarginPx,
            adjustedBaselinePx = adjustedBaselinePx,
            density = metrics.surfaceDensity,
            surfaceHeightPx = screen.surfaceHeight.takeIf { it > 0 } ?: metrics.surfaceHeightPx,
            forRightRailOnly = forRightRailOnly,
            useCompactLeftTuckedSession = metrics.useCompactLeftTuckedSession,
            playCompliantModeEnabled = playCompliant,
            isTopBarVisible = topBar != null && topBar.visibility == View.VISIBLE,
            topBarHeightPx = topBar?.height ?: 0,
            topBarBottomPx = topBar?.bottom ?: 0,
            isSessionVisible = sessionPanel != null && sessionPanel.visibility == View.VISIBLE,
            sessionHeightPx = sessionPanel?.height ?: 0
        )
    }

    private fun resolveEffectiveBottomRowStableBottomPx(metrics: AutoViewportMetrics): Int =
        if (metrics.useRightWingOverhang && !wingFallbackToSafeBoxActive) {
            metrics.visibleRect.bottom
        } else {
            metrics.stableRect.bottom
        }

    private fun resolveEffectiveBottomRightMarginPx(metrics: AutoViewportMetrics): Int {
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        return if (metrics.useRightWingOverhang && wingFallbackToSafeBoxActive) {
            val cornerPadDp = if (metrics.isCompactLowDpi) 10f else 18f
            metrics.safeRightInsetPx + (cornerPadDp * density).roundToInt()
        } else {
            metrics.bottomRightMarginPx
        }
    }

    private fun resolveEffectiveRightActionRailRightMarginPx(metrics: AutoViewportMetrics): Int {
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        return if (metrics.useRightWingOverhang && wingFallbackToSafeBoxActive) {
            val cornerPadDp = if (metrics.isHorizontalRightRail) {
                if (metrics.isCompactLowDpi) 10f else 18f
            } else {
                8f
            }
            metrics.safeRightInsetPx + (cornerPadDp * density).roundToInt()
        } else {
            metrics.rightRailRightMarginPx
        }
    }

    internal fun resolveBottomRightPodTopPx(metrics: AutoViewportMetrics): Int {
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val pod = screen.hudContainer
        val bottomRow = screen.bottomHudBarRow
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val effectiveStableBottomPx = resolveEffectiveBottomRowStableBottomPx(metrics)
        if (pod != null && bottomRow != null && bottomRow.bottom > 0 && pod.height > 0) {
            val rowTop = if (bottomRow.top > 0) {
                bottomRow.top
            } else if (metrics.surfaceHeightPx > 0) {
                val bottomMarginPx = computeBottomSafeMarginPx(
                    surfaceHeight = metrics.surfaceHeightPx,
                    stableAreaBottom = effectiveStableBottomPx,
                    visibleAreaBottom = metrics.visibleRect.bottom,
                    density = density,
                    playCompliantModeEnabled = playCompliant,
                    bottomTrimPx = metrics.bottomTrimPx
                )
                metrics.surfaceHeightPx - bottomMarginPx - bottomRow.height
            } else {
                0
            }
            if (rowTop > 0) {
                return rowTop + pod.top
            }
        }
        if (pod != null) {
            val podLoc = IntArray(2)
            pod.getLocationInWindow(podLoc)
            val layerLoc = IntArray(2)
            screen.persistentHudLayer?.getLocationInWindow(layerLoc)
            val windowRelTop = podLoc[1] - layerLoc[1]
            if (windowRelTop > 0) {
                return windowRelTop
            }
        }
        if (metrics.surfaceHeightPx <= 0) return 0
        val bottomMarginPx = computeBottomSafeMarginPx(
            surfaceHeight = metrics.surfaceHeightPx,
            stableAreaBottom = effectiveStableBottomPx,
            visibleAreaBottom = metrics.visibleRect.bottom,
            density = density,
            playCompliantModeEnabled = playCompliant,
            bottomTrimPx = metrics.bottomTrimPx
        )
        val podHeightPx = when {
            pod != null && pod.height > 0 -> pod.height
            pod != null && pod.measuredHeight > 0 -> pod.measuredHeight
            else -> ((if (metrics.isCompactLowDpi) {
                HudSpeedRadarGaugeView.COMPACT_POD_ESTIMATED_HEIGHT_DP
            } else {
                HudSpeedRadarGaugeView.POD_ESTIMATED_HEIGHT_DP
            }) * density).roundToInt()
        }
        return (metrics.surfaceHeightPx - bottomMarginPx - podHeightPx).coerceAtLeast(0)
    }

    internal fun computeRightActionRailTopMarginPx(metrics: AutoViewportMetrics): Int {
        val rail = screen.rightActionRailView
        val canUseMeasuredHeight = rail != null &&
            !rail.isLayoutRequested &&
            rail.isHorizontalMode == metrics.isHorizontalRightRail
        val railHeightPx = when {
            canUseMeasuredHeight && rail!!.height > 0 -> rail.height
            canUseMeasuredHeight && rail!!.measuredHeight > 0 -> rail.measuredHeight
            else -> AutoRightActionRailView.expectedHeightPx(
                density = metrics.surfaceDensity,
                isCompactLowDpi = metrics.isCompactLowDpi,
                isHorizontal = metrics.isHorizontalRightRail
            )
        }
        val bottomPodTopPx = resolveBottomRightPodTopPx(metrics)
        val desiredTop = if (metrics.isHorizontalRightRail) {
            bottomPodTopPx -
                (8f * metrics.surfaceDensity.coerceAtLeast(1f)).roundToInt() -
                railHeightPx
        } else {
            computeDynamicTopClearancePx(
                metrics = metrics,
                baselineTopPx = metrics.rightRailTopOffsetPx,
                forRightRailOnly = true
            )
        }
        return metrics.clampRightRailTopOffsetPx(
            desiredTopPx = desiredTop,
            railHeightPx = railHeightPx,
            bottomPodTopPx = bottomPodTopPx
        )
    }

    internal fun syncDynamicTopClearance() {
        val metrics = screen.viewportMetrics
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        screen.topRightContainer?.let { topBar ->
            if (topBar.paddingTop != 0) {
                topBar.setPadding(topBar.paddingLeft, 0, topBar.paddingRight, topBar.paddingBottom)
            }
            val lp = topBar.layoutParams as? FrameLayout.LayoutParams
            val desiredTopMargin = resolveTopHudTopMarginPx(metrics, playCompliant)
            if (lp != null && lp.topMargin != desiredTopMargin) {
                lp.topMargin = desiredTopMargin
                topBar.layoutParams = lp
                topBar.requestLayout()
            }
        }
        screen.rightActionRailView?.let { rail ->
            val lp = rail.layoutParams as? FrameLayout.LayoutParams ?: return@let
            val desiredTop = computeRightActionRailTopMarginPx(metrics)
            val desiredRight = resolveEffectiveRightActionRailRightMarginPx(metrics)
            if (lp.topMargin != desiredTop || lp.rightMargin != desiredRight) {
                lp.topMargin = desiredTop
                lp.rightMargin = desiredRight
                rail.layoutParams = lp
                rail.requestLayout()
            }
            if (rail.height > 0 && rail.top != desiredTop) {
                rail.offsetTopAndBottom(desiredTop - rail.top)
            }
        }
        val railView = screen.rightActionRailView
        val isRailVisible = !playCompliant && railView?.visibility == View.VISIBLE
        val activeRailLeft = if (isRailVisible) {
            railView?.left?.takeIf { it > 0 } ?: 0
        } else {
            0
        }
        val activeRailWidth = if (isRailVisible) {
            railView?.width?.takeIf { it > 0 }
                ?: railView?.measuredWidth?.takeIf { it > 0 }
                ?: 0
        } else {
            0
        }
        val containerWidthPx = screen.persistentHudLayer?.width?.takeIf { it > 0 }
            ?: metrics.surfaceWidthPx
        val viewDensity = screen.carContext.resources.displayMetrics.density
        screen.topRightAlertView?.applyViewportRightClearance(
            metrics = metrics,
            actionRailLeftPx = activeRailLeft,
            actionRailWidthPx = activeRailWidth,
            isRailVisible = isRailVisible,
            containerWidthPx = containerWidthPx
        )
        screen.playCompliantWazeAlertView?.applyViewportRightClearance(
            metrics = metrics,
            actionRailLeftPx = activeRailLeft,
            actionRailWidthPx = activeRailWidth,
            isRailVisible = isRailVisible,
            containerWidthPx = containerWidthPx
        )
        screen.hotspotCountdownAlertView?.applyViewportRightClearance(
            metrics = metrics,
            actionRailLeftPx = activeRailLeft,
            actionRailWidthPx = activeRailWidth,
            isRailVisible = isRailVisible,
            containerWidthPx = containerWidthPx
        )
        val desiredRightAlertLp = buildRightAlertStackLayoutParams()
        val rightAlertChanged = applyFrameLayoutParamsIfChanged(
            screen.rightAlertStackContainer,
            desiredRightAlertLp
        )
        if (rightAlertChanged) {
            screen.rightAlertStackContainer?.let { alertStack ->
                if (alertStack.height > 0 && alertStack.top != desiredRightAlertLp.topMargin) {
                    alertStack.offsetTopAndBottom(desiredRightAlertLp.topMargin - alertStack.top)
                }
            }
        }
        screen.topMergedRowView?.let { row ->
            val lp = row.layoutParams as? LinearLayout.LayoutParams ?: return@let
            val desiredMarginEnd = metrics.computeSessionEndMarginFromRailPx(
                actionRailLeftPx = activeRailLeft,
                actionRailWidthPx = activeRailWidth,
                viewDensity = viewDensity,
                containerWidthPx = containerWidthPx,
                isRailVisible = isRailVisible
            )
            if (lp.marginEnd != desiredMarginEnd) {
                lp.marginEnd = desiredMarginEnd
                row.layoutParams = lp
                row.requestLayout()
            }
        }
        val desiredTransientLp = buildTopCenterTransientStackLayoutParams()
        val transientChanged = applyFrameLayoutParamsIfChanged(
            screen.topCenterTransientStack,
            desiredTransientLp
        )
        if (transientChanged) {
            screen.topCenterTransientStack?.let { transientStack ->
                if (transientStack.height > 0 && transientStack.top != desiredTransientLp.topMargin) {
                    transientStack.offsetTopAndBottom(desiredTransientLp.topMargin - transientStack.top)
                }
            }
        }
    }

    internal fun syncCompactBottomTickerVisibility() {
        // Phase 9.9 Step 9.9.2d: Permanently remove the bottom-right `SATELLITE • Hotspot Zone`
        // footer strip and compact ticker to reclaim vertical pod height.
        screen.hudSabreText?.let { sabreView ->
            if (sabreView.visibility != View.GONE) {
                sabreView.visibility = View.GONE
            }
        }
        screen.compactBottomTickerText?.let { ticker ->
            if (ticker.visibility != View.GONE) {
                ticker.visibility = View.GONE
            }
        }
    }

    internal fun syncAutoTelemetrySlotLayout() {
        val topGaugeView = screen.autoTelemetryGaugeView ?: return
        val bottomAltView = screen.autoAltimeterGaugeView
        val hudActive = screen.completedTripSummary == null && !screen.isRouteOverviewMode
        if (!hudActive) {
            screen.currentTelemetryPodTier = AutoTelemetryPodTier.TIER_3_HIDDEN
            topGaugeView.configureDisplayRole(
                mode = AutoTelemetryGaugeRenderMode.COMPACT_TILE,
                forcedGaugeFace = null,
                tapToSwapEnabled = false
            )
            topGaugeView.visibility = View.GONE
            bottomAltView?.configureDisplayRole(
                mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                tapToSwapEnabled = false
            )
            bottomAltView?.visibility = View.GONE
            syncPodBottomRowAlignment(hasBottomAltimeterBar = false)
            return
        }
        val metrics = screen.viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val bottomLeftW = screen.bottomLeftContainer?.let { if (it.width > 0) it.width else it.measuredWidth }
            ?.takeIf { it > 0 }
            ?: (176f * density).roundToInt()
        val unmeasuredSpeedLimitDp = if (metrics.isCompactLowDpi) {
            HudSpeedRadarGaugeView.COMPACT_TILE_WIDTH_DP * 2f + HudSpeedRadarGaugeView.COMPACT_TILE_GAP_DP
        } else {
            HudSpeedRadarGaugeView.STANDARD_TILE_WIDTH_DP * 2f + HudSpeedRadarGaugeView.STANDARD_TILE_GAP_DP
        }
        val speedLimitW = screen.hudGaugeView?.let { if (it.width > 0) it.width else it.measuredWidth }
            ?.takeIf { it > 0 }
            ?: (unmeasuredSpeedLimitDp * density).roundToInt()
        val prevWingFallback = wingFallbackToSafeBoxActive
        val wingBudgetPx = if (metrics.useRightWingOverhang) {
            val latchedRightPx = activeShapeLatch?.latchedVisibleRightPx?.takeIf { it > 0 }
                ?: metrics.visibleRect.right
            AaDisplayGeometryResolver.resolveWingRightClusterBudgetPx(
                surfaceWidthPx = metrics.surfaceWidthPx,
                latchedVisibleRightPx = latchedRightPx,
                bottomRightMarginPx = metrics.bottomRightMarginPx,
                gapPx = (8f * density).roundToInt()
            )
        } else {
            0
        }
        wingFallbackToSafeBoxActive = metrics.useRightWingOverhang &&
            (wingBudgetPx <= 0 || speedLimitW > wingBudgetPx)
        val effectiveBottomRightMarginPx = resolveEffectiveBottomRightMarginPx(metrics)
        val reclaimedRowSpanW = if (metrics.surfaceWidthPx > 0) {
            (metrics.surfaceWidthPx - metrics.bottomLeftMarginPx - effectiveBottomRightMarginPx).coerceAtLeast(0)
        } else {
            0
        }
        val availableRowW = reclaimedRowSpanW.takeIf { it > 0 }
            ?: screen.bottomHudBarRow?.width?.takeIf { it > 0 }
            ?: metrics.visibleRect.width().takeIf { it > 0 }
            ?: screen.surfaceWidth
        val availableVisibleH = if (playCompliant && metrics.surfaceHeightPx > 0) {
            (metrics.surfaceHeightPx - metrics.topContainerTopMarginPx - metrics.bottomSafeMarginPx)
                .coerceAtLeast(metrics.visibleRect.height())
        } else {
            metrics.visibleRect.height().takeIf { it > 0 } ?: screen.surfaceHeight
        }
        val currentSettings = RadarAppState.settings.value
        // Step 9.9.5b-2 & Build 115: Use the reclaimed horizontal width (and right-wing overhang
        // budget when active) to resolve the 3-tier telemetry pod policy cleanly.
        val tier = AutoTelemetrySlotLayoutPolicy.resolvePodTier(
            slotMode = currentSettings.telemetrySlotMode,
            showOnAndroidAuto = currentSettings.showTelemetryGaugeOnAuto,
            isCompactLowDpi = metrics.isCompactLowDpi,
            availableBottomRowWidthPx = availableRowW,
            bottomLeftWidthPx = bottomLeftW,
            speedLimitWidthPx = speedLimitW,
            availableVisibleHeightPx = availableVisibleH,
            density = density,
            isCompactHeightViewport = metrics.isCompactHeightViewport,
            maxRightClusterWidthPx = if (metrics.useRightWingOverhang) wingBudgetPx else 0
        )
        if (prevWingFallback != wingFallbackToSafeBoxActive && !isHudHierarchyInLayout()) {
            screen.bottomHudBarRow?.layoutParams = buildBottomHudBarLayoutParams()
            syncPlayCompliantBottomLeftClearance(
                playCompliantModeEnabled = playCompliant,
                isActiveNavigation = RadarAppState.activeDestination.value != null
            )
            screen.bottomHudBarRow?.requestLayout()
            screen.rightActionRailView?.layoutParams = buildRightActionRailLayoutParams()
            screen.rightActionRailView?.requestLayout()
        }
        screen.currentTelemetryPodTier = tier
        when (tier) {
            AutoTelemetryPodTier.TIER_1_DUAL -> {
                topGaugeView.setCompactScaledMode(false)
                topGaugeView.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_CIRCULAR_G_FORCE,
                    forcedGaugeFace = ActiveTelemetryGauge.G_FORCE,
                    tapToSwapEnabled = false
                )
                topGaugeView.visibility = View.VISIBLE

                bottomAltView?.setCompactScaledMode(false)
                bottomAltView?.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                    forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                    tapToSwapEnabled = false
                )
                bottomAltView?.visibility = View.VISIBLE
            }
            AutoTelemetryPodTier.TIER_2_SINGLE_SWAP -> {
                topGaugeView.setCompactScaledMode(metrics.isCompactLowDpi)
                topGaugeView.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.COMPACT_TILE,
                    forcedGaugeFace = null,
                    tapToSwapEnabled = true
                )
                topGaugeView.visibility = View.VISIBLE

                bottomAltView?.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                    forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                    tapToSwapEnabled = false
                )
                bottomAltView?.visibility = View.GONE
            }
            AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_G_FORCE -> {
                topGaugeView.setCompactScaledMode(metrics.isCompactLowDpi)
                topGaugeView.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_CIRCULAR_G_FORCE,
                    forcedGaugeFace = ActiveTelemetryGauge.G_FORCE,
                    tapToSwapEnabled = false
                )
                topGaugeView.visibility = View.VISIBLE

                bottomAltView?.visibility = View.GONE
            }
            AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_ALTIMETER -> {
                topGaugeView.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.COMPACT_TILE,
                    forcedGaugeFace = null,
                    tapToSwapEnabled = false
                )
                topGaugeView.visibility = View.GONE

                bottomAltView?.setCompactScaledMode(metrics.isCompactLowDpi)
                bottomAltView?.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                    forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                    tapToSwapEnabled = false
                )
                bottomAltView?.visibility = View.VISIBLE
            }
            AutoTelemetryPodTier.TIER_3_HIDDEN -> {
                topGaugeView.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.COMPACT_TILE,
                    forcedGaugeFace = null,
                    tapToSwapEnabled = false
                )
                topGaugeView.visibility = View.GONE

                bottomAltView?.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                    forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                    tapToSwapEnabled = false
                )
                bottomAltView?.visibility = View.GONE
            }
        }
        syncPodBottomRowAlignment(hasBottomAltimeterBar = bottomAltView?.visibility == View.VISIBLE)
    }

    private fun syncPodBottomRowAlignment(hasBottomAltimeterBar: Boolean) {
        val bottomRow = podBottomRowView ?: return
        val pill = screen.detectorStatusPillView
        val desiredRowGravity = if (hasBottomAltimeterBar) {
            Gravity.CENTER_VERTICAL or Gravity.END
        } else {
            // Collapse Row 2 cleanly so the R8 badge sits centered with no blank void under SPEED
            Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
        }
        bottomRow.gravity = desiredRowGravity
        val pillLp = pill?.layoutParams as? LinearLayout.LayoutParams
        val desiredPillGravity = if (hasBottomAltimeterBar) {
            Gravity.CENTER_VERTICAL or Gravity.END
        } else {
            Gravity.CENTER
        }
        if (pillLp != null && pillLp.gravity != desiredPillGravity) {
            pillLp.gravity = desiredPillGravity
            pill.layoutParams = pillLp
        }
    }

    internal fun isTopHotspotBannerActive(): Boolean {
        return screen.hotspotCountdownAlertView?.visibility == View.VISIBLE
    }

    private fun needsBottomHudLayoutSync(): Boolean {
        val layer = screen.persistentHudLayer ?: return false
        val row = screen.bottomHudBarRow ?: return false
        if (layer.width <= 0 || layer.height <= 0) return false
        val bottomLeft = screen.bottomLeftContainer
        val rowNeedsSync = row.visibility == View.VISIBLE && (row.isLayoutRequested || row.height <= 0)
        val bottomLeftNeedsSync = bottomLeft != null &&
            bottomLeft.visibility == View.VISIBLE &&
            (bottomLeft.isLayoutRequested || bottomLeft.height <= 0)
        return rowNeedsSync || bottomLeftNeedsSync
    }

    internal fun ensureBottomHudLayoutSyncedForHitTest(allowImmediateSync: Boolean = true) {
        if (isSyncingBottomHudLayout) return
        if (!needsBottomHudLayoutSync()) return
        if (!allowImmediateSync || isHudHierarchyInLayout() || isSyncingHudSafeZones) {
            scheduleDeferredBottomHudLayoutSync()
            return
        }
        performBottomHudLayoutSyncNow()
    }

    private fun performBottomHudLayoutSyncNow() {
        if (isSyncingBottomHudLayout) return
        val layer = screen.persistentHudLayer ?: return
        val row = screen.bottomHudBarRow ?: return
        val layerW = layer.width
        val layerH = layer.height
        if (layerW <= 0 || layerH <= 0) return
        if (!needsBottomHudLayoutSync()) return
        val rowLp = row.layoutParams as? FrameLayout.LayoutParams ?: return
        val availW = (layerW - rowLp.leftMargin - rowLp.rightMargin).coerceAtLeast(0)
        val availH = (layerH - rowLp.topMargin - rowLp.bottomMargin).coerceAtLeast(0)
        isSyncingBottomHudLayout = true
        try {
            row.measure(
                View.MeasureSpec.makeMeasureSpec(availW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(availH, View.MeasureSpec.AT_MOST)
            )
            val measuredH = row.measuredHeight
            val left = rowLp.leftMargin
            val bottom = (layerH - rowLp.bottomMargin).coerceAtLeast(measuredH)
            val top = (bottom - measuredH).coerceAtLeast(0)
            row.layout(left, top, left + availW, bottom)
        } finally {
            isSyncingBottomHudLayout = false
        }
    }

    internal fun syncHudSafeZones() {
        if (isSyncingHudSafeZones) return
        if (screen.osmMapView == null) return
        if (isSyncingBottomHudLayout || isHudHierarchyInLayout()) {
            scheduleDeferredHudSafeZoneSync()
            return
        }
        isSyncingHudSafeZones = true
        try {
            syncHudSafeZonesInternal(allowDeferBottomLayout = true)
        } finally {
            isSyncingHudSafeZones = false
        }
    }

    private fun syncHudSafeZonesInternal(allowDeferBottomLayout: Boolean) {
        val map = screen.osmMapView ?: return
        val mapW = map.width
        val mapH = map.height
        if (mapW <= 0 || mapH <= 0) return
        if (allowDeferBottomLayout && needsBottomHudLayoutSync()) {
            scheduleDeferredBottomHudLayoutSync()
        }

        val mapLoc = IntArray(2)
        map.getLocationInWindow(mapLoc)
        val viewLoc = IntArray(2)
        fun boundsInMap(view: View?): RectF? {
            if (view == null || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
                return null
            }
            var p: android.view.ViewParent? = view.parent
            while (p is View) {
                if ((p as View).visibility != View.VISIBLE) return null
                p = p.parent
            }
            view.getLocationInWindow(viewLoc)
            var left = (viewLoc[0] - mapLoc[0]).toFloat()
            var top = (viewLoc[1] - mapLoc[1]).toFloat()
            if (viewLoc[0] == 0 && viewLoc[1] == 0 && (view.left != 0 || view.top != 0 || view.parent is View)) {
                var cur: View? = view
                var accX = 0f
                var accY = 0f
                while (cur != null && cur !== map) {
                    accX += cur.left - cur.scrollX + cur.translationX
                    accY += cur.top - cur.scrollY + cur.translationY
                    cur = cur.parent as? View
                }
                left = accX
                top = accY
            }
            return RectF(left, top, left + view.width, top + view.height)
        }

        val topLeftStackRect = boundsInMap(screen.topLeftTurnStackView)
        val topSessionRect = boundsInMap(screen.drivingSessionPanelView)
        val topBarRect = boundsInMap(screen.topMergedRowView)
        val bottomLeftRect = boundsInMap(screen.bottomLeftContainer)
        val bottomCompactTickerRect = boundsInMap(screen.compactBottomTickerText)
        val bottomRightRect = boundsInMap(screen.hudContainer)
        val rightRailRect = boundsInMap(screen.rightActionRailView)
        val hotspotRect = boundsInMap(screen.hotspotCountdownAlertView)
        val alertRect = boundsInMap(screen.topRightAlertView)
        val playCompliantWazeRect = boundsInMap(screen.playCompliantWazeAlertView)
        val topLeftWazeRect = boundsInMap(screen.topLeftWazeHazardView)
        val fasterRouteRect = boundsInMap(screen.fasterRoutePromptView)
        val routeOverviewRect = boundsInMap(screen.routeOverviewOverlay)
        val incidentReportRect = boundsInMap(screen.incidentReportOverlay)
        val summaryRect = boundsInMap(screen.tripSummaryOverlay)

        val metrics = recomputeViewportMetrics()
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val density = metrics.surfaceDensity
        val rawRects = buildList<RectF>(18) {
            if (topLeftStackRect != null || topSessionRect != null) {
                topLeftStackRect?.let { add(it) }
                topSessionRect?.let { add(it) }
            } else {
                topBarRect?.let { add(it) }
            }
            bottomLeftRect?.let { add(it) }
            bottomCompactTickerRect?.let { add(it) }
            bottomRightRect?.let { add(it) }
            rightRailRect?.let { add(it) }
            hotspotRect?.let { add(it) }
            alertRect?.let { add(it) }
            playCompliantWazeRect?.let { add(it) }
            topLeftWazeRect?.let { add(it) }
            fasterRouteRect?.let { add(it) }
            routeOverviewRect?.let { add(it) }
            incidentReportRect?.let { add(it) }
            summaryRect?.let { add(it) }
            if (playCompliant && metrics.visibleRect.width() > 0 && metrics.visibleRect.height() > 0) {
                if (metrics.visibleRect.left > 0) {
                    add(RectF(0f, 0f, metrics.visibleRect.left.toFloat(), mapH.toFloat()))
                }
                if (metrics.visibleRect.top > 0) {
                    add(RectF(0f, 0f, mapW.toFloat(), metrics.visibleRect.top.toFloat()))
                }
                if (metrics.visibleRect.right in 1 until mapW) {
                    add(RectF(metrics.visibleRect.right.toFloat(), 0f, mapW.toFloat(), mapH.toFloat()))
                }
                if (metrics.visibleRect.bottom in 1 until mapH) {
                    add(RectF(0f, metrics.visibleRect.bottom.toFloat(), mapW.toFloat(), mapH.toFloat()))
                }
            }
        }
        val exclusionRects = computeHudExclusionRects(rawRects, padPx = 6f * density)
        val badgesChanged = screen.zoneBadgeOverlay.updateExclusionRects(exclusionRects)
        val vectorLabelsChanged = screen.vectorLabelOverlay?.updateHudExclusionRects(exclusionRects) == true

        val customTopOccupiedPx = maxOf(
            topBarRect?.bottom?.roundToInt()?.coerceAtLeast(0) ?: 0,
            topLeftStackRect?.bottom?.roundToInt()?.coerceAtLeast(0) ?: 0,
            topSessionRect?.bottom?.roundToInt()?.coerceAtLeast(0) ?: 0
        )
        val topOccupiedPx = if (playCompliant) {
            maxOf(
                metrics.visibleTopInsetPx,
                topSessionRect?.bottom?.roundToInt()?.coerceAtLeast(0) ?: 0
            )
        } else {
            customTopOccupiedPx
        }
        val bottomOccupiedPx = listOfNotNull(bottomLeftRect, bottomRightRect)
            .maxOfOrNull { (mapH - it.top).roundToInt().coerceAtLeast(0) }
            ?: 0
        val leftOccupiedPx = if (playCompliant) metrics.visibleLeftInsetPx else 0
        val rightOccupiedPx = if (playCompliant) {
            metrics.visibleRightInsetPx
        } else {
            rightRailRect?.let { (mapW - it.left).roundToInt().coerceAtLeast(0) } ?: 0
        }
        val liveSpeedMph = screen.surfaceController.resolveLiveVehicleSpeedMph(
            RadarAppState.currentLocation.value
        )
        val previousStationary = screen.lastCameraStationaryState
        val isStationary = metrics.isStationarySpeedMph(
            speedMph = liveSpeedMph,
            previousIsStationary = previousStationary
        )
        screen.lastCameraStationaryState = isStationary
        val mapHeadingUp = RadarAppState.settings.value.mapHeadingUp
        val isOverviewMode = screen.isRouteOverviewMode
        val hasCompletedTripSummary = screen.completedTripSummary != null
        val shouldResetFocalOffset = !mapHeadingUp ||
            screen.isMapPanned ||
            screen.isInPanMode ||
            isOverviewMode ||
            hasCompletedTripSummary
        val nowUptimeMs = SystemClock.uptimeMillis()
        val rawPreview = RadarAppState.carVerticalAnchorPreview.value
        val activePreviewPct = if (rawPreview != null &&
            !CarVerticalAnchorPreviewState.shouldCancelImmediate(
                liveSpeedMph = liveSpeedMph,
                mapHeadingUp = mapHeadingUp,
                isFollowLocked = !shouldResetFocalOffset,
                isOverviewMode = isOverviewMode,
                hasCompletedTripSummary = hasCompletedTripSummary
            )
        ) {
            rawPreview.evaluatePreviewAnchorPct(nowUptimeMs = nowUptimeMs, restAnchorPct = 50f)
        } else {
            null
        }
        val effectiveAnchorPct = if (rawPreview != null && activePreviewPct != null) {
            rawPreview.targetAnchorPct
        } else {
            RadarAppState.activeVehicleProfile.value.aaCarVerticalAnchorPct
        }
        val focal = resolveHudSafeZoneCameraFocalOffsetPx(
            metrics = metrics,
            mapHeadingUp = mapHeadingUp,
            isMapPanned = screen.isMapPanned,
            isInPanMode = screen.isInPanMode,
            isRouteOverviewMode = isOverviewMode,
            hasCompletedTripSummary = hasCompletedTripSummary,
            canvasHeightPx = mapH,
            liveSpeedMph = liveSpeedMph,
            aaCarVerticalAnchorPct = effectiveAnchorPct,
            measuredTopOccupiedPx = topOccupiedPx,
            measuredBottomOccupiedPx = bottomOccupiedPx,
            measuredLeftOccupiedPx = leftOccupiedPx,
            measuredRightOccupiedPx = rightOccupiedPx,
            previousIsStationary = previousStationary,
            previewAnchorPct = activePreviewPct
        )
        val offsetChanged = if (shouldResetFocalOffset) {
            val prevCachedNonZero =
                (screen.lastCameraSafeOffsetX != 0 && screen.lastCameraSafeOffsetX != Int.MIN_VALUE) ||
                    (screen.lastCameraSafeOffsetY != 0 && screen.lastCameraSafeOffsetY != Int.MIN_VALUE)
            screen.lastCameraSafeOffsetX = 0
            screen.lastCameraSafeOffsetY = 0
            val resetApplied = screen.surfaceController.resetVerticalMapCenterOffsetImmediate(map)
            prevCachedNonZero || resetApplied
        } else {
            val prevAppliedX = screen.lastCameraSafeOffsetX
            val prevAppliedY = screen.lastCameraSafeOffsetY
            val targetDiffers = focal.offsetX != prevAppliedX ||
                focal.offsetY != prevAppliedY
            if (targetDiffers) {
                map.setMapCenterOffset(focal.offsetX, focal.offsetY)
            }
            screen.lastCameraSafeOffsetX != prevAppliedX ||
                screen.lastCameraSafeOffsetY != prevAppliedY
        }
        if (badgesChanged || vectorLabelsChanged || offsetChanged) {
            map.invalidate()
        }
    }

    internal fun hitTestViewBounds(
        view: View?,
        screenX: Float,
        screenY: Float,
        padDp: Float = 10f
    ): Boolean {
        if (view == null || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
            return false
        }
        var parentView: android.view.ViewParent? = view.parent
        while (parentView is View) {
            if ((parentView as View).visibility != View.VISIBLE) return false
            parentView = parentView.parent
        }
        val density = screen.carContext.resources.displayMetrics.density
        val pad = padDp * density
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        var left = loc[0].toFloat()
        var top = loc[1].toFloat()
        if (left == 0f && top == 0f && (view.left != 0 || view.top != 0 || view.parent is View)) {
            var cur: View? = view
            var accX = 0f
            var accY = 0f
            while (cur != null) {
                accX += cur.left - cur.scrollX + cur.translationX
                accY += cur.top - cur.scrollY + cur.translationY
                cur = cur.parent as? View
            }
            left = accX
            top = accY
        }
        return screenX in (left - pad)..(left + view.width + pad) &&
            screenY in (top - pad)..(top + view.height + pad)
    }

    internal fun handleClick(x: Float, y: Float) {
        if (screen.completedTripSummary != null) {
            val summaryCard = screen.tripSummaryOverlay
            if (summaryCard != null && summaryCard.hitTest(x, y)) {
                if (RadarAppState.isSimulationLoopActive.value) {
                    handleDismissTripSummary()
                    return
                }
                val dismissed = summaryCard.handleCardTap {
                    handleDismissTripSummary()
                }
                if (!dismissed) {
                    CarToast.makeText(
                        screen.carContext,
                        "Auto-dismiss paused • Tap card again to dismiss",
                        CarToast.LENGTH_SHORT
                    ).show()
                }
            } else if (summaryCard?.pauseAndResetAutoDismiss() == true) {
                CarToast.makeText(
                    screen.carContext,
                    "Auto-dismiss paused • Tap card to dismiss",
                    CarToast.LENGTH_SHORT
                ).show()
            }
            return
        }
        if (screen.isRouteOverviewMode) {
            when (val hit = screen.routeOverviewOverlay?.hitTest(x, y)) {
                is RouteOverviewOverlayHit.Go -> {
                    commitRouteOverviewToActiveNavigation(autoStarted = false)
                    return
                }
                is RouteOverviewOverlayHit.Cancel -> {
                    cancelRouteOverviewPreview()
                    return
                }
                is RouteOverviewOverlayHit.SelectRoute -> {
                    selectRouteOverviewAlternative(hit.index)
                    return
                }
                null -> {
                    val tappedAltIdx = screen.surfaceController.hitTestRouteOverviewMapTap(x, y)
                    if (tappedAltIdx != null) {
                        selectRouteOverviewAlternative(tappedAltIdx)
                        return
                    }
                }
            }
            return
        }
        val reportOverlay = screen.incidentReportOverlay
        if (reportOverlay != null && reportOverlay.visibility == View.VISIBLE) {
            when (val hit = reportOverlay.hitTest(x, y)) {
                is ReportOverlayHit.Option -> {
                    dismissIncidentReportOverlay()
                    if (!RadarAppState.serviceRunning.value) {
                        runCatching { RadarForegroundService.start(screen.carContext.applicationContext) }
                    }
                    RadarAppState.reportCrowdTrap(hit.alertType)
                    CarToast.makeText(
                        screen.carContext,
                        "Reported ${hit.label} via SABRE / Waze",
                        CarToast.LENGTH_SHORT
                    ).show()
                }
                ReportOverlayHit.Cancel, ReportOverlayHit.Outside -> {
                    dismissIncidentReportOverlay()
                }
            }
            return
        }
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        if (!playCompliant) {
            when (val startupHit = screen.startupDestinationChipsView?.hitTest(x, y)) {
                is StartupChipHit.SelectDestination -> {
                    screen.startupDestinationChipsTracker.dismissForRouteStart()
                    stopStartupChipsTimeoutLoop()
                    screen.topLeftTurnStackView?.updateStartupDestinationChips(
                        chips = emptyList(),
                        isNight = resolveOverlayIsNight()
                    )
                    if (!RadarAppState.serviceRunning.value) {
                        runCatching { RadarForegroundService.start(screen.carContext.applicationContext) }
                    }
                    RadarAppState.startNavigation(startupHit.chip.destination)
                    screen.surfaceController.scheduleHeatmapTransitionFlush(immediateFlush = false)
                    CarToast.makeText(
                        screen.carContext,
                        "Navigating to ${startupHit.chip.label}",
                        CarToast.LENGTH_SHORT
                    ).show()
                    updateTurnManeuverOverlay()
                    updateDrivingSessionOverlay()
                    screen.invalidateTemplateIfChanged()
                    return
                }
                StartupChipHit.Dismiss -> {
                    screen.startupDestinationChipsTracker.dismissManually()
                    stopStartupChipsTimeoutLoop()
                    screen.topLeftTurnStackView?.updateStartupDestinationChips(
                        chips = emptyList(),
                        isNight = resolveOverlayIsNight()
                    )
                    updateTurnManeuverOverlay()
                    return
                }
                null -> Unit
            }
            if (screen.turnManeuverView?.visibility == View.VISIBLE &&
                screen.turnManeuverView?.hitTestEndTripButton(x, y) == true
            ) {
                if (RadarAppState.isSimulationLoopActive.value) {
                    CarToast.makeText(
                        screen.carContext,
                        "Simulation loop active — stop in Diagnostics tab",
                        CarToast.LENGTH_SHORT
                    ).show()
                    return
                }
                cancelThinNavHoldExpiry()
                pendingManualQuickRerouteCycleTick = false
                screen.clusterNavController.endTrip()
                RadarAppState.endActiveRouteEarly()
                CarToast.makeText(
                    screen.carContext,
                    "Route ended • Radar monitoring active",
                    CarToast.LENGTH_SHORT
                ).show()
                updateTurnManeuverOverlay()
                updateTopCornerBadges()
                updateFasterRoutePromptOverlay()
                updateDrivingSessionOverlay()
                screen.invalidateTemplateIfChanged()
                return
            }
            if (screen.turnManeuverView?.visibility == View.VISIBLE &&
                screen.turnManeuverView?.hitTestThinNavStatusBadge(x, y) == true
            ) {
                val currentSettings = RadarAppState.settings.value
                val effectiveNavState = resolveEffectiveActiveNavigationState()
                val liveSpeedMph = resolveLiveToggleSpeedMph()
                val target = ThinNavStateMachine.resolveStatusBadgeToggleTarget(
                    currentThinNavEnabled = currentSettings.thinNavEnabled,
                    navActive = effectiveNavState.isActive,
                    tripCompleted = screen.completedTripSummary != null || RadarAppState.tripCompleted.value,
                    liveSpeedMph = liveSpeedMph
                )
                if (target != null) {
                    RadarAppState.updateSettings(currentSettings.copy(thinNavEnabled = target))
                    val appContext = screen.carContext.applicationContext
                    screen.screenScope.launch(Dispatchers.IO) {
                        thinNavPersistMutex.withLock {
                            val latestTarget = RadarAppState.settings.value.thinNavEnabled
                            runCatching {
                                SettingsStore(appContext).setThinNavEnabled(latestTarget)
                            }
                        }
                    }
                    updateTurnManeuverOverlay()
                    syncDynamicTopClearance()
                }
                return
            }
        }
        if (screen.fasterRoutePromptView?.visibility == View.VISIBLE &&
            screen.fasterRoutePromptView?.hitTest(x, y) == true
        ) {
            if (RadarAppState.isSimulationLoopActive.value) return
            RadarAppState.requestAcceptFasterRouteOffer()
            updateFasterRoutePromptOverlay()
            return
        }
        if (screen.riskCircleBadgeView?.visibility == View.VISIBLE &&
            (screen.riskCircleBadgeView?.hitTest(x, y) == true ||
                hitTestViewBounds(screen.riskCircleBadgeView, x, y, padDp = 4f))
        ) {
            if (!RadarAppState.serviceRunning.value) {
                runCatching { RadarForegroundService.start(screen.carContext.applicationContext) }
            }
            val fb = RadarAppState.toggleUnifiedHudMute()
            val isNowMuted = resolveRiskBadgeMutedState()
            screen.riskCircleBadgeView?.updateRisk(
                score = if (RadarAppState.settings.value.riskScoreEnabled) {
                    screen.activeThreatUiState.enforcementRisk.score
                } else {
                    0
                },
                isNight = resolveOverlayIsNight(),
                isMuted = isNowMuted
            )
            screen.riskCircleBadgeView?.invalidate()
            screen.persistentHudLayer?.invalidate()
            updateTopCornerBadges()
            updateTopRightAlertOverlay(syncBottomTicker = false)
            updateHudOverlay()
            CarToast.makeText(screen.carContext, fb.message, CarToast.LENGTH_SHORT).show()
            screen.invalidateTemplateIfChanged()
            return
        }
        if (screen.trafficStatusBoxView?.visibility == View.VISIBLE &&
            hitTestViewBounds(screen.trafficStatusBoxView, x, y, padDp = 4f)
        ) {
            if (RadarAppState.isSimulationLoopActive.value) return
            val cycled = RadarAppState.cycleAlternativeRoute()
            if (cycled) {
                if (RadarAppState.settings.value.thinNavEnabled) {
                    pendingManualQuickRerouteCycleTick = true
                }
                updateTurnManeuverOverlay()
                syncDynamicTopClearance()
            }
            return
        }
        if (screen.quickReportButton?.visibility == View.VISIBLE &&
            RadarAppState.isWzSabreInstalled.value &&
            (screen.quickReportButton?.hitTest(x, y) == true ||
                hitTestViewBounds(screen.quickReportButton, x, y, padDp = 3f))
        ) {
            showIncidentReportOverlay()
            return
        }
        if (screen.detectorStatusPillView?.hitTest(x, y) == true) {
            if (screen.unidenState !is UnidenConnectionState.Connected) {
                if (!RadarAppState.serviceRunning.value) {
                    runCatching { RadarForegroundService.start(screen.carContext.applicationContext) }
                }
                screen.manualBleScanFeedbackUntilMs = System.currentTimeMillis() + 8_000L
                RadarAppState.startBleScan()
                updateHudOverlay()
                CarToast.makeText(
                    screen.carContext,
                    "Scanning for ${DetectorStatusPillView.normalizeDetectorShortName(screen.activeDetectorCapabilities.shortName.ifBlank { screen.detectorShortName })}...",
                    CarToast.LENGTH_SHORT
                ).show()
            }
            return
        }
        if (screen.currentTelemetryPodTier == AutoTelemetryPodTier.TIER_2_SINGLE_SWAP &&
            screen.telemetryGaugeState.slotMode == TelemetrySlotMode.BOTH &&
            screen.autoTelemetryGaugeView?.visibility == View.VISIBLE &&
            screen.autoTelemetryGaugeView?.hitTest(x, y) == true
        ) {
            val nextGauge = RadarAppState.swapActiveTelemetryGaugeIfBoth()
            if (nextGauge != null) {
                screen.telemetryGaugeState = RadarAppState.telemetryGaugeState.value
                screen.screenScope.launch(Dispatchers.IO) {
                    telemetryGaugePersistMutex.withLock {
                        val latestGauge = RadarAppState.telemetryGaugeState.value.activeGauge
                        runCatching {
                            telemetrySettingsStore.saveActiveTelemetryGauge(latestGauge)
                        }
                    }
                }
                updateHudOverlay()
                CarToast.makeText(
                    screen.carContext,
                    "Switched to ${nextGauge.label}",
                    CarToast.LENGTH_SHORT
                ).show()
            }
            return
        }
        if (screen.drivingSessionPanelView?.visibility == View.VISIBLE &&
            screen.drivingSessionPanelView?.hitTestGpsLossSaveBanner(x, y) == true
        ) {
            RadarAppState.requestConfirmSaveGpsLossZone()
            CarToast.makeText(
                screen.carContext,
                "Garage dead zone saved & radar muted",
                CarToast.LENGTH_SHORT
            ).show()
            return
        }
        if (!playCompliant && screen.rightActionRailView?.visibility == View.VISIBLE) {
            when (screen.rightActionRailView?.hitTest(x, y)) {
                RightRailAction.SEARCH -> {
                    if (RadarAppState.isSimulationLoopActive.value) {
                        CarToast.makeText(
                            screen.carContext,
                            "Route search locked during simulation loop",
                            CarToast.LENGTH_SHORT
                        ).show()
                        return
                    }
                    screen.screenManager.push(DestinationSearchScreen(screen.carContext))
                    return
                }
                RightRailAction.SMART_CONTEXT -> {
                    if (RadarAppState.activeDestination.value != null && screen.completedTripSummary == null) {
                        if (RadarAppState.isSimulationLoopActive.value) {
                            CarToast.makeText(
                                screen.carContext,
                                "Detour locked during simulation loop",
                                CarToast.LENGTH_SHORT
                            ).show()
                            return
                        }
                        CarToast.makeText(screen.carContext, "Finding fastest detour...", CarToast.LENGTH_SHORT).show()
                        RadarAppState.requestDetourRoute()
                    } else {
                        screen.screenManager.push(CarRadarBandDashboardScreen(screen.carContext))
                    }
                    return
                }
                RightRailAction.SETTINGS -> {
                    screen.screenManager.push(CarSettingsScreen(screen.carContext))
                    return
                }
                null -> Unit
            }
        }
        val radarAlertCard = screen.topRightAlertView
        if (radarAlertCard != null &&
            radarAlertCard.visibility == View.VISIBLE &&
            hitTestViewBounds(radarAlertCard, x, y, padDp = 0f)
        ) {
            if (radarAlertCard.isLaserJammerActivelyJamming) {
                // Safety invariant: one-way laser jammer disarm (BTreqMUTE:4 only; zero Re-Arm)
                radarAlertCard.triggerOneWayLaserJammerDisarm()
            } else if (radarAlertCard.isShowingSilent) {
                dispatchRadarAlertUnmuteFromCard()
            } else {
                dispatchRadarAlertMuteFromCard()
            }
            return
        }
        val rightWazeCard = screen.playCompliantWazeAlertView
        if (rightWazeCard != null &&
            rightWazeCard.visibility == View.VISIBLE &&
            hitTestViewBounds(rightWazeCard, x, y, padDp = 0f)
        ) {
            handleWazeBannerTap()
            return
        }
        val wazeCard = screen.topLeftWazeHazardView
        if (!playCompliant &&
            wazeCard != null &&
            wazeCard.visibility == View.VISIBLE &&
            hitTestViewBounds(wazeCard, x, y, padDp = 0f)
        ) {
            handleWazeBannerTap()
            return
        }
    }

    /**
     * Dispatches strictly one-way laser jammer disarm (`RadarAppState.disarmLaserJammer()` ->
     * `BTreqMUTE:4`). Re-arming stays strictly physical-detector-only.
     */
    private fun dispatchOneWayLaserJammerDisarm() {
        val feedback = RadarAppState.disarmLaserJammer()
        CarToast.makeText(screen.carContext, feedback.message, CarToast.LENGTH_SHORT).show()
        updateTopRightAlertOverlay()
        updateHudOverlay()
        screen.invalidateTemplateIfChanged()
    }

    /**
     * Dispatches hardware unmute (`BTreqMUTE:0`) via [RadarAppState.dismissPrimaryThreatOnTap] /
     * [RadarAppState.unmuteAllAndSyncHardware] when tapping any muted alert card (Laser, Ka, K, X,
     * MRCD, or Gatso) while not actively `JAMMING`.
     */
    private fun dispatchRadarAlertUnmuteFromCard() {
        val nowMs = System.currentTimeMillis()
        val primaryRadarThreat = screen.activeThreatUiState.primaryThreat?.takeIf { it.isRadar }
            ?: screen.activeThreatUiState.rankedThreats.firstOrNull { it.isRadar }
        val toastLabel = if (primaryRadarThreat != null) {
            RadarAppState.dismissPrimaryThreatOnTap(
                item = primaryRadarThreat.copy(isSilent = true),
                nowMs = nowMs
            ).also {
                screen.activeThreatUiState = RadarAppState.activeThreatUiState.value
                screen.enforcementRisk = screen.activeThreatUiState.enforcementRisk
            }
        } else {
            RadarAppState.unmuteAllAndSyncHardware(nowMs)
            "Radar unmuted"
        }
        screen.activeRadar = RadarAppState.activeRadarAlert.value
        CarToast.makeText(screen.carContext, toastLabel, CarToast.LENGTH_SHORT).show()
        updateTopRightAlertOverlay()
        updateTopCornerBadges()
        updateHudOverlay()
        screen.invalidateTemplateIfChanged()
    }

    private fun dispatchRadarAlertMuteFromCard() {
        val nowMs = System.currentTimeMillis()
        val radarId = screen.activeRadar?.id
            ?: screen.activeTrackedBogeys.firstOrNull()?.alertId
            ?: "radar_primary"
        val isCurrentlyMuted = screen.topRightAlertView?.isShowingSilent == true ||
            RadarAppState.isAlertMuted(radarId, nowMs) ||
            RadarAppState.isUnifiedHudMuted(nowMs) ||
            RadarAppState.r8Muted.value ||
            screen.activeRadar?.let { !it.isGhostTail && it.isMuted } == true
        if (isCurrentlyMuted) {
            dispatchRadarAlertUnmuteFromCard()
            return
        }
        val primaryRadarThreat = screen.activeThreatUiState.primaryThreat?.takeIf { it.isRadar }
            ?: screen.activeThreatUiState.rankedThreats.firstOrNull { it.isRadar }
        val toastLabel = if (primaryRadarThreat != null) {
            RadarAppState.dismissPrimaryThreatOnTap(
                item = primaryRadarThreat.copy(isSilent = false),
                nowMs = nowMs
            ).also {
                screen.activeThreatUiState = RadarAppState.activeThreatUiState.value
                screen.enforcementRisk = screen.activeThreatUiState.enforcementRisk
            }
        } else {
            val deadline = RadarAppState.muteAlertOnTap(alertId = radarId, isRadar = true, nowMs = nowMs)
            val mutedSecs = (((deadline - nowMs) + 999L) / 1000L).toInt().coerceIn(1, 30)
            "Radar muted for ${mutedSecs}s"
        }
        screen.activeRadar = RadarAppState.activeRadarAlert.value
        CarToast.makeText(screen.carContext, toastLabel, CarToast.LENGTH_SHORT).show()
        updateTopRightAlertOverlay()
        updateTopCornerBadges()
        updateHudOverlay()
        screen.invalidateTemplateIfChanged()
    }

    internal fun showIncidentReportOverlay() {
        val overlay = screen.incidentReportOverlay ?: return
        applyFrameLayoutParamsIfChanged(overlay, buildIncidentReportOverlayLayoutParams())
        overlay.applyTheme(resolveOverlayIsNight())
        overlay.visibility = View.VISIBLE
        scheduleDeferredHudSafeZoneSync()
        screen.reportOverlayAutoDismissJob?.cancel()
        screen.reportOverlayAutoDismissJob = screen.screenScope.launch {
            delay(12_000L)
            dismissIncidentReportOverlay()
        }
    }

    internal fun dismissIncidentReportOverlay() {
        screen.reportOverlayAutoDismissJob?.cancel()
        screen.reportOverlayAutoDismissJob = null
        val overlay = screen.incidentReportOverlay
        if (overlay != null && overlay.visibility != View.GONE) {
            overlay.visibility = View.GONE
            scheduleDeferredHudSafeZoneSync()
        }
    }

    private fun resolveRoadAlertForId(alertId: String): RoadAlert? {
        if (alertId.isBlank()) return null
        return screen.aheadAlerts.firstOrNull { it.id == alertId }
            ?: RadarAppState.filteredSabreAlerts.value.firstOrNull { it.id == alertId }
            ?: RadarAppState.rawSabreAlerts.value.firstOrNull { it.id == alertId }
    }

    /**
     * Single-tap trip-scoped dismissal for the currently bound Android Auto Waze hazard banner
     * (`topLeftWazeHazardView` / `playCompliantWazeAlertView`). Never engages radar 30s mute or
     * cycles the same alert back onto the card; immediately hides the banner (or advances strictly
     * to a different non-dismissed alert), keeps the map pin grayed out, and shows `"Hazard dismissed"`.
     */
    internal fun handleWazeBannerTap(): Boolean {
        val nowMs = System.currentTimeMillis()
        val resolvedTarget = boundWazeBannerTarget ?: run {
            val topCrowd = screen.activeThreatUiState.rankedThreats.firstOrNull { threat ->
                !threat.isRadar &&
                    !threat.isHotspot &&
                    threat.category != ActiveThreatCategory.HOTSPOT &&
                    !RadarAppState.isSabreAlertDismissed(alertId = threat.id, type = threat.sabreAlertType)
            }
            if (topCrowd != null) {
                val matchedRoad = resolveRoadAlertForId(topCrowd.id)
                val matchedIncident = screen.trafficIncidents.firstOrNull { it.id == topCrowd.id }
                BoundWazeBannerTarget(
                    alertId = topCrowd.id,
                    roadAlert = matchedRoad,
                    alertType = topCrowd.sabreAlertType ?: matchedRoad?.type,
                    lat = matchedRoad?.lat ?: matchedIncident?.lat,
                    lng = matchedRoad?.lng ?: matchedIncident?.lng
                )
            } else {
                val activeCamAlert = RadarAppState.activeCameraAlert.value
                val staticCamDismissed = activeCamAlert != null &&
                    RadarAppState.isSabreAlertDismissed(
                        alertId = activeCamAlert.camera.id,
                        type = SabreAlertType.CAMERA
                    )
                if (activeCamAlert != null &&
                    shouldRenderStaticCameraBanner(
                        activeCameraAlert = activeCamAlert,
                        settings = RadarAppState.settings.value,
                        isDismissed = staticCamDismissed
                    )
                ) {
                    BoundWazeBannerTarget(
                        alertId = activeCamAlert.camera.id,
                        roadAlert = null,
                        alertType = SabreAlertType.CAMERA,
                        lat = activeCamAlert.camera.lat,
                        lng = activeCamAlert.camera.lng
                    )
                } else {
                    val fallback = screen.activeTopRightBanner?.takeIf { !it.isRadar && it.isSabreAlert }
                        ?: screen.activePersistentSabreBanner?.takeIf { !it.isRadar && it.isSabreAlert }
                    fallback?.let { banner ->
                        val matchedRoad = resolveRoadAlertForId(banner.id)
                        BoundWazeBannerTarget(
                            alertId = banner.id,
                            roadAlert = matchedRoad,
                            alertType = banner.sabreAlertType ?: matchedRoad?.type,
                            lat = matchedRoad?.lat,
                            lng = matchedRoad?.lng
                        )
                    }
                }
            }
        } ?: return false

        val matchedRoadAlert = resolvedTarget.roadAlert ?: resolveRoadAlertForId(resolvedTarget.alertId)
        val nextQueued = if (matchedRoadAlert != null) {
            RadarAppState.dismissSabreAlert(alert = matchedRoadAlert, nowMs = nowMs)
        } else {
            RadarAppState.dismissSabreAlert(
                alertId = resolvedTarget.alertId,
                type = resolvedTarget.alertType,
                lat = resolvedTarget.lat,
                lng = resolvedTarget.lng,
                nowMs = nowMs
            )
        }

        boundWazeBannerTarget = null
        screen.activeThreatUiState = RadarAppState.activeThreatUiState.value
        screen.enforcementRisk = screen.activeThreatUiState.enforcementRisk
        screen.activePersistentSabreBanner = nextQueued

        val currentBanner = screen.activeTopRightBanner
        if (currentBanner != null &&
            currentBanner.isSabreAlert &&
            (currentBanner.id == resolvedTarget.alertId ||
                RadarAppState.isSabreAlertDismissed(alertId = currentBanner.id, type = currentBanner.sabreAlertType))
        ) {
            screen.alertAutoHideJob?.cancel()
            screen.alertAutoHideJob = null
            screen.activeTopRightBanner = nextQueued
            if (nextQueued == null) {
                RadarAppState.clearThreatBanner()
            }
        }

        screen.surfaceController.renderSabreMarkers()
        updateTopRightAlertOverlay(syncBottomTicker = true)
        updateTopCornerBadges()
        updateHudOverlay()
        CarToast.makeText(screen.carContext, "Hazard dismissed", CarToast.LENGTH_SHORT).show()
        screen.invalidateTemplateIfChanged()
        return true
    }

    internal fun handleAlertBannerTap(): Boolean {
        val nowMs = System.currentTimeMillis()
        val primary = screen.activeThreatUiState.primaryThreat
        if (primary != null) {
            if (!primary.isRadar && !primary.isHotspot && primary.category != ActiveThreatCategory.HOTSPOT) {
                return handleWazeBannerTap()
            }
            val toastLabel = RadarAppState.dismissPrimaryThreatOnTap(primary, nowMs)
            screen.activeThreatUiState = RadarAppState.activeThreatUiState.value
            screen.enforcementRisk = screen.activeThreatUiState.enforcementRisk
            screen.surfaceController.renderSabreMarkers()
            CarToast.makeText(screen.carContext, toastLabel, CarToast.LENGTH_SHORT).show()
            updateTopRightAlertOverlay()
            updateTopCornerBadges()
            updateHudOverlay()
            screen.invalidateTemplateIfChanged()
            return true
        }

        val banner = screen.activeTopRightBanner ?: return false
        if (banner.isSabreAlert) {
            return handleWazeBannerTap()
        }

        val deadline = RadarAppState.muteAlertOnTap(
            alertId = banner.id,
            isRadar = banner.isRadar,
            nowMs = nowMs
        )
        val mutedSecs = (((deadline - nowMs) + 999L) / 1000L).toInt().coerceIn(1, 30)
        val toastLabel = if (banner.isRadar) {
            "Radar muted for ${mutedSecs}s"
        } else {
            "Alert muted for ${mutedSecs}s"
        }
        CarToast.makeText(screen.carContext, toastLabel, CarToast.LENGTH_SHORT).show()
        updateTopRightAlertOverlay()
        updateHudOverlay()
        screen.invalidateTemplateIfChanged()
        return true
    }

    internal fun buildBottomHudBarLayoutParams(): FrameLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val bottomMarginPx = computeBottomSafeMarginPx(
            surfaceHeight = metrics.surfaceHeightPx,
            stableAreaBottom = resolveEffectiveBottomRowStableBottomPx(metrics),
            visibleAreaBottom = metrics.visibleRect.bottom,
            density = density,
            playCompliantModeEnabled = playCompliant,
            bottomTrimPx = metrics.bottomTrimPx
        )
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM
            setMargins(
                metrics.bottomLeftMarginPx,
                0,
                resolveEffectiveBottomRightMarginPx(metrics),
                bottomMarginPx
            )
        }
    }

    internal fun buildTopRightStackLayoutParams(): FrameLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val leftMarginPx = metrics.topContainerLeftMarginPx
        // Single clean top margin (filters pre-settle Coolwalk header drop in custom full-screen mode)
        val topMarginPx = resolveTopHudTopMarginPx(metrics, playCompliant)
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            setMargins(
                leftMarginPx,
                topMarginPx,
                metrics.topContainerRightMarginPx,
                (8f * density).roundToInt()
            )
        }
    }

    internal fun buildTopMergedRowLayoutParams(): LinearLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val railView = screen.rightActionRailView
        val isRailVisible = !playCompliant && railView?.visibility == View.VISIBLE
        val activeRailLeft = if (isRailVisible) {
            railView?.left?.takeIf { it > 0 } ?: 0
        } else {
            0
        }
        val activeRailWidth = if (isRailVisible) {
            railView?.width?.takeIf { it > 0 }
                ?: railView?.measuredWidth?.takeIf { it > 0 }
                ?: 0
        } else {
            0
        }
        val containerWidthPx = screen.persistentHudLayer?.width?.takeIf { it > 0 }
            ?: metrics.surfaceWidthPx
        val viewDensity = screen.carContext.resources.displayMetrics.density
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.START or Gravity.TOP
            marginEnd = metrics.computeSessionEndMarginFromRailPx(
                actionRailLeftPx = activeRailLeft,
                actionRailWidthPx = activeRailWidth,
                viewDensity = viewDensity,
                containerWidthPx = containerWidthPx,
                isRailVisible = isRailVisible
            )
        }
    }

    internal fun buildTopLeftTurnColumnLayoutParams(
        expandForEvTelemetry: Boolean = TurnSubPillBinder.hasActiveEvEfficiencyReadout(RadarAppState.evTelemetryState.value),
        playCompliantClamp: Boolean = RadarAppState.playCompliantAaLayoutEnabled.value
    ): LinearLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        val targetWidth = if (metrics.surfaceWidthPx > 0) {
            TopLeftCascadingTurnStackView.resolveConstrainedWidthPx(
                metrics = metrics,
                expandForEvTelemetry = expandForEvTelemetry,
                playCompliantClamp = playCompliantClamp
            )
        } else {
            0
        }
        return LinearLayout.LayoutParams(
            targetWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            if (targetWidth == 0) 1.0f else 0f
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }

    internal fun buildTopRightSessionCardLayoutParams(): LinearLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        val targetWidth = if (metrics.surfaceWidthPx > 0 && metrics.topRightSessionCardMaxWidthPx > 0) {
            metrics.topRightSessionCardMaxWidthPx
        } else {
            0
        }
        return LinearLayout.LayoutParams(
            targetWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            if (targetWidth == 0) 1.0f else 0f
        ).apply {
            gravity = Gravity.TOP or Gravity.END
        }
    }

    internal fun buildTopAlertSubStackLayoutParams(): LinearLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        return LinearLayout.LayoutParams(
            metrics.threatBannerWidthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
    }

    internal fun buildRightActionRailLayoutParams(): FrameLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(
                0,
                computeRightActionRailTopMarginPx(metrics),
                resolveEffectiveRightActionRailRightMarginPx(metrics),
                0
            )
        }
    }

    private fun resolveOverlayContainerWidthPx(metrics: AutoViewportMetrics): Int =
        screen.transientOverlayLayer?.width?.takeIf { it > 0 }
            ?: screen.persistentHudLayer?.width?.takeIf { it > 0 }
            ?: metrics.surfaceWidthPx

    private fun resolveOverlayContainerHeightPx(metrics: AutoViewportMetrics): Int =
        screen.transientOverlayLayer?.height?.takeIf { it > 0 }
            ?: screen.persistentHudLayer?.height?.takeIf { it > 0 }
            ?: metrics.surfaceHeightPx

    internal fun buildRightAlertStackLayoutParams(): FrameLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val railView = screen.rightActionRailView
        val isRailVisible = !playCompliant && railView?.visibility == View.VISIBLE
        val activeRailLeft = if (isRailVisible) {
            railView?.left?.takeIf { it > 0 } ?: 0
        } else {
            0
        }
        val activeRailWidth = if (isRailVisible) {
            railView?.width?.takeIf { it > 0 }
                ?: railView?.measuredWidth?.takeIf { it > 0 }
                ?: 0
        } else {
            0
        }
        val containerWidthPx = screen.persistentHudLayer?.width?.takeIf { it > 0 }
            ?: metrics.surfaceWidthPx
        val containerHeightPx = screen.persistentHudLayer?.height?.takeIf { it > 0 }
            ?: metrics.surfaceHeightPx
        val viewDensity = screen.carContext.resources.displayMetrics.density
        val desiredWidth = metrics.computeRightAlertMaxWidthPx(
            actionRailLeftPx = activeRailLeft,
            actionRailWidthPx = activeRailWidth,
            isRailVisible = isRailVisible,
            viewDensity = viewDensity,
            containerWidthPx = containerWidthPx
        )
        val baseTopMarginPx = resolveRightAlertStackTopMarginPx(metrics)
        val baseRightMarginPx = metrics.computeRightAlertRightMarginPx(
            actionRailLeftPx = activeRailLeft,
            actionRailWidthPx = activeRailWidth,
            isRailVisible = isRailVisible,
            viewDensity = viewDensity,
            containerWidthPx = containerWidthPx
        )
        val clamped = computeClampedRightAlertStackMarginsPx(
            containerWidthPx = containerWidthPx,
            containerHeightPx = containerHeightPx,
            cardWidthPx = desiredWidth,
            baseLeftMarginPx = metrics.topContainerLeftMarginPx,
            baseTopMarginPx = baseTopMarginPx,
            baseRightMarginPx = baseRightMarginPx,
            offsetXPx = metrics.dialogOffsetXPx,
            offsetYPx = metrics.dialogOffsetYPx,
            density = metrics.surfaceDensity,
            isCompactLowDpi = metrics.isCompactLowDpi,
            visibleBoundsPx = resolveVisibleBoundsPx(metrics)
        )
        return FrameLayout.LayoutParams(
            desiredWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(
                clamped.leftMarginPx,
                clamped.topMarginPx,
                clamped.rightMarginPx,
                clamped.bottomMarginPx
            )
        }
    }

    internal fun buildTopCenterTransientStackLayoutParams(): FrameLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val railView = screen.rightActionRailView
        val isRailVisible = !playCompliant && railView?.visibility == View.VISIBLE
        val activeRailLeft = if (isRailVisible) {
            railView?.left?.takeIf { it > 0 } ?: 0
        } else {
            0
        }
        val activeRailWidth = if (isRailVisible) {
            railView?.width?.takeIf { it > 0 }
                ?: railView?.measuredWidth?.takeIf { it > 0 }
                ?: 0
        } else {
            0
        }
        val containerWidthPx = resolveOverlayContainerWidthPx(metrics)
        val containerHeightPx = resolveOverlayContainerHeightPx(metrics)
        val viewDensity = screen.carContext.resources.displayMetrics.density
        val baseRightMarginPx = resolveTopCenterTransientRightMarginPx(
            metrics = metrics,
            actionRailLeftPx = activeRailLeft,
            actionRailWidthPx = activeRailWidth,
            isRailVisible = isRailVisible,
            viewDensity = viewDensity,
            containerWidthPx = containerWidthPx
        )
        val hasMeasuredPromptWidth = metrics.surfaceWidthPx > 0 && metrics.fasterRoutePromptWidthPx > 0
        val clamped = computeClampedTopCenterTransientMarginsPx(
            containerWidthPx = containerWidthPx,
            containerHeightPx = containerHeightPx,
            cardWidthPx = metrics.fasterRoutePromptWidthPx,
            baseLeftMarginPx = metrics.topContainerLeftMarginPx,
            baseTopMarginPx = computeDynamicTopClearancePx(
                metrics = metrics,
                baselineTopPx = metrics.transientBannerTopMarginPx,
                forRightRailOnly = false
            ),
            baseRightMarginPx = baseRightMarginPx,
            offsetXPx = metrics.dialogOffsetXPx,
            offsetYPx = metrics.dialogOffsetYPx,
            density = metrics.surfaceDensity,
            visibleBoundsPx = resolveVisibleBoundsPx(metrics),
            playCompliantModeEnabled = playCompliant,
            effectiveShapeClass = metrics.effectiveShapeClass
        )
        return FrameLayout.LayoutParams(
            if (hasMeasuredPromptWidth) metrics.fasterRoutePromptWidthPx else ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setMargins(
                clamped.leftMarginPx,
                clamped.topMarginPx,
                clamped.rightMarginPx,
                clamped.bottomMarginPx
            )
        }
    }

    internal fun updateRightActionRail() {
        val rail = screen.rightActionRailView ?: return
        rail.setHorizontalMode(screen.viewportMetrics.isHorizontalRightRail)
        if (screen.completedTripSummary != null ||
            screen.isRouteOverviewMode ||
            RadarAppState.playCompliantAaLayoutEnabled.value
        ) {
            rail.visibility = View.GONE
            syncDynamicTopClearance()
            return
        }
        rail.updateState(
            isNight = resolveOverlayIsNight(),
            isNavigating = RadarAppState.activeDestination.value != null
        )
        if (rail.visibility != View.VISIBLE) {
            rail.visibility = View.VISIBLE
        }
        syncDynamicTopClearance()
    }

    internal fun buildFasterRoutePromptLayoutParams(): LinearLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        return LinearLayout.LayoutParams(
            metrics.fasterRoutePromptWidthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = (6f * metrics.surfaceDensity).roundToInt()
        }
    }

    internal fun buildIncidentReportOverlayLayoutParams(): FrameLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val defaultPad = (16f * metrics.surfaceDensity).roundToInt()
        val clamped = computeClampedIncidentReportMarginsPx(
            containerWidthPx = resolveOverlayContainerWidthPx(metrics),
            containerHeightPx = resolveOverlayContainerHeightPx(metrics),
            cardWidthPx = metrics.incidentOverlayWidthPx,
            baseLeftMarginPx = metrics.bottomLeftMarginPx,
            baseTopMarginPx = defaultPad,
            baseRightMarginPx = metrics.bottomRightMarginPx,
            baseBottomMarginPx = metrics.bottomSafeMarginPx,
            offsetXPx = metrics.dialogOffsetXPx,
            offsetYPx = metrics.dialogOffsetYPx,
            density = metrics.surfaceDensity,
            isCompactLowDpi = metrics.isCompactLowDpi,
            visibleBoundsPx = resolveVisibleBoundsPx(metrics),
            playCompliantModeEnabled = playCompliant,
            effectiveShapeClass = metrics.effectiveShapeClass
        )
        return FrameLayout.LayoutParams(
            metrics.incidentOverlayWidthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            setMargins(
                clamped.leftMarginPx,
                clamped.topMarginPx,
                clamped.rightMarginPx,
                clamped.bottomMarginPx
            )
        }
    }

    internal fun resolveOverlayIsNight(): Boolean {
        val currentSettings = RadarAppState.settings.value
        return MapThemeResolver.resolve(
            mode = currentSettings.mapStyleMode,
            carHeadlightsDarkMode = screen.carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = currentSettings.mapViewTheme,
            appThemeMode = currentSettings.appThemeMode
        ).isDark
    }

    internal fun resolveRiskBadgeMutedState(): Boolean {
        if (RadarAppState.isUnifiedHudMuted()) return true
        val threatUi = screen.activeThreatUiState
        if (threatUi.isPrimaryRadarMuted || threatUi.primaryRadarMuteReason != null) {
            return true
        }
        val primaryRadarThreat = threatUi.primaryThreat?.takeIf { it.isRadar }
            ?: threatUi.rankedThreats.firstOrNull { it.isRadar }
        if (primaryRadarThreat != null &&
            (primaryRadarThreat.isMuted ||
                primaryRadarThreat.muteReason != null ||
                !primaryRadarThreat.muteReasonLabel.isNullOrBlank())
        ) {
            return true
        }
        val isDetectorConnected = screen.unidenState is UnidenConnectionState.Connected
        if (!isDetectorConnected) return false
        val cleanActiveRadar = screen.activeRadar?.takeIf { !it.isJunked }
        val cleanTrackedBogeys = screen.activeTrackedBogeys.filterNot { it.isJunked }
        if (cleanActiveRadar == null && cleanTrackedBogeys.isEmpty() && !threatUi.hasActiveRadarLock) {
            return false
        }
        val primaryBogey = cleanTrackedBogeys.firstOrNull { it.isPriority } ?: cleanTrackedBogeys.firstOrNull()
        val isGpsLossMuteActive = screen.gpsLossMuteState.isMutedForGpsLoss ||
            RadarAppState.isGpsLossRadarMuteActive()
        val activeSuppressionReason = RadarAppState.activeAlertSuppressionReason.value?.takeIf { it.isNotBlank() }
        val primaryDetailMuteReason = primaryBogey?.detailLabel?.takeIf {
            TopRightAlertHudView.hasExplicitMuteReasonKeyword(it)
        }
        return cleanActiveRadar?.isMuted == true ||
            primaryBogey?.status == BogeyTelemetryStatus.LOCKED_OUT ||
            isGpsLossMuteActive ||
            !activeSuppressionReason.isNullOrBlank() ||
            !primaryDetailMuteReason.isNullOrBlank()
    }

    internal fun updateTopCornerBadges() {
        val riskBadge = screen.riskCircleBadgeView
        val trafficBox = screen.trafficStatusBoxView
        if (screen.completedTripSummary != null || screen.isRouteOverviewMode) {
            riskBadge?.visibility = View.GONE
            trafficBox?.visibility = View.GONE
            return
        }
        val isNight = resolveOverlayIsNight()
        val showRisk = RadarAppState.settings.value.riskScoreEnabled
        if (riskBadge != null) {
            val syncedRiskScore = screen.activeThreatUiState.enforcementRisk.score
            riskBadge.updateRisk(
                score = if (showRisk) syncedRiskScore else 0,
                isNight = isNight,
                isMuted = resolveRiskBadgeMutedState()
            )
            if (riskBadge.visibility != View.VISIBLE) riskBadge.visibility = View.VISIBLE
            riskBadge.invalidate()
        }
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val isActiveNavigation = RadarAppState.activeDestination.value != null
        if (trafficBox != null) {
            val shouldShowTraffic = TrafficStatusBoxView.shouldShowTrafficPill(
                playCompliantModeEnabled = playCompliant,
                isActiveNavigation = isActiveNavigation
            )
            if (!shouldShowTraffic) {
                if (trafficBox.visibility != View.GONE) {
                    trafficBox.visibility = View.GONE
                }
            } else {
                val activeDelaySeconds = if (isActiveNavigation) {
                    screen.navStepPreview?.trafficDelaySeconds ?: 0
                } else {
                    screen.trafficIncidents.maxOfOrNull { it.delaySeconds } ?: 0
                }
                trafficBox.updateTrafficDelay(delaySeconds = activeDelaySeconds, isNight = isNight)
                if (trafficBox.visibility != View.VISIBLE) trafficBox.visibility = View.VISIBLE
            }
        }
        syncPlayCompliantBottomLeftClearance(
            playCompliantModeEnabled = playCompliant,
            isActiveNavigation = isActiveNavigation
        )
    }

    private fun syncPlayCompliantBottomLeftClearance(
        playCompliantModeEnabled: Boolean,
        isActiveNavigation: Boolean
    ) {
        val bottomLeft = screen.bottomLeftContainer ?: return
        val lp = bottomLeft.layoutParams as? LinearLayout.LayoutParams ?: return
        val metrics = screen.viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val rowBottomMarginPx = (screen.bottomHudBarRow?.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin
            ?: computeBottomSafeMarginPx(
                surfaceHeight = metrics.surfaceHeightPx,
                stableAreaBottom = resolveEffectiveBottomRowStableBottomPx(metrics),
                visibleAreaBottom = metrics.visibleRect.bottom,
                density = density,
                playCompliantModeEnabled = playCompliantModeEnabled,
                bottomTrimPx = metrics.bottomTrimPx
            )
        val requiredTotalBottomLeftMarginPx = AutoViewportMetrics.computeBottomLeftClusterTotalMarginPx(
            surfaceHeightPx = metrics.surfaceHeightPx,
            visibleAreaBottomPx = metrics.visibleRect.bottom,
            stableAreaBottomPx = metrics.stableRect.bottom,
            density = density,
            hasNativeTravelEstimate = playCompliantModeEnabled && isActiveNavigation,
            bottomTrimPx = metrics.bottomTrimPx
        )
        val desiredBottomMarginPx = (requiredTotalBottomLeftMarginPx - rowBottomMarginPx).coerceAtLeast(0)
        if (lp.bottomMargin != desiredBottomMarginPx) {
            lp.bottomMargin = desiredBottomMarginPx
            bottomLeft.layoutParams = lp
            bottomLeft.requestLayout()
            ensureBottomHudLayoutSyncedForHitTest(allowImmediateSync = false)
            scheduleDeferredHudSafeZoneSync()
        }
    }

    internal fun updateHotspotCountdownOverlay() {
        updateTopRightAlertOverlay()
    }

    internal fun updateFasterRoutePromptOverlay() {
        val prompt = screen.fasterRoutePromptView ?: return
        val offer = screen.activeFasterRouteOffer
        if (screen.completedTripSummary != null ||
            screen.isRouteOverviewMode ||
            RadarAppState.activeDestination.value == null ||
            offer == null ||
            offer.isExpired()
        ) {
            if (offer?.isExpired() == true) {
                RadarAppState.dismissFasterRouteOffer()
            }
            if (prompt.visibility != View.GONE) {
                prompt.visibility = View.GONE
                scheduleDeferredHudSafeZoneSync()
            }
            return
        }
        prompt.updateOffer(offer = offer, isNight = resolveOverlayIsNight())
        if (prompt.visibility != View.VISIBLE) {
            prompt.visibility = View.VISIBLE
            scheduleDeferredHudSafeZoneSync()
        }
    }

    internal fun resolveEffectiveActiveNavigationState(): ActiveNavigationState {
        val stateFromFlow = RadarAppState.activeNavigationState.value
        screen.activeNavigationState = stateFromFlow
        if (stateFromFlow.isActive) return stateFromFlow

        val activeDest = RadarAppState.activeDestination.value
        val step = screen.navStepPreview
        if (activeDest != null && step != null && TurnManeuverHudView.shouldShowForActiveRoute(step)) {
            val rawCurrentRoad = screen.currentRoadName?.takeIf { it.isNotBlank() }
                ?: screen.freeDriveLocationInfo.streetName?.takeIf { it.isNotBlank() }
                ?: step.roadName
            return ActiveNavigationState.fromPreviewAndPlan(
                destination = activeDest,
                plan = RadarAppState.activeRoutePlan.value,
                stepIndex = RadarAppState.activeRouteStepIndex.value,
                preview = step,
                currentRoad = rawCurrentRoad
            )
        }
        return stateFromFlow
    }

    private fun resolveLiveToggleSpeedMph(): Double {
        val sample = RadarAppState.carHardwareSpeedSample.value
        if (sample != null) {
            val ageMs = (System.currentTimeMillis() - sample.updatedAtMs).coerceAtLeast(0L)
            if (ageMs <= TunnelDeadReckoningEngine.CAR_SPEED_STALE_MS &&
                sample.speedMph.isFinite() &&
                sample.speedMph >= 0.0
            ) {
                return sample.speedMph
            }
        }
        return screen.surfaceController.resolveLiveVehicleSpeedMph(
            RadarAppState.currentLocation.value
        )
    }

    private fun computeCurrentThinNavHighPriorityRfAlert(
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val conn = screen.unidenState
        val isConnected = conn is UnidenConnectionState.Connected
        val isHardwareMuted = RadarAppState.r8Muted.value ||
            (conn is UnidenConnectionState.Connected && conn.isMuted)
        val isManualOrInstantMuted = RadarAppState.isManualMuteActive(nowMs) ||
            RadarAppState.isInstantMuteActive(nowMs)
        return hasActiveThinNavHighPriorityRfAlert(
            isDetectorConnected = isConnected,
            trackedBogeys = screen.activeTrackedBogeys,
            activeRadar = screen.activeRadar ?: RadarAppState.activeRadarAlert.value,
            activeThreatUiState = screen.activeThreatUiState,
            gpsLossMuteState = screen.gpsLossMuteState,
            settings = settings,
            isDetectorHardwareMuted = isHardwareMuted,
            isManualOrInstantMuteActive = isManualOrInstantMuted,
            isAlertIdMuted = { alertId -> RadarAppState.isAlertMuted(alertId, nowMs) }
        )
    }

    private fun computeCurrentThinNavHighPriorityCrowdAlert(
        activeCameraAlert: ActiveCameraAlert?
    ): Boolean {
        val fallbackBanner = screen.activeTopRightBanner?.takeIf { !it.isRadar && it.isSabreAlert }
            ?: screen.activePersistentSabreBanner?.takeIf { !it.isRadar && it.isSabreAlert }
        return hasActiveThinNavHighPriorityCrowdAlert(
            rankedThreats = screen.activeThreatUiState.rankedThreats,
            fallbackBanner = fallbackBanner,
            activeCameraAlert = activeCameraAlert,
            roadAlertLookup = ::resolveRoadAlertForId,
            incidentLookup = { id -> screen.trafficIncidents.firstOrNull { it.id == id } },
            isRoadAlertDismissed = { roadAlert -> RadarAppState.isSabreAlertDismissed(roadAlert) },
            isAlertIdDismissed = { id, type -> RadarAppState.isSabreAlertDismissed(alertId = id, type = type) }
        )
    }

    internal fun updateTurnManeuverOverlay() {
        val stack = screen.topLeftTurnStackView
        val card = screen.turnManeuverView ?: return
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val currentSettings = RadarAppState.settings.value
        if (screen.completedTripSummary != null || screen.isRouteOverviewMode || playCompliant) {
            cancelThinNavHoldExpiry()
            pendingManualQuickRerouteCycleTick = false
            val previousThinNavState = thinNavMemory.lastState
            thinNavMemory = ThinNavMemory(
                lastState = ThinNavHudState.OFF_FULL_CARD,
                activeStepSemanticKey = null,
                isApproachLatched = false,
                newLegHoldUntilElapsedMs = 0L,
                lastThinNavEnabled = currentSettings.thinNavEnabled,
                lastCorridorSwapGeneration = RadarAppState.corridorSwapGeneration.value,
                lastSilentAtomicSwapGeneration = RadarAppState.silentAtomicSwapGeneration.value
            )
            if (playCompliant) {
                stopStartupChipsTimeoutLoop()
            }
            if (stack != null) {
                stack.applyThinNavState(
                    renderFullTurnCard = true,
                    deltaLabel = null,
                    deltaOverrideColorArgb = null
                )
                stack.hideAll(includeHazardAlert = playCompliant)
                if (playCompliant) {
                    stack.visibility = View.GONE
                }
            } else {
                card.setThinNavCollapsedPillMode(false)
                card.setQuickRerouteDeltaDisplay(label = null, overrideTextColorArgb = null)
                card.visibility = View.GONE
                screen.secondaryTurnPreviewView?.visibility = View.GONE
                screen.thenTurnPreviewView?.visibility = View.GONE
            }
            if (previousThinNavState != ThinNavHudState.OFF_FULL_CARD) {
                syncDynamicTopClearance()
            }
            scheduleDeferredHudSafeZoneSync()
            return
        }
        if (stack != null && stack.visibility != View.VISIBLE) {
            stack.visibility = View.VISIBLE
        }

        val isNight = resolveOverlayIsNight()
        val isSatelliteHalo = currentSettings.mapViewTheme == MapViewTheme.SATELLITE
        val loc = RadarAppState.currentLocation.value
        val bearingDeg = screen.smoothedHeadingDeg?.toDouble()
            ?: loc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val rawEffectiveNavState = resolveEffectiveActiveNavigationState()
        val fallbackRoad = if (!rawEffectiveNavState.isActive) {
            screen.freeDriveLocationInfo.streetName.takeIf { it.isNotBlank() }
                ?: screen.currentRoadName?.takeIf { it.isNotBlank() }
        } else {
            screen.currentRoadName?.takeIf { it.isNotBlank() }
                ?: screen.freeDriveLocationInfo.streetName
        }
        val effectiveNavState = if (rawEffectiveNavState.isActive &&
            !fallbackRoad.isNullOrBlank() &&
            RadarForegroundService.isBareLocalityOrCityName(rawEffectiveNavState.currentRoad, screen.freeDriveLocationInfo.city) &&
            !RadarForegroundService.isBareLocalityOrCityName(fallbackRoad, screen.freeDriveLocationInfo.city)
        ) {
            rawEffectiveNavState.copy(currentRoad = fallbackRoad)
        } else {
            rawEffectiveNavState
        }
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val previousThinNavState = thinNavMemory.lastState
        val activeCameraAlert = RadarAppState.activeCameraAlert.value
        val staticCameraDismissed = activeCameraAlert != null &&
            RadarAppState.isSabreAlertDismissed(
                alertId = activeCameraAlert.camera.id,
                type = SabreAlertType.CAMERA
            )
        val manualCycleTick = if (pendingManualQuickRerouteCycleTick) {
            pendingManualQuickRerouteCycleTick = false
            currentSettings.thinNavEnabled && effectiveNavState.isActive
        } else {
            false
        }
        val thinNavEval = ThinNavStateMachine.evaluate(
            previous = thinNavMemory,
            thinNavEnabled = currentSettings.thinNavEnabled,
            etaDeadbandMinutes = currentSettings.clampedThinNavEtaDeadbandMinutes,
            navState = effectiveNavState,
            completedTripSummary = screen.completedTripSummary,
            tripCompleted = RadarAppState.tripCompleted.value,
            environmentMode = screen.drivingEnvironmentMode,
            configuredHighwayWakeMiles = resolveThinNavConfiguredHighwayWakeMiles(currentSettings),
            hasActiveHighPriorityRfAlert = computeCurrentThinNavHighPriorityRfAlert(currentSettings),
            corroboratedRlcPillActive = RadarAppState.corroboratedRlcPillActive.value,
            activeCameraAlert = activeCameraAlert,
            trafficCamerasEnabled = currentSettings.speedCameraAlertsEnabled ||
                currentSettings.redLightCameraAlertsEnabled,
            staticCameraDismissed = staticCameraDismissed,
            speedCameraAlertsEnabled = currentSettings.speedCameraAlertsEnabled,
            redLightCameraAlertsEnabled = currentSettings.redLightCameraAlertsEnabled,
            hasHighPriorityCrowdAlert = computeCurrentThinNavHighPriorityCrowdAlert(activeCameraAlert),
            corridorSwapGeneration = RadarAppState.corridorSwapGeneration.value,
            isManualQuickRerouteCycleTick = manualCycleTick,
            nowElapsedMs = nowElapsedMs,
            silentAtomicSwapGeneration = RadarAppState.silentAtomicSwapGeneration.value
        )
        thinNavMemory = thinNavEval.nextMemory
        cancelThinNavHoldExpiry()
        computeThinNavHoldExpiryDelayMs(
            state = thinNavEval.state,
            newLegHoldUntilElapsedMs = thinNavEval.nextMemory.newLegHoldUntilElapsedMs,
            nowElapsedMs = nowElapsedMs
        )?.let { holdDelayMs ->
            mainHandler.postDelayed(thinNavHoldExpiryRunnable, holdDelayMs)
        }
        val routeAlternativesCount = RadarAppState.routeAlternatives.value.size
            .takeIf { it > 0 }
            ?: screen.routeAlternatives.size
        val activeDeltaBadge = resolveActiveQuickRerouteDeltaBadge(
            isNavigationActive = effectiveNavState.isActive,
            routeAlternativesCount = routeAlternativesCount,
            candidateDelta = RadarAppState.quickRerouteCandidateDelta.value,
            cycleDeltaNotice = RadarAppState.quickRerouteCycleDeltaNotice.value
        )

        val cityStateLabel = screen.freeDriveLocationInfo.formattedCityState()
        val rawAccuracy = loc?.takeIf { it.hasAccuracy() }?.accuracy
        val liveGaugeState = RadarAppState.telemetryGaugeState.value
        val activeGaugeState = if (liveGaugeState.currentAltitudeMeters != null) {
            liveGaugeState
        } else {
            screen.telemetryGaugeState
        }
        val baroAltMeters = activeGaugeState.currentAltitudeMeters?.takeIf { it.isFinite() }
        val baroLocked = activeGaugeState.isAltitudeLocked && baroAltMeters != null
        val mslLocationAltMeters = loc?.let { com.example.service.MslAltitudeConverter.toMslAltitudeMeters(it) }
        val altitudeMeters = TurnSubPillBinder.resolveUnifiedFreeDriveAltitudeMeters(
            barometerFilteredAltitudeMeters = baroAltMeters,
            isBarometerAltitudeLocked = baroLocked,
            rawLocationAltitudeMeters = mslLocationAltMeters,
            freeDriveLocationAltitudeFeet = screen.freeDriveLocationInfo.altitudeFeet,
            gpsAccuracyMeters = rawAccuracy
        )
        val gpsAccuracyMeters = if (
            baroLocked &&
            (rawAccuracy == null || !rawAccuracy.isFinite() || rawAccuracy <= 0f ||
                rawAccuracy >= TurnManeuverHudView.HDOP_ALTITUDE_GATE_MAX_ACCURACY_METERS)
        ) {
            5.0f
        } else {
            rawAccuracy
        }
        val weather = screen.ambientWeatherSnapshot ?: RadarAppState.ambientWeather.value
        val evTelemetry = RadarAppState.evTelemetryState.value
        val expandLeftForEv = TurnSubPillBinder.hasActiveEvEfficiencyReadout(evTelemetry)
        val playCompliantClamp = RadarAppState.playCompliantAaLayoutEnabled.value

        if (stack != null) {
            if (lastAppliedTopLeftEvExpanded != expandLeftForEv) {
                lastAppliedTopLeftEvExpanded = expandLeftForEv
                stack.layoutParams = buildTopLeftTurnColumnLayoutParams(
                    expandForEvTelemetry = expandLeftForEv,
                    playCompliantClamp = playCompliantClamp
                )
            }
            stack.applyViewportConstraints(
                metrics = screen.viewportMetrics,
                measuredBottomControlsHeightPx = screen.bottomLeftContainer?.height ?: 0,
                expandForEvTelemetry = expandLeftForEv,
                playCompliantClamp = playCompliantClamp
            )
            stack.setSatelliteHaloEnabled(isSatelliteHalo)
            stack.bindActiveNavigationState(
                navState = effectiveNavState,
                isNight = isNight,
                bearingDeg = bearingDeg,
                fallbackCurrentRoadName = fallbackRoad,
                freeDriveCityState = cityStateLabel,
                altitudeMeters = altitudeMeters,
                gpsAccuracyMeters = gpsAccuracyMeters,
                ambientWeather = weather,
                useMetricUnits = currentSettings.useMetricUnits,
                highwayAdvanceMiles = currentSettings.tbtHighwayAdvanceMiles,
                surfaceAdvanceFeet = currentSettings.tbtSurfaceAdvanceFeet,
                drivingEnvironmentMode = screen.drivingEnvironmentMode,
                driverMode = screen.driverMode,
                settings = currentSettings,
                evTelemetry = evTelemetry,
                isSatelliteHalo = isSatelliteHalo
            )
            stack.applyThinNavState(
                renderFullTurnCard = thinNavEval.renderFullTurnCard,
                deltaLabel = activeDeltaBadge?.label,
                deltaOverrideColorArgb = activeDeltaBadge?.overrideTextColorArgb
            )
            updateStartupDestinationChipsInStack(
                stack = stack,
                isNight = isNight,
                isFreeDriveMode = !effectiveNavState.isActive &&
                    RadarAppState.activeDestination.value == null &&
                    !screen.isRouteOverviewMode &&
                    screen.completedTripSummary == null,
                location = loc
            )
        } else {
            card.setSatelliteHaloEnabled(isSatelliteHalo)
            screen.secondaryTurnPreviewView?.setSatelliteHaloEnabled(isSatelliteHalo)
            screen.thenTurnPreviewView?.setSatelliteHaloEnabled(isSatelliteHalo)
            card.bindActiveNavigationState(
                navState = effectiveNavState,
                isNight = isNight,
                bearingDeg = bearingDeg,
                fallbackCurrentRoadName = fallbackRoad,
                freeDriveCityState = cityStateLabel,
                altitudeMeters = altitudeMeters,
                gpsAccuracyMeters = gpsAccuracyMeters,
                ambientWeather = weather,
                useMetricUnits = currentSettings.useMetricUnits,
                highwayAdvanceMiles = currentSettings.tbtHighwayAdvanceMiles,
                surfaceAdvanceFeet = currentSettings.tbtSurfaceAdvanceFeet,
                evTelemetry = evTelemetry,
                use24HourTime = currentSettings.use24HourTime,
                isSatelliteHalo = isSatelliteHalo
            )
            card.setThinNavCollapsedPillMode(!thinNavEval.renderFullTurnCard)
            card.setQuickRerouteDeltaDisplay(
                label = activeDeltaBadge?.label,
                overrideTextColorArgb = activeDeltaBadge?.overrideTextColorArgb
            )
            card.visibility = View.VISIBLE
            if (!thinNavEval.renderFullTurnCard ||
                effectiveNavState.nextStep == null ||
                screen.secondaryTurnPreviewView?.visibility != View.VISIBLE
            ) {
                screen.secondaryTurnPreviewView?.visibility = View.GONE
                screen.thenTurnPreviewView?.visibility = View.GONE
            }
        }
        if (thinNavEval.state != previousThinNavState) {
            syncDynamicTopClearance()
        }
        scheduleDeferredHudSafeZoneSync()
    }

    internal fun startStartupChipsTimeoutLoop() {
        screen.startupChipsAutoDismissJob?.cancel()
        if (screen.startupDestinationChipsTracker.isLatchedDismissed) return
        val remainingMs = screen.startupDestinationChipsTracker.remainingTimeoutMs()
        if (remainingMs <= 0L) {
            screen.startupDestinationChipsTracker.evaluateSessionEligibility(
                isFreeDriveMode = RadarAppState.activeDestination.value == null &&
                    !screen.isRouteOverviewMode &&
                    screen.completedTripSummary == null,
                currentLat = RadarAppState.currentLocation.value?.latitude,
                currentLng = RadarAppState.currentLocation.value?.longitude
            )
            return
        }
        screen.startupChipsAutoDismissJob = screen.screenScope.launch(Dispatchers.Main.immediate) {
            delay(remainingMs + 50L)
            if (!isActive) return@launch
            screen.startupDestinationChipsTracker.evaluateSessionEligibility(
                isFreeDriveMode = false,
                currentLat = null,
                currentLng = null
            )
            updateTurnManeuverOverlay()
        }
    }

    internal fun stopStartupChipsTimeoutLoop() {
        screen.startupChipsAutoDismissJob?.cancel()
        screen.startupChipsAutoDismissJob = null
    }

    private fun updateStartupDestinationChipsInStack(
        stack: TopLeftCascadingTurnStackView,
        isNight: Boolean,
        isFreeDriveMode: Boolean,
        location: Location?
    ) {
        val eligible = screen.startupDestinationChipsTracker.evaluateSessionEligibility(
            isFreeDriveMode = isFreeDriveMode,
            currentLat = location?.latitude,
            currentLng = location?.longitude
        )
        if (!eligible) {
            stopStartupChipsTimeoutLoop()
            if (stack.isStartupChipsVisible) {
                stack.updateStartupDestinationChips(emptyList(), isNight = isNight)
            }
            return
        }
        val qualifyingChips = StartupDestinationChipSelector.resolveQualifyingChips(
            favorites = RadarAppState.favoriteDestinations.value,
            favoriteEtas = RadarAppState.favoriteEtas.value,
            recentDestinations = RadarAppState.recentDestinations.value,
            currentLat = location?.latitude,
            currentLng = location?.longitude
        )
        stack.updateStartupDestinationChips(qualifyingChips, isNight = isNight)
    }

    internal fun updateDrivingSessionOverlay() {
        val panel = screen.drivingSessionPanelView ?: return
        val currentSettings = RadarAppState.settings.value
        val enabled = currentSettings.showDrivingSessionPanel
        val forceGarageBanner = shouldForceGarageModeBannerInFreeDrive(screen.gpsLossMuteState)
        if (screen.isRouteOverviewMode || (!forceGarageBanner && (screen.completedTripSummary != null || !enabled))) {
            panel.visibility = View.GONE
            scheduleDeferredHudSafeZoneSync()
            return
        }
        val useBannerOnlyCompactSwap = screen.viewportMetrics.useCompactSessionWithAlertHide ||
            (forceGarageBanner && (!enabled || screen.completedTripSummary != null || isSessionSuppressedByAlertCushion()))
        if (panel.isUltraCompactSingleRow != useBannerOnlyCompactSwap) {
            panel.setUltraCompactSingleRowMode(useBannerOnlyCompactSwap)
        }
        panel.setSatelliteHaloEnabled(currentSettings.mapViewTheme == MapViewTheme.SATELLITE)
        val rawRoad = screen.currentRoadName ?: screen.navStepPreview?.roadName
        val hasLiveWazeThreat = screen.activeThreatUiState.rankedThreats.any {
            !it.isRadar && !it.isHotspot && it.category != ActiveThreatCategory.HOTSPOT
        } || (screen.activeTopRightBanner?.let { !it.isRadar && it.isSabreAlert } == true)
        panel.updateSession(
            trip = screen.activeTripTelemetry,
            isNight = resolveOverlayIsNight(),
            drivingMode = screen.drivingEnvironmentMode,
            isFreeDrive = RadarAppState.activeDestination.value == null,
            freeDriveLocation = screen.freeDriveLocationInfo,
            showAltitudeInStatusPill = currentSettings.showAltitudeInStatusPill,
            bearingDeg = screen.smoothedHeadingDeg?.toDouble(),
            currentRoadName = rawRoad,
            gpsLossMuteState = screen.gpsLossMuteState,
            activeRadarBand = screen.activeRadar?.let { active ->
                resolveBandForFrequencyMhz(
                    active.band,
                    active.frequencyMhz ?: Bogey.normalizeGhzToMhz(active.frequencyGhz)
                )
            },
            driverMode = screen.driverMode,
            standaloneLockoutCue = screen.activeStandaloneLockoutCue,
            isWazeAlertLive = hasLiveWazeThreat
        )
        val targetSessionVis = if (isSessionSuppressedByAlertCushion() && !forceGarageBanner) {
            View.GONE
        } else {
            View.VISIBLE
        }
        if (panel.visibility != targetSessionVis) {
            panel.visibility = targetSessionVis
        }
        updateRightActionRail()
        scheduleDeferredHudSafeZoneSync()
    }

    internal fun isSessionSuppressedByAlertCushion(): Boolean =
        screen.viewportMetrics.useCompactSessionWithAlertHide && screen.isSessionHiddenForAlert

    private fun cancelSessionAlertRestoreCushion(resetHiddenFlag: Boolean = true) {
        screen.sessionAlertRestoreJob?.cancel()
        screen.sessionAlertRestoreJob = null
        if (resetHiddenFlag) {
            screen.isSessionHiddenForAlert = false
        }
    }

    internal fun cancelSecondaryAlertClearBuffers() {
        secondaryBogeyClearBuffer.reset()
        hazardAlertClearBuffer.reset()
    }

    internal fun resolveRightAlertStackTopMarginPx(metrics: AutoViewportMetrics): Int {
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val resolvedTopMarginPx = resolveTopHudTopMarginPx(metrics, playCompliant)
        if ((!playCompliant && metrics.useCompactLeftTuckedSession) || isSessionSuppressedByAlertCushion()) {
            return resolvedTopMarginPx
        }
        return computeDynamicTopClearancePx(
            metrics = metrics,
            baselineTopPx = metrics.rightRailTopOffsetPx,
            forRightRailOnly = true
        )
    }

    internal fun syncSessionVisibilityForActiveAlert(isRadarOrLaserAlertVisible: Boolean) {
        val metrics = screen.viewportMetrics
        val forceGarageBanner = shouldForceGarageModeBannerInFreeDrive(screen.gpsLossMuteState)
        if (!metrics.useCompactSessionWithAlertHide) {
            if (screen.isSessionHiddenForAlert || screen.sessionAlertRestoreJob != null) {
                cancelSessionAlertRestoreCushion(resetHiddenFlag = true)
                val shouldShowSession = !screen.isRouteOverviewMode && (
                    forceGarageBanner || (
                        screen.completedTripSummary == null &&
                            RadarAppState.settings.value.showDrivingSessionPanel
                        )
                    )
                screen.drivingSessionPanelView?.let { panel ->
                    val nextVis = if (shouldShowSession) View.VISIBLE else View.GONE
                    if (panel.visibility != nextVis) {
                        panel.visibility = nextVis
                    }
                }
            }
            return
        }

        val sessionPanel = screen.drivingSessionPanelView
        if (isRadarOrLaserAlertVisible) {
            cancelSessionAlertRestoreCushion(resetHiddenFlag = false)
            screen.isSessionHiddenForAlert = true
            if (forceGarageBanner && !screen.isRouteOverviewMode) {
                updateDrivingSessionOverlay()
            } else if (sessionPanel != null && sessionPanel.visibility != View.GONE) {
                sessionPanel.visibility = View.GONE
            }
            return
        }

        if (screen.isSessionHiddenForAlert && screen.sessionAlertRestoreJob == null) {
            if (forceGarageBanner && !screen.isRouteOverviewMode) {
                updateDrivingSessionOverlay()
            } else if (sessionPanel != null && sessionPanel.visibility != View.GONE) {
                sessionPanel.visibility = View.GONE
            }
            screen.sessionAlertRestoreJob = screen.screenScope.launch(Dispatchers.Main.immediate) {
                delay(SESSION_ALERT_HIDE_CUSHION_MS)
                screen.sessionAlertRestoreJob = null
                screen.isSessionHiddenForAlert = false
                if (!screen.isRouteOverviewMode && (
                        shouldForceGarageModeBannerInFreeDrive(screen.gpsLossMuteState) || (
                            screen.completedTripSummary == null &&
                                RadarAppState.settings.value.showDrivingSessionPanel
                            )
                        )
                ) {
                    updateDrivingSessionOverlay()
                }
                syncDynamicTopClearance()
                scheduleDeferredHudSafeZoneSync()
            }
        }
    }

    internal fun updateTopRightAlertOverlay(syncBottomTicker: Boolean = true) {
        val radarCard = screen.topRightAlertView
        val wazeCard = screen.topLeftWazeHazardView
        val rightWazeCard = screen.playCompliantWazeAlertView
        val hotspotCard = screen.hotspotCountdownAlertView
        val stack = screen.topLeftTurnStackView
        val wasHotspotActive = isTopHotspotBannerActive()
        val prevWazeKeys = screen.activeTopLeftWazeKeys

        if (screen.completedTripSummary != null || screen.isRouteOverviewMode) {
            cancelSessionAlertRestoreCushion(resetHiddenFlag = true)
            cancelSecondaryAlertClearBuffers()
            boundWazeBannerTarget = null
            screen.activeTopLeftWazeKeys = emptySet()
            stack?.setHazardAlertVisible(false)
            wazeCard?.visibility = View.GONE
            rightWazeCard?.visibility = View.GONE
            radarCard?.visibility = View.GONE
            hotspotCard?.visibility = View.GONE
            if (syncBottomTicker && (wasHotspotActive || prevWazeKeys.isNotEmpty())) {
                updateHudOverlay()
            }
            scheduleDeferredHudSafeZoneSync()
            return
        }

        val isNight = resolveOverlayIsNight()
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val isMoving = !screen.viewportMetrics.isStationarySpeedMph(
            screen.surfaceController.resolveLiveVehicleSpeedMph(RadarAppState.currentLocation.value)
        )
        radarCard?.setStaticHighContrastMode(playCompliant && isMoving)
        hotspotCard?.setStaticHighContrastMode(playCompliant && isMoving)

        val settingsSnapshot = RadarAppState.settings.value
        val activeCameraAlert = RadarAppState.activeCameraAlert.value
        val isCorroboratedRlcPillActive = RadarAppState.corroboratedRlcPillActive.value

        val baseCrowdThreats = screen.activeThreatUiState.rankedThreats.filter { threat ->
            if (threat.isRadar || threat.isHotspot || threat.category == ActiveThreatCategory.HOTSPOT) {
                return@filter false
            }
            val matchedRoad = resolveRoadAlertForId(threat.id)
            if (isThreatSuppressedByLiveMrcdCameraDedup(threat, matchedRoad, activeCameraAlert)) {
                return@filter false
            }
            if (matchedRoad != null) {
                !RadarAppState.isSabreAlertDismissed(matchedRoad)
            } else {
                !RadarAppState.isSabreAlertDismissed(alertId = threat.id, type = threat.sabreAlertType)
            }
        }
        val staticCameraDismissed = activeCameraAlert != null &&
            RadarAppState.isSabreAlertDismissed(
                alertId = activeCameraAlert.camera.id,
                type = SabreAlertType.CAMERA
            )
        val staticCameraThreat: ActiveThreatItem? = if (
            activeCameraAlert != null &&
            shouldRenderStaticCameraBanner(
                activeCameraAlert = activeCameraAlert,
                settings = settingsSnapshot,
                isDismissed = staticCameraDismissed
            )
        ) {
            val cam = activeCameraAlert.camera
            val alreadyRepresentedInCrowd = baseCrowdThreats.any { threat ->
                if (threat.id == cam.id || "sabre_${threat.id}" == cam.id) {
                    true
                } else if (threat.sabreAlertType == SabreAlertType.CAMERA) {
                    val matchedRoad = resolveRoadAlertForId(threat.id)
                    matchedRoad != null &&
                        matchedRoad.lat.isFinite() &&
                        matchedRoad.lng.isFinite() &&
                        cam.lat.isFinite() &&
                        cam.lng.isFinite() &&
                        AheadFilter.haversineMeters(
                            LatLngPoint(matchedRoad.lat, matchedRoad.lng),
                            LatLngPoint(cam.lat, cam.lng)
                        ) <= STATIC_CAMERA_BANNER_DEDUP_RADIUS_METERS
                } else {
                    false
                }
            }
            if (alreadyRepresentedInCrowd) {
                null
            } else {
                buildStaticCameraThreatItem(
                    cameraAlert = activeCameraAlert,
                    speedMph = screen.speedMph,
                    speedLimitMph = screen.speedLimitMph,
                    settings = settingsSnapshot
                )
            }
        } else {
            null
        }
        val crowdThreats: List<ActiveThreatItem> = if (staticCameraThreat == null) {
            baseCrowdThreats
        } else if (baseCrowdThreats.isEmpty()) {
            listOf(staticCameraThreat)
        } else {
            (baseCrowdThreats + staticCameraThreat).sortedWith(
                compareByDescending<ActiveThreatItem> { it.category.priorityRank }
                    .thenBy { it.distanceMeters ?: Double.MAX_VALUE }
            )
        }
        val topCrowd = crowdThreats.firstOrNull()
        val fallbackBanner = screen.activeTopRightBanner?.takeIf { banner ->
            if (banner.isRadar) return@takeIf false
            val matchedRoad = resolveRoadAlertForId(banner.id)
            if (isBannerSuppressedByLiveMrcdCameraDedup(banner, matchedRoad, activeCameraAlert)) {
                return@takeIf false
            }
            if (!banner.isSabreAlert) return@takeIf false
            if (matchedRoad != null) {
                !RadarAppState.isSabreAlertDismissed(matchedRoad)
            } else {
                !RadarAppState.isSabreAlertDismissed(alertId = banner.id, type = banner.sabreAlertType)
            }
        }
        val liveHazardAlert: BufferedHazardAlert? = when {
            topCrowd != null -> BufferedHazardAlert(
                alertId = topCrowd.id,
                crowdThreat = topCrowd,
                additionalCrowdCount = (crowdThreats.size - 1).coerceAtLeast(0),
                sabreAlertType = topCrowd.sabreAlertType
            )
            fallbackBanner != null -> BufferedHazardAlert(
                alertId = fallbackBanner.id,
                fallbackBanner = fallbackBanner,
                sabreAlertType = fallbackBanner.sabreAlertType
            )
            else -> null
        }
        val previousHazard = hazardAlertClearBuffer.currentBufferedItem ?: hazardAlertClearBuffer.lastLiveItemSnapshot
        val previousHazardDismissed = previousHazard != null && run {
            val matchedRoad = resolveRoadAlertForId(previousHazard.alertId)
            if (matchedRoad != null) {
                RadarAppState.isSabreAlertDismissed(matchedRoad)
            } else {
                RadarAppState.isSabreAlertDismissed(
                    alertId = previousHazard.alertId,
                    type = previousHazard.sabreAlertType
                )
            }
        }
        val previousHazardSuppressedOrClearedCamera = previousHazard != null && run {
            val prevRoad = resolveRoadAlertForId(previousHazard.alertId)
            val suppressedByMrcd = (previousHazard.crowdThreat != null &&
                isThreatSuppressedByLiveMrcdCameraDedup(previousHazard.crowdThreat, prevRoad, activeCameraAlert)) ||
                (previousHazard.fallbackBanner != null &&
                    isBannerSuppressedByLiveMrcdCameraDedup(previousHazard.fallbackBanner, prevRoad, activeCameraAlert)) ||
                (shouldSuppressStaticCameraBannerForLiveMrcdRf(activeCameraAlert) &&
                    (previousHazard.alertId == activeCameraAlert?.camera?.id ||
                        "sabre_${previousHazard.alertId}" == activeCameraAlert?.camera?.id))
            val clearedSyntheticStaticCamera = isStaticCameraBadgeLabel(previousHazard.crowdThreat?.badgeLabel) &&
                activeCameraAlert == null &&
                prevRoad == null
            suppressedByMrcd || clearedSyntheticStaticCamera
        }
        val effectiveHazardAlert = hazardAlertClearBuffer.resolve(
            liveItem = liveHazardAlert,
            allowBuffer = liveHazardAlert != null ||
                (!previousHazardDismissed && !previousHazardSuppressedOrClearedCamera)
        )
        val effectiveTopCrowd = effectiveHazardAlert?.crowdThreat
        val effectiveCrowdExtraCount = effectiveHazardAlert?.additionalCrowdCount ?: 0
        val effectiveFallbackBanner = effectiveHazardAlert?.fallbackBanner

        if (!playCompliant) {
            rightWazeCard?.visibility = View.GONE
            // 1. Top-Left Waze / TomTom / Static Camera Hazard Slot (strictly below THEN — single home in custom mode)
            if (effectiveTopCrowd != null && wazeCard != null) {
                val cleanedSubtitle = com.example.state.ActiveThreatResolver.sanitizeWazeAlertDescriptorSubtitle(
                    rawText = effectiveTopCrowd.contextSubtitle,
                    primaryHeaderOrLabel = effectiveTopCrowd.primaryHeader
                )
                val syncedCrowd = effectiveTopCrowd.copy(
                    contextSubtitle = cleanedSubtitle,
                    mutedRemainingSeconds = 0,
                    isSilent = effectiveTopCrowd.isSilent
                )
                wazeCard.updateWazeThreat(
                    threat = syncedCrowd,
                    additionalCrowdCount = effectiveCrowdExtraCount,
                    isNight = isNight,
                    driverMode = screen.driverMode
                )
                stack?.setHazardAlertVisible(true)
                val matchedRoadAlert = resolveRoadAlertForId(syncedCrowd.id)
                val matchedIncident = screen.trafficIncidents.firstOrNull { it.id == syncedCrowd.id }
                val matchedStaticCam = activeCameraAlert?.camera?.takeIf { it.id == syncedCrowd.id }
                val resolvedLat = matchedRoadAlert?.lat ?: matchedIncident?.lat ?: matchedStaticCam?.lat
                val resolvedLng = matchedRoadAlert?.lng ?: matchedIncident?.lng ?: matchedStaticCam?.lng
                boundWazeBannerTarget = BoundWazeBannerTarget(
                    alertId = syncedCrowd.id,
                    roadAlert = matchedRoadAlert,
                    alertType = syncedCrowd.sabreAlertType ?: matchedRoadAlert?.type,
                    lat = resolvedLat,
                    lng = resolvedLng
                )
                screen.activeTopLeftWazeKeys = computeWazeCompositeKeys(
                    alertId = syncedCrowd.id,
                    alertType = syncedCrowd.sabreAlertType,
                    lat = resolvedLat,
                    lng = resolvedLng
                )
            } else if (effectiveFallbackBanner != null && wazeCard != null) {
                val sanitizedBanner = effectiveFallbackBanner.copy(
                    subtitle = com.example.state.ActiveThreatResolver.sanitizeWazeAlertDescriptorSubtitle(
                        rawText = effectiveFallbackBanner.subtitle,
                        primaryHeaderOrLabel = effectiveFallbackBanner.title
                    )
                )
                wazeCard.updateBanner(
                    banner = sanitizedBanner,
                    isNight = isNight,
                    mutedRemainingSeconds = 0,
                    driverMode = screen.driverMode
                )
                stack?.setHazardAlertVisible(true)
                val matchedRoadAlert = resolveRoadAlertForId(effectiveFallbackBanner.id)
                boundWazeBannerTarget = BoundWazeBannerTarget(
                    alertId = effectiveFallbackBanner.id,
                    roadAlert = matchedRoadAlert,
                    alertType = effectiveFallbackBanner.sabreAlertType ?: matchedRoadAlert?.type,
                    lat = matchedRoadAlert?.lat,
                    lng = matchedRoadAlert?.lng
                )
                screen.activeTopLeftWazeKeys = computeWazeCompositeKeys(
                    alertId = effectiveFallbackBanner.id,
                    alertType = effectiveFallbackBanner.sabreAlertType,
                    lat = matchedRoadAlert?.lat,
                    lng = matchedRoadAlert?.lng
                )
            } else {
                boundWazeBannerTarget = null
                screen.activeTopLeftWazeKeys = emptySet()
                stack?.setHazardAlertVisible(false)
                wazeCard?.visibility = View.GONE
            }
        } else {
            // Play-Compliant mode: custom top-left stack is hidden; do NOT draw Waze on the left side under RoutingInfo.
            stack?.setHazardAlertVisible(false)
            wazeCard?.visibility = View.GONE
        }

        // 2. Right-Side Multi-Bogey Radar Alert Card (strictly GONE when disconnected or 0 bogeys)
        val isDetectorConnected = screen.unidenState is UnidenConnectionState.Connected
        val cleanTrackedBogeys = screen.activeTrackedBogeys.filterNot { it.isJunked }
        val cleanActiveRadar = screen.activeRadar?.takeIf { !it.isJunked }
        val cleanNormalizedBogeys = screen.activeNormalizedBogeys.filterNot { it.isJunked }
        val rawLiveBogeys: List<TrackedBogey> = when {
            !isDetectorConnected -> emptyList()
            cleanTrackedBogeys.isNotEmpty() -> cleanTrackedBogeys
            cleanActiveRadar != null -> {
                val r = cleanActiveRadar
                val rFreqMhz = r.frequencyMhz ?: Bogey.normalizeGhzToMhz(r.frequencyGhz)
                val rBand = resolveBandForFrequencyMhz(r.band, rFreqMhz)
                val matchedNorm = cleanNormalizedBogeys.firstOrNull { norm ->
                    val normFreqMhz = norm.frequencyMhz ?: Bogey.normalizeGhzToMhz(norm.frequencyGhz)
                    val normBand = resolveBandForFrequencyMhz(norm.band, normFreqMhz)
                    normBand == rBand && (
                        norm.id == r.id ||
                            (rFreqMhz != null && normFreqMhz != null && kotlin.math.abs(normFreqMhz - rFreqMhz) <= 10)
                        )
                }
                listOf(
                    TrackedBogey(
                        key = r.id,
                        alertId = r.id,
                        band = rBand,
                        frequencyGhz = r.frequencyGhz,
                        direction = r.direction,
                        signalBars = r.signalBars.coerceAtLeast(1),
                        maxBars = r.maxBars.coerceAtLeast(1),
                        status = if (r.isMuted) BogeyTelemetryStatus.LOCKED_OUT else BogeyTelemetryStatus.LIVE_THREAT,
                        isInstantOn = r.isInstantOnHit,
                        isCorrelatedThreat = r.isCorrelatedThreat,
                        isPriority = matchedNorm?.isPriority ?: true
                    )
                )
            }
            else -> emptyList()
        }
        val sortedLiveBogeys = if (isDetectorConnected && rawLiveBogeys.isNotEmpty()) {
            RadarBandMeterRenderer.sortBogeysByPriority(rawLiveBogeys)
        } else {
            emptyList()
        }
        val livePrimaryBogey = sortedLiveBogeys.firstOrNull()
        val liveSecondaryBogeys = if (sortedLiveBogeys.size > 1) sortedLiveBogeys.drop(1) else emptyList()
        val effectiveSecondaryBogeys = secondaryBogeyClearBuffer.resolve(
            liveItem = liveSecondaryBogeys.takeIf { it.isNotEmpty() },
            allowBuffer = isDetectorConnected && livePrimaryBogey != null
        ).orEmpty().let { secondaries ->
            if (livePrimaryBogey != null) {
                secondaries.filterNot { sec ->
                    sec.key == livePrimaryBogey.key ||
                        (sec.alertId.isNotBlank() && sec.alertId == livePrimaryBogey.alertId)
                }
            } else {
                emptyList()
            }
        }
        val liveBogeys: List<TrackedBogey> = if (livePrimaryBogey != null) {
            if (effectiveSecondaryBogeys.isEmpty()) {
                listOf(livePrimaryBogey)
            } else {
                ArrayList<TrackedBogey>(1 + effectiveSecondaryBogeys.size).apply {
                    add(livePrimaryBogey)
                    addAll(effectiveSecondaryBogeys)
                }
            }
        } else {
            emptyList()
        }
        val primaryBogey = livePrimaryBogey ?: liveBogeys.firstOrNull()
        val primaryRadarId = cleanActiveRadar?.id ?: primaryBogey?.alertId.orEmpty()
        val radarMutedSec = maxOf(
            if (primaryRadarId.isNotEmpty()) RadarAppState.remainingAlertMuteSeconds(primaryRadarId) else 0,
            maxOf(
                RadarAppState.remainingInstantMuteSeconds(),
                RadarAppState.remainingManualMuteSeconds()
            )
        )
        val isGpsLossMuteActive = screen.gpsLossMuteState.isMutedForGpsLoss ||
            RadarAppState.isGpsLossRadarMuteActive()
        val threatUi = screen.activeThreatUiState
        val primaryRadarThreat = threatUi.primaryThreat?.takeIf { it.isRadar }
            ?: threatUi.rankedThreats.firstOrNull { it.isRadar }
        val structuredMuteReason = threatUi.primaryRadarMuteReason ?: primaryRadarThreat?.muteReason
        val structuredMuteLabel = threatUi.primaryRadarMuteLabel?.takeIf { it.isNotBlank() }
            ?: primaryRadarThreat?.muteReasonLabel?.takeIf { it.isNotBlank() }
            ?: structuredMuteReason?.shortTag
        val activeSuppressionReason = RadarAppState.activeAlertSuppressionReason.value?.takeIf { it.isNotBlank() }
        val primaryDetailMuteReason = primaryBogey?.detailLabel?.takeIf {
            TopRightAlertHudView.hasExplicitMuteReasonKeyword(it)
        }
        val resolvedMuteReason: String? = when {
            isGpsLossMuteActive -> "GPS LOSS"
            !structuredMuteLabel.isNullOrBlank() -> structuredMuteLabel
            !activeSuppressionReason.isNullOrBlank() -> activeSuppressionReason
            !primaryDetailMuteReason.isNullOrBlank() -> primaryDetailMuteReason
            primaryBogey?.status == BogeyTelemetryStatus.LOCKED_OUT -> "LOCKOUT"
            else -> null
        }
        val effectiveIsMuted = RadarAppState.r8Muted.value ||
            radarMutedSec > 0 ||
            threatUi.isPrimaryRadarMuted ||
            structuredMuteReason != null ||
            primaryRadarThreat?.isMuted == true ||
            cleanActiveRadar?.isMuted == true ||
            primaryBogey?.status == BogeyTelemetryStatus.LOCKED_OUT ||
            isGpsLossMuteActive ||
            !resolvedMuteReason.isNullOrBlank()
        screen.riskCircleBadgeView?.updateMuted(isMuted = resolveRiskBadgeMutedState())
        val metrics = screen.viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val willPromoteToTopRightSlot = shouldPromoteRightAlertToTopSlot(
            useCompactSessionWithAlertHide = metrics.useCompactSessionWithAlertHide,
            useCompactLeftTuckedSession = metrics.useCompactLeftTuckedSession,
            playCompliantModeEnabled = playCompliant,
            hasLiveBogeys = liveBogeys.isNotEmpty(),
            isSessionHiddenForAlert = screen.isSessionHiddenForAlert
        )
        val rawRadarStackTop = if (willPromoteToTopRightSlot) {
            resolveTopHudTopMarginPx(metrics, playCompliant)
        } else {
            resolveRightAlertStackTopMarginPx(metrics)
        }
        val alertContainerWidthPx = screen.persistentHudLayer?.width?.takeIf { it > 0 }
            ?: metrics.surfaceWidthPx
        val alertContainerHeightPx = screen.persistentHudLayer?.height?.takeIf { it > 0 }
            ?: metrics.surfaceHeightPx
        val curAlertStackLp = screen.rightAlertStackContainer?.layoutParams as? FrameLayout.LayoutParams
        val radarStackTop = computeClampedRightAlertStackMarginsPx(
            containerWidthPx = alertContainerWidthPx,
            containerHeightPx = alertContainerHeightPx,
            cardWidthPx = curAlertStackLp?.width?.takeIf { it > 0 } ?: metrics.rightAlertMaxWidthPx,
            baseLeftMarginPx = metrics.topContainerLeftMarginPx,
            baseTopMarginPx = rawRadarStackTop,
            baseRightMarginPx = curAlertStackLp?.rightMargin ?: metrics.rightAlertRightMarginPx,
            offsetXPx = metrics.dialogOffsetXPx,
            offsetYPx = metrics.dialogOffsetYPx,
            density = metrics.surfaceDensity,
            isCompactLowDpi = metrics.isCompactLowDpi,
            visibleBoundsPx = resolveVisibleBoundsPx(metrics)
        ).topMarginPx
        val bottomPodTop = screen.hudContainer?.let { pod ->
            val podLoc = IntArray(2)
            pod.getLocationInWindow(podLoc)
            podLoc[1].takeIf { it > 0 } ?: (screen.bottomHudBarRow?.top?.takeIf { it > 0 })
        } ?: if (screen.surfaceHeight > 0) {
            val estPodDp = if (metrics.isCompactLowDpi) {
                HudSpeedRadarGaugeView.COMPACT_POD_ESTIMATED_HEIGHT_DP
            } else {
                HudSpeedRadarGaugeView.POD_ESTIMATED_HEIGHT_DP
            }
            screen.surfaceHeight - metrics.bottomSafeMarginPx - (estPodDp * density).roundToInt()
        } else {
            0
        }
        val horizontalRailTopPx = if (
            !playCompliant &&
            metrics.isHorizontalRightRail &&
            (!metrics.useRightWingOverhang || wingFallbackToSafeBoxActive)
        ) {
            val rail = screen.rightActionRailView
            val measuredRailTop = if (
                rail != null &&
                rail.visibility == View.VISIBLE &&
                !rail.isLayoutRequested &&
                rail.isHorizontalMode &&
                rail.top > 0
            ) {
                rail.top
            } else {
                null
            }
            measuredRailTop ?: computeRightActionRailTopMarginPx(metrics)
        } else {
            Int.MAX_VALUE
        }
        val rightColumnBottomCeilingPx = resolveRightColumnBottomCeilingPx(
            bottomPodTopPx = bottomPodTop,
            horizontalRailTopPx = horizontalRailTopPx,
            isHorizontalRightRail = metrics.isHorizontalRightRail,
            useRightWingOverhang = metrics.useRightWingOverhang,
            wingFallbackToSafeBoxActive = wingFallbackToSafeBoxActive,
            playCompliantModeEnabled = playCompliant
        )
        val availForRadarPx = resolveRightAlertAvailableHeightPx(
            radarStackTopPx = radarStackTop,
            bottomPodTopPx = bottomPodTop,
            horizontalRailTopPx = horizontalRailTopPx,
            isHorizontalRightRail = metrics.isHorizontalRightRail,
            useRightWingOverhang = metrics.useRightWingOverhang,
            wingFallbackToSafeBoxActive = wingFallbackToSafeBoxActive,
            playCompliantModeEnabled = playCompliant,
            density = density
        )
        val laserNormalizedBogey = cleanNormalizedBogeys.firstOrNull { norm ->
            val normFreqMhz = norm.frequencyMhz ?: Bogey.normalizeGhzToMhz(norm.frequencyGhz)
            resolveBandForFrequencyMhz(norm.band, normFreqMhz) == RadarBand.LASER
        } ?: cleanNormalizedBogeys.firstOrNull { norm ->
            norm.laserJammerConnected ||
                norm.laserJammerState != LaserJammerState.NONE ||
                !norm.laserGunName.isNullOrBlank() ||
                norm.laserGunIdCode != null
        }
        val appJammerState = RadarAppState.laserJammerState.value
        val alertJammerState = cleanActiveRadar?.laserJammerState ?: LaserJammerState.NONE
        val bogeyJammerState = laserNormalizedBogey?.laserJammerState ?: LaserJammerState.NONE
        val resolvedJammerState = when {
            appJammerState != LaserJammerState.NONE -> appJammerState
            alertJammerState != LaserJammerState.NONE -> alertJammerState
            else -> bogeyJammerState
        }
        val resolvedJammerConnected = cleanActiveRadar?.laserJammerConnected == true ||
            laserNormalizedBogey?.laserJammerConnected == true ||
            resolvedJammerState != LaserJammerState.NONE
        val resolvedLaserGunIdCode = cleanActiveRadar?.laserGunIdCode ?: laserNormalizedBogey?.laserGunIdCode
        val resolvedLaserGunName = cleanActiveRadar?.laserGunName?.takeIf { it.isNotBlank() }
            ?: laserNormalizedBogey?.laserGunName?.takeIf { it.isNotBlank() }
        val liveCapabilities = screen.activeDetectorCapabilities
        val isUnidenDetector = TopRightAlertHudView.isUnidenDetectorCapabilities(liveCapabilities)
        val hasLaserBogey = liveBogeys.any { it.band == RadarBand.LASER } || laserNormalizedBogey != null
        val jammerRowExtraPx = if (
            (resolvedJammerConnected && resolvedJammerState == LaserJammerState.JAMMING) ||
            hasLaserBogey
        ) {
            val netExtraDp = if (isUnidenDetector && primaryBogey?.band == RadarBand.LASER) 14f else 24f
            (netExtraDp * density).roundToInt()
        } else {
            0
        }
        val effectiveAvailForRadarPx = if (availForRadarPx == Int.MAX_VALUE) {
            Int.MAX_VALUE
        } else {
            (availForRadarPx - jammerRowExtraPx).coerceAtLeast(0)
        }
        val allowedSecondaryRows = when {
            effectiveAvailForRadarPx < (82f * density).roundToInt() -> 0
            effectiveAvailForRadarPx < (104f * density).roundToInt() -> 1
            else -> TopRightAlertHudView.MAX_SECONDARY_BOGEY_ROWS
        }
        radarCard?.applyCapabilities(liveCapabilities)
        radarCard?.updateRadarBogeys(
            isDetectorConnected = isDetectorConnected,
            activeBogeys = liveBogeys,
            isNight = isNight,
            supportsArrows = liveCapabilities.supportsArrows,
            detectorShortName = liveCapabilities.shortName,
            isMuted = effectiveIsMuted,
            mutedRemainingSeconds = radarMutedSec,
            muteReason = resolvedMuteReason,
            isGhostTail = screen.activeRadar?.isGhostTail == true,
            ghostRemainingSec = screen.activeRadar?.ghostTailRemainingSec ?: 0,
            driverMode = screen.driverMode,
            maxSecondaryRows = allowedSecondaryRows,
            capabilities = liveCapabilities,
            normalizedBogeys = screen.activeNormalizedBogeys,
            laserJammerConnected = resolvedJammerConnected,
            laserJammerState = resolvedJammerState,
            laserGunIdCode = resolvedLaserGunIdCode,
            laserGunName = resolvedLaserGunName,
            corroboratedRlcPillActive = isCorroboratedRlcPillActive
        )
        syncSessionVisibilityForActiveAlert(
            isRadarOrLaserAlertVisible = radarCard?.visibility == View.VISIBLE
        )

        if (playCompliant) {
            // Single top-right priority alert slot directly beneath SESSION inside visibleArea:
            // Strict priority: Active Radar > Live Waze Police/Hazard/Static Camera > Historical Hotspot
            val radarVisible = radarCard?.visibility == View.VISIBLE
            if (radarVisible) {
                boundWazeBannerTarget = null
                rightWazeCard?.visibility = View.GONE
                hotspotCard?.visibility = View.GONE
                screen.activeTopLeftWazeKeys = emptySet()
            } else if (effectiveTopCrowd != null && rightWazeCard != null) {
                val cleanedSubtitle = com.example.state.ActiveThreatResolver.sanitizeWazeAlertDescriptorSubtitle(
                    rawText = effectiveTopCrowd.contextSubtitle,
                    primaryHeaderOrLabel = effectiveTopCrowd.primaryHeader
                )
                val syncedCrowd = effectiveTopCrowd.copy(
                    contextSubtitle = cleanedSubtitle,
                    mutedRemainingSeconds = 0,
                    isSilent = effectiveTopCrowd.isSilent
                )
                rightWazeCard.updateWazeThreat(
                    threat = syncedCrowd,
                    additionalCrowdCount = effectiveCrowdExtraCount,
                    isNight = isNight,
                    driverMode = screen.driverMode
                )
                rightWazeCard.visibility = View.VISIBLE
                hotspotCard?.visibility = View.GONE
                val matchedRoadAlert = resolveRoadAlertForId(syncedCrowd.id)
                val matchedIncident = screen.trafficIncidents.firstOrNull { it.id == syncedCrowd.id }
                val matchedStaticCam = activeCameraAlert?.camera?.takeIf { it.id == syncedCrowd.id }
                val resolvedLat = matchedRoadAlert?.lat ?: matchedIncident?.lat ?: matchedStaticCam?.lat
                val resolvedLng = matchedRoadAlert?.lng ?: matchedIncident?.lng ?: matchedStaticCam?.lng
                boundWazeBannerTarget = BoundWazeBannerTarget(
                    alertId = syncedCrowd.id,
                    roadAlert = matchedRoadAlert,
                    alertType = syncedCrowd.sabreAlertType ?: matchedRoadAlert?.type,
                    lat = resolvedLat,
                    lng = resolvedLng
                )
                screen.activeTopLeftWazeKeys = computeWazeCompositeKeys(
                    alertId = syncedCrowd.id,
                    alertType = syncedCrowd.sabreAlertType,
                    lat = resolvedLat,
                    lng = resolvedLng
                )
            } else if (effectiveFallbackBanner != null && rightWazeCard != null) {
                val sanitizedBanner = effectiveFallbackBanner.copy(
                    subtitle = com.example.state.ActiveThreatResolver.sanitizeWazeAlertDescriptorSubtitle(
                        rawText = effectiveFallbackBanner.subtitle,
                        primaryHeaderOrLabel = effectiveFallbackBanner.title
                    )
                )
                rightWazeCard.updateBanner(
                    banner = sanitizedBanner,
                    isNight = isNight,
                    mutedRemainingSeconds = 0,
                    driverMode = screen.driverMode
                )
                rightWazeCard.visibility = View.VISIBLE
                hotspotCard?.visibility = View.GONE
                val matchedRoadAlert = resolveRoadAlertForId(effectiveFallbackBanner.id)
                boundWazeBannerTarget = BoundWazeBannerTarget(
                    alertId = effectiveFallbackBanner.id,
                    roadAlert = matchedRoadAlert,
                    alertType = effectiveFallbackBanner.sabreAlertType ?: matchedRoadAlert?.type,
                    lat = matchedRoadAlert?.lat,
                    lng = matchedRoadAlert?.lng
                )
                screen.activeTopLeftWazeKeys = computeWazeCompositeKeys(
                    alertId = effectiveFallbackBanner.id,
                    alertType = effectiveFallbackBanner.sabreAlertType,
                    lat = matchedRoadAlert?.lat,
                    lng = matchedRoadAlert?.lng
                )
            } else {
                boundWazeBannerTarget = null
                rightWazeCard?.visibility = View.GONE
                screen.activeTopLeftWazeKeys = emptySet()
                val hotspot = screen.activeHotspotAlert
                if (hotspotCard != null && hotspot != null) {
                    val placement = HotspotCountdownAlertView.resolveRightSidePlacement(
                        hasActiveHotspot = true,
                        radarCardVisible = false,
                        radarCardBottomPx = 0,
                        bottomPodTopPx = bottomPodTop,
                        density = density,
                        sessionBottomPx = radarStackTop
                    )
                    when (placement) {
                        HotspotRightSidePlacement.FULL_BELOW_SESSION -> {
                            (hotspotCard.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                                if (lp.topMargin != 0) {
                                    lp.topMargin = 0
                                    hotspotCard.layoutParams = lp
                                }
                            }
                            hotspotCard.updateAlert(hotspot, isNight = isNight, compactStrip = false)
                            hotspotCard.visibility = View.VISIBLE
                        }
                        HotspotRightSidePlacement.COMPACT_BELOW_RADAR -> {
                            (hotspotCard.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                                if (lp.topMargin != 0) {
                                    lp.topMargin = 0
                                    hotspotCard.layoutParams = lp
                                }
                            }
                            hotspotCard.updateAlert(hotspot, isNight = isNight, compactStrip = true)
                            hotspotCard.visibility = View.VISIBLE
                        }
                        HotspotRightSidePlacement.DEFERRED_HIDDEN -> {
                            hotspotCard.visibility = View.GONE
                        }
                    }
                } else {
                    hotspotCard?.visibility = View.GONE
                }
            }
        } else if (hotspotCard != null) {
            // 3. Right-Side Silent Hotspot Countdown Coordination (custom HUD mode):
            // Strictly mutually exclusive with active TopRightAlertHudView so no red hotspot bar
            // or sliver ever peeks out underneath a live radar bogey card.
            val hotspot = screen.activeHotspotAlert
            val radarVisible = radarCard?.visibility == View.VISIBLE
            if (radarVisible || hotspot == null) {
                hotspotCard.stopFlashing()
                hotspotCard.visibility = View.GONE
            } else {
                val placement = HotspotCountdownAlertView.resolveRightSidePlacement(
                    hasActiveHotspot = true,
                    radarCardVisible = false,
                    radarCardBottomPx = 0,
                    bottomPodTopPx = rightColumnBottomCeilingPx,
                    density = density,
                    sessionBottomPx = radarStackTop
                )
                when (placement) {
                    HotspotRightSidePlacement.FULL_BELOW_SESSION -> {
                        (hotspotCard.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                            if (lp.topMargin != 0) {
                                lp.topMargin = 0
                                hotspotCard.layoutParams = lp
                            }
                        }
                        hotspotCard.updateAlert(hotspot, isNight = isNight, compactStrip = false)
                        hotspotCard.visibility = View.VISIBLE
                    }
                    HotspotRightSidePlacement.COMPACT_BELOW_RADAR -> {
                        (hotspotCard.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                            if (lp.topMargin != 0) {
                                lp.topMargin = 0
                                hotspotCard.layoutParams = lp
                            }
                        }
                        hotspotCard.updateAlert(hotspot, isNight = isNight, compactStrip = true)
                        hotspotCard.visibility = View.VISIBLE
                    }
                    HotspotRightSidePlacement.DEFERRED_HIDDEN -> {
                        hotspotCard.stopFlashing()
                        hotspotCard.visibility = View.GONE
                    }
                }
            }
        }

        if (!playCompliant &&
            screen.completedTripSummary == null &&
            !screen.isRouteOverviewMode &&
            (settingsSnapshot.thinNavEnabled || thinNavMemory.lastState != ThinNavHudState.OFF_FULL_CARD)
        ) {
            val currentHighPriorityAlert = ThinNavStateMachine.isHighPriorityAlertActive(
                hasActiveHighPriorityRfAlert = computeCurrentThinNavHighPriorityRfAlert(settingsSnapshot),
                corroboratedRlcPillActive = isCorroboratedRlcPillActive,
                activeCameraAlert = activeCameraAlert,
                trafficCamerasEnabled = settingsSnapshot.speedCameraAlertsEnabled ||
                    settingsSnapshot.redLightCameraAlertsEnabled,
                staticCameraDismissed = staticCameraDismissed,
                speedCameraAlertsEnabled = settingsSnapshot.speedCameraAlertsEnabled,
                redLightCameraAlertsEnabled = settingsSnapshot.redLightCameraAlertsEnabled,
                hasHighPriorityCrowdAlert = computeCurrentThinNavHighPriorityCrowdAlert(activeCameraAlert)
            )
            val wasPausedForAlert = thinNavMemory.lastState == ThinNavHudState.PAUSED_HIGH_PRIORITY_ALERT
            if (currentHighPriorityAlert != wasPausedForAlert) {
                updateTurnManeuverOverlay()
            }
        }
        syncDynamicTopClearance()
        scheduleDeferredHudSafeZoneSync()
        if (prevWazeKeys != screen.activeTopLeftWazeKeys) {
            updateDrivingSessionOverlay()
        }
        if (syncBottomTicker &&
            (wasHotspotActive != isTopHotspotBannerActive() || prevWazeKeys != screen.activeTopLeftWazeKeys)
        ) {
            updateHudOverlay()
        }
    }

    internal fun showTopRightAlertBanner(threat: ThreatBanner) {
        if (threat.isSabreAlert &&
            RadarAppState.isSabreAlertDismissed(alertId = threat.id, type = threat.sabreAlertType)
        ) {
            return
        }
        if (!threat.isRadar &&
            isBannerSuppressedByLiveMrcdCameraDedup(
                banner = threat,
                matchedRoadAlert = resolveRoadAlertForId(threat.id),
                activeCameraAlert = RadarAppState.activeCameraAlert.value
            )
        ) {
            updateTopRightAlertOverlay()
            return
        }
        screen.activeTopRightBanner = threat
        updateTopRightAlertOverlay()
        screen.alertAutoHideJob?.cancel()
        if (threat.isSabreAlert || threat.isGhostTail) {
            screen.alertAutoHideJob = null
            return
        }
        screen.alertAutoHideJob = screen.screenScope.launch {
            delay(8_000L)
            if (screen.activeTopRightBanner?.id == threat.id) {
                if (!threat.isRadar || screen.activeRadar == null) {
                    val queuedSabre = screen.activePersistentSabreBanner
                    if (queuedSabre != null) {
                        showTopRightAlertBanner(queuedSabre)
                    } else {
                        clearTopRightAlertBanner()
                    }
                }
            }
        }
    }

    internal fun clearTopRightAlertBanner() {
        val wasSabreBanner = screen.activeTopRightBanner?.isSabreAlert == true
        screen.alertAutoHideJob?.cancel()
        screen.alertAutoHideJob = null
        screen.activeTopRightBanner = null
        updateTopRightAlertOverlay(syncBottomTicker = true)
        if (wasSabreBanner) {
            updateHudOverlay()
        }
    }

    private fun isSimulationOrReplayActive(): Boolean =
        RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isRunning.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()

    internal fun onSabreFeedUpdated(rawAlerts: List<RoadAlert>) {
        val nowMs = System.currentTimeMillis()
        val loc = RadarAppState.currentLocation.value
        val isSimActive = isSimulationOrReplayActive()
        val diag = RadarAppState.sabreIpcDiagnostics.value
        val validIpcResponseAtMs = diag.lastResponseAtMs?.takeIf {
            !isSimActive && !diag.lastSummary.startsWith("Handshake")
        }
        val isNewFetchSnapshot = validIpcResponseAtMs != null &&
            validIpcResponseAtMs != screen.lastRecordedSabreIpcResponseAtMs &&
            !(diag.lastAlertCount == 0 && rawAlerts.isNotEmpty())

        if (isNewFetchSnapshot && validIpcResponseAtMs != null) {
            screen.lastRecordedSabreIpcResponseAtMs = validIpcResponseAtMs
            screen.wazeBannerLifecycleTracker.markFetchSnapshotCompleted(
                rawAlerts = rawAlerts,
                fetchAtMs = validIpcResponseAtMs,
                carLat = loc?.latitude,
                carLng = loc?.longitude,
                nowMs = nowMs
            )
        } else {
            screen.wazeBannerLifecycleTracker.onAlertsObserved(
                alerts = rawAlerts,
                confirmedAtMs = validIpcResponseAtMs ?: nowMs,
                carLat = loc?.latitude,
                carLng = loc?.longitude,
                isFetchResponse = false,
                nowMs = nowMs
            )
        }
        evaluateAndDismissStaleWazeBanners(location = loc)
    }

    internal fun onSabreIpcResponse(diag: RadarAppState.SabreIpcDiagnostics) {
        if (isSimulationOrReplayActive()) return
        val responseAtMs = diag.lastResponseAtMs ?: return
        if (diag.lastSummary.startsWith("Handshake")) return
        if (responseAtMs == screen.lastRecordedSabreIpcResponseAtMs) return

        val rawAlerts = RadarAppState.rawSabreAlerts.value
        val loc = RadarAppState.currentLocation.value
        // Only finalize the snapshot directly from IPC diagnostics when rawSabreAlerts matches the
        // reported IPC alert count (e.g., an empty FETCH response when rawSabreAlerts is already empty,
        // or an identical feed where StateFlow deduplicated rawSabreAlerts emission).
        if (diag.lastAlertCount == rawAlerts.size) {
            screen.lastRecordedSabreIpcResponseAtMs = responseAtMs
            screen.wazeBannerLifecycleTracker.markFetchSnapshotCompleted(
                rawAlerts = rawAlerts,
                fetchAtMs = responseAtMs,
                carLat = loc?.latitude,
                carLng = loc?.longitude,
                nowMs = System.currentTimeMillis()
            )
            evaluateAndDismissStaleWazeBanners(location = loc)
        }
    }

    internal fun evaluateAndDismissStaleWazeBanners(
        location: Location? = RadarAppState.currentLocation.value
    ) {
        val threatState = screen.activeThreatUiState
        val topBanner = screen.activeTopRightBanner
        val persistentBanner = screen.activePersistentSabreBanner
        val wazeQueue = RadarAppState.activeSabreBannerQueue.value

        val hasSabreCandidate =
            (threatState.primaryThreat?.let { it.isSabreAlert && it.id.isNotBlank() } == true) ||
                threatState.rankedThreats.any { it.isSabreAlert && it.id.isNotBlank() } ||
                (topBanner?.let { it.isSabreAlert && it.id.isNotBlank() } == true) ||
                (persistentBanner?.let { it.isSabreAlert && it.id.isNotBlank() } == true) ||
                wazeQueue.any { it.isSabreAlert && it.id.isNotBlank() }
        if (!hasSabreCandidate) return

        val rawFeed = RadarAppState.rawSabreAlerts.value
        val aheadFeed = RadarAppState.filteredSabreAlerts.value
        val aheadById by lazy(LazyThreadSafetyMode.NONE) { aheadFeed.associateBy { it.id } }
        val rawById by lazy(LazyThreadSafetyMode.NONE) { rawFeed.associateBy { it.id } }

        val candidatesById = LinkedHashMap<String, WzSabreBannerManager.DisplayedWazeCandidate>()
        fun addCandidate(
            id: String,
            isSabreAlert: Boolean,
            createdAtMs: Long,
            type: SabreAlertType?
        ) {
            if (!isSabreAlert || id.isBlank()) return
            val matchedAlert = aheadById[id] ?: rawById[id]
            val trackedCoord = screen.wazeBannerLifecycleTracker.getTrackedCoordinate(id)
            val existing = candidatesById[id]
            candidatesById[id] = WzSabreBannerManager.DisplayedWazeCandidate(
                id = id,
                isSabreAlert = true,
                createdAtMs = minOf(existing?.createdAtMs ?: createdAtMs, createdAtMs),
                type = type ?: matchedAlert?.type ?: existing?.type,
                lat = matchedAlert?.lat ?: existing?.lat ?: trackedCoord?.first,
                lng = matchedAlert?.lng ?: existing?.lng ?: trackedCoord?.second
            )
        }

        threatState.primaryThreat?.let { pt ->
            addCandidate(pt.id, pt.isSabreAlert, threatState.updatedAtMs, pt.sabreAlertType)
        }
        threatState.rankedThreats.forEach { item ->
            addCandidate(item.id, item.isSabreAlert, threatState.updatedAtMs, item.sabreAlertType)
        }
        topBanner?.let { tb ->
            addCandidate(tb.id, tb.isSabreAlert, tb.createdAtMs, tb.sabreAlertType)
        }
        persistentBanner?.let { pb ->
            addCandidate(pb.id, pb.isSabreAlert, pb.createdAtMs, pb.sabreAlertType)
        }
        wazeQueue.forEach { qb ->
            addCandidate(qb.id, qb.isSabreAlert, qb.createdAtMs, qb.sabreAlertType)
        }

        if (candidatesById.isEmpty()) return

        val nowMs = System.currentTimeMillis()
        val settings = RadarAppState.settings.value
        val headingDeg = location?.takeIf { it.hasBearing() }?.bearing?.toDouble()
            ?: screen.smoothedHeadingDeg?.toDouble()
        val speedMps = location?.takeIf { it.hasSpeed() && it.speed >= 0f }?.speed?.toDouble()
            ?: (screen.speedMph / 2.23693629).coerceAtLeast(0.0)

        val evaluation = screen.wazeBannerLifecycleTracker.evaluateDisplayedBanners(
            displayedCandidates = candidatesById.values.toList(),
            carLat = location?.latitude,
            carLng = location?.longitude,
            carHeadingDeg = headingDeg,
            speedMps = speedMps,
            routePoints = screen.routePoints,
            corridorWidthMeters = settings.corridorWidthMeters.toDouble().coerceAtLeast(30.0),
            lookaheadMiles = settings.lookaheadMiles.toDouble().coerceAtLeast(0.5),
            rawFeedAlerts = rawFeed,
            latestFetchCompletedAtMs = screen.lastRecordedSabreIpcResponseAtMs,
            nowMs = nowMs
        )

        val staleIds = evaluation.staleOrDismissedIds
        if (staleIds.isEmpty()) return

        val dismissedFeedIds = staleIds.filterTo(LinkedHashSet()) { !it.startsWith("user_") }
        if (dismissedFeedIds.isNotEmpty()) {
            RadarAppState.markSabreAlertsPassed(dismissedFeedIds)
        }
        if (staleIds.size > dismissedFeedIds.size) {
            val remainingQueue = RadarAppState.activeSabreBannerQueue.value.filterNot { it.id in staleIds }
            RadarAppState.updateActiveSabreBannerQueue(remainingQueue)
        }

        val remainingRanked = threatState.rankedThreats.filterNot { it.isSabreAlert && it.id in staleIds }
        val stalePrimary = threatState.primaryThreat?.let { it.isSabreAlert && it.id in staleIds } == true
        if (remainingRanked.size != threatState.rankedThreats.size || stalePrimary) {
            val nextPrimary = remainingRanked.firstOrNull()
            val updatedThreatState = threatState.copy(
                primaryThreat = nextPrimary,
                rankedThreats = remainingRanked,
                additionalThreatsCount = (remainingRanked.size - 1).coerceAtLeast(0),
                updatedAtMs = nowMs
            )
            screen.activeThreatUiState = updatedThreatState
            RadarAppState.updateActiveThreatUiState(updatedThreatState)
        }

        if (screen.activePersistentSabreBanner?.let { it.isSabreAlert && it.id in staleIds } == true) {
            screen.activePersistentSabreBanner = RadarAppState.activePersistentSabreBanner.value
                ?.takeUnless { it.isSabreAlert && it.id in staleIds }
        }

        if (screen.activeTopRightBanner?.let { it.isSabreAlert && it.id in staleIds } == true) {
            screen.alertAutoHideJob?.cancel()
            screen.alertAutoHideJob = null
            val replacement = screen.activePersistentSabreBanner
                ?.takeUnless { it.isSabreAlert && it.id in staleIds }
            screen.activeTopRightBanner = replacement
            if (replacement == null) {
                RadarAppState.clearThreatBanner()
            }
        }

        updateTopRightAlertOverlay(syncBottomTicker = true)
        updateTopCornerBadges()
        updateHudOverlay()
        screen.surfaceController.renderSabreMarkers()
    }

    internal fun buildTripSummaryLayoutParams(): FrameLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val density = metrics.surfaceDensity
        val pad = (16f * density).roundToInt()
        val leftMargin = maxOf(pad, metrics.safeLeftInsetPx + pad, metrics.topActionStripClearancePx)
        val rightMargin = maxOf(pad, metrics.safeRightInsetPx + pad, metrics.topActionStripClearancePx)
        val clamped = computeClampedTripSummaryMarginsPx(
            containerWidthPx = resolveOverlayContainerWidthPx(metrics),
            containerHeightPx = resolveOverlayContainerHeightPx(metrics),
            cardWidthPx = metrics.tripSummaryWidthPx,
            baseLeftMarginPx = leftMargin,
            baseTopMarginPx = pad,
            baseRightMarginPx = rightMargin,
            baseBottomMarginPx = metrics.bottomSafeMarginPx,
            offsetXPx = metrics.dialogOffsetXPx,
            offsetYPx = metrics.dialogOffsetYPx,
            density = density,
            isCompactLowDpi = metrics.isCompactLowDpi,
            visibleBoundsPx = resolveVisibleBoundsPx(metrics),
            playCompliantModeEnabled = playCompliant,
            effectiveShapeClass = metrics.effectiveShapeClass
        )
        return FrameLayout.LayoutParams(
            metrics.tripSummaryWidthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setMargins(
                clamped.leftMarginPx,
                clamped.topMarginPx,
                clamped.rightMarginPx,
                clamped.bottomMarginPx
            )
        }
    }

    internal fun updateTripSummaryOverlay() {
        val summary = screen.completedTripSummary
        val overlay = screen.tripSummaryOverlay
        if (summary != null) {
            val isNight = resolveOverlayIsNight()
            val isElectricVehicle = RadarAppState.activeVehicleProfile.value
                .isResolvedElectricVehicle(RadarAppState.carHardwareIsElectric.value)
            applyFrameLayoutParamsIfChanged(overlay, buildTripSummaryLayoutParams())
            overlay?.updateSummary(
                summary = summary,
                isNight = isNight,
                isElectricVehicle = isElectricVehicle
            )
            overlay?.visibility = View.VISIBLE
            if (overlay != null && screen.lastStartedCountdownSummaryId != summary.id) {
                screen.lastStartedCountdownSummaryId = summary.id
                val debriefDurationSec = RadarAppState.settings.value.arrivalDebriefDurationSec.coerceIn(1, 60)
                overlay.startAutoDismissCountdown(durationMs = debriefDurationSec * 1_000L) {
                    handleDismissTripSummary()
                }
            }
            screen.routeOverviewOverlay?.visibility = View.GONE
            screen.bottomHudBarRow?.visibility = View.GONE
            screen.hudContainer?.visibility = View.GONE
            screen.riskCircleBadgeView?.visibility = View.GONE
            screen.trafficStatusBoxView?.visibility = View.GONE
            screen.topLeftTurnStackView?.hideAll(includeHazardAlert = true)
            screen.turnManeuverView?.visibility = View.GONE
            screen.secondaryTurnPreviewView?.visibility = View.GONE
            screen.thenTurnPreviewView?.visibility = View.GONE
            if (shouldForceGarageModeBannerInFreeDrive(screen.gpsLossMuteState)) {
                updateDrivingSessionOverlay()
            } else {
                screen.drivingSessionPanelView?.visibility = View.GONE
            }
            screen.hotspotCountdownAlertView?.visibility = View.GONE
            screen.topRightAlertView?.visibility = View.GONE
            screen.playCompliantWazeAlertView?.visibility = View.GONE
            screen.rightActionRailView?.visibility = View.GONE
            screen.fasterRoutePromptView?.visibility = View.GONE
            screen.quickReportButton?.visibility = View.GONE
            dismissIncidentReportOverlay()
        } else {
            overlay?.cancelAutoDismiss()
            overlay?.visibility = View.GONE
            screen.lastStartedCountdownSummaryId = null
            if (!screen.isRouteOverviewMode) {
                screen.bottomHudBarRow?.visibility = View.VISIBLE
                screen.hudContainer?.visibility = View.VISIBLE
                screen.quickReportButton?.visibility = if (shouldShowQuickReportButton()) View.VISIBLE else View.GONE
                updateTopCornerBadges()
                updateTurnManeuverOverlay()
                updateDrivingSessionOverlay()
                updateHotspotCountdownOverlay()
                updateTopRightAlertOverlay()
                updateRightActionRail()
                updateFasterRoutePromptOverlay()
                updateHudOverlay()
                syncCompactBottomTickerVisibility()
            }
        }
        scheduleDeferredHudSafeZoneSync()
    }

    internal fun shouldShowQuickReportButton(): Boolean {
        return RadarAppState.isWzSabreInstalled.value &&
            screen.completedTripSummary == null &&
            !screen.isRouteOverviewMode
    }

    internal fun syncQuickReportButtonVisibility() {
        val button = screen.quickReportButton ?: return
        val desiredVisibility = if (shouldShowQuickReportButton()) View.VISIBLE else View.GONE
        if (button.visibility != desiredVisibility) {
            button.visibility = desiredVisibility
            if (desiredVisibility == View.GONE) {
                dismissIncidentReportOverlay()
            }
            screen.bottomHudBarRow?.requestLayout()
            ensureBottomHudLayoutSyncedForHitTest(allowImmediateSync = false)
            syncHudSafeZones()
        }
    }

    internal fun handleDismissTripSummary() {
        cancelThinNavHoldExpiry()
        pendingManualQuickRerouteCycleTick = false
        screen.tripSummaryOverlay?.cancelAutoDismiss()
        screen.arrivalDebriefController.cancelCameraAnimation()
        screen.arrivalDebriefController.clearArrivalOverlays(screen.osmMapView)
        screen.lastFramedArrivalKey = null
        screen.lastStartedCountdownSummaryId = null
        screen.lastLiveTrailAnchorPoint = null
        screen.overlayRenderer.clearLiveTailHistory()
        screen.interpolatedAvatarPoint = null
        screen.clusterNavController.endTrip()
        RadarAppState.dismissCompletedTripSummary()
        screen.completedTripSummary = null
        updateTripSummaryOverlay()
        updateRouteOverviewOverlay()
        screen.surfaceController.refreshArrivalDebriefMapLayers()
        screen.surfaceController.handleRecenter()
        screen.invalidateTemplateIfChanged()
        CarToast.makeText(screen.carContext, "Trip ended • Summary dismissed", CarToast.LENGTH_SHORT).show()
    }

    internal fun buildRouteOverviewOverlayLayoutParams(): FrameLayout.LayoutParams {
        val metrics = screen.viewportMetrics
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val pad = (12f * metrics.surfaceDensity).roundToInt()
        val hasMeasuredSurface = metrics.surfaceWidthPx > 0 && metrics.routeOverviewWidthPx > 0
        val clamped = computeClampedRouteOverviewMarginsPx(
            containerWidthPx = resolveOverlayContainerWidthPx(metrics),
            containerHeightPx = resolveOverlayContainerHeightPx(metrics),
            cardWidthPx = if (hasMeasuredSurface) metrics.routeOverviewWidthPx else 0,
            baseLeftMarginPx = metrics.routeOverviewLeftMarginPx,
            baseTopMarginPx = pad,
            baseRightMarginPx = metrics.routeOverviewRightMarginPx,
            baseBottomMarginPx = metrics.bottomSafeMarginPx,
            offsetXPx = metrics.dialogOffsetXPx,
            offsetYPx = metrics.dialogOffsetYPx,
            density = metrics.surfaceDensity,
            isCompactLowDpi = metrics.isCompactLowDpi,
            visibleBoundsPx = resolveVisibleBoundsPx(metrics),
            playCompliantModeEnabled = playCompliant,
            effectiveShapeClass = metrics.effectiveShapeClass
        )
        return FrameLayout.LayoutParams(
            if (hasMeasuredSurface) metrics.routeOverviewWidthPx else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            setMargins(
                clamped.leftMarginPx,
                clamped.topMarginPx,
                clamped.rightMarginPx,
                clamped.bottomMarginPx
            )
        }
    }

    private fun clearCachedRouteOverviewEvEstimate() {
        cachedRouteOverviewEvKey = null
        cachedRouteOverviewEvEstimate = null
        cachedRouteOverviewEvTier = EvRangeAlertTier.NORMAL
    }

    private fun resolveRouteOverviewEvState(
        selectedPlan: OpenRoutePlan?,
        useMetricUnits: Boolean
    ): Pair<EvRangeEstimator.RouteEvUsageEstimate?, EvRangeAlertTier> {
        val plan = selectedPlan ?: return null to EvRangeAlertTier.NORMAL
        val profile = RadarAppState.activeVehicleProfile.value
        val hwIsElectric = RadarAppState.carHardwareIsElectric.value
        if (!profile.isResolvedElectricVehicle(hwIsElectric)) {
            clearCachedRouteOverviewEvEstimate()
            return null to EvRangeAlertTier.NORMAL
        }
        val routeKey = "${profile.id}:${plan.totalDistanceMeters}:$useMetricUnits"
        val freshEstimate = RadarAppState.estimateRouteEvUsage(
            distanceMeters = plan.totalDistanceMeters,
            useMetricUnits = useMetricUnits
        )
        if (freshEstimate != null) {
            val normEvConfig = profile.toEvConfig().normalized()
            val freshTier = EvRangeEstimator.classifyRangeTier(
                rangeMiles = freshEstimate.estimatedArrivalRangeMiles,
                amberMiles = normEvConfig.evAmberRangeMiles,
                redMiles = normEvConfig.evRedRangeMiles
            )
            cachedRouteOverviewEvKey = routeKey
            cachedRouteOverviewEvEstimate = freshEstimate
            cachedRouteOverviewEvTier = freshTier
            return freshEstimate to freshTier
        }
        return if (cachedRouteOverviewEvKey == routeKey && cachedRouteOverviewEvEstimate != null) {
            cachedRouteOverviewEvEstimate to cachedRouteOverviewEvTier
        } else {
            null to EvRangeAlertTier.NORMAL
        }
    }

    internal fun updateRouteOverviewOverlay() {
        val overlay = screen.routeOverviewOverlay ?: return
        val dest = screen.routeOverviewPendingDestination
        if (screen.completedTripSummary != null || dest == null) {
            clearCachedRouteOverviewEvEstimate()
            overlay.visibility = View.GONE
            screen.routeOverviewFallbackNoticeView?.visibility = View.GONE
            if (screen.completedTripSummary == null) {
                screen.bottomHudBarRow?.visibility = View.VISIBLE
                screen.hudContainer?.visibility = View.VISIBLE
                screen.quickReportButton?.visibility = if (shouldShowQuickReportButton()) View.VISIBLE else View.GONE
                updateTopCornerBadges()
                updateTurnManeuverOverlay()
                updateDrivingSessionOverlay()
                updateHotspotCountdownOverlay()
                updateTopRightAlertOverlay()
                updateRightActionRail()
                updateFasterRoutePromptOverlay()
                syncCompactBottomTickerVisibility()
            }
            scheduleDeferredHudSafeZoneSync()
            return
        }
        val isNight = resolveOverlayIsNight()
        val useMetricUnits = RadarAppState.settings.value.useMetricUnits
        val canonicalSnapshot = RouteOverviewGeometry.computeRouteOverviewSnapshot(
            alternatives = screen.routeAlternatives,
            selectedIndex = screen.selectedRouteIndex
        )
        val selectedPlan = screen.routeAlternatives.getOrNull(canonicalSnapshot.selectedIndex)
        val (evUsageEstimate, evAlertTier) = resolveRouteOverviewEvState(
            selectedPlan = selectedPlan,
            useMetricUnits = useMetricUnits
        )
        applyFrameLayoutParamsIfChanged(overlay, buildRouteOverviewOverlayLayoutParams())
        overlay.updateState(
            destination = dest,
            alternatives = screen.routeAlternatives,
            selectedIndex = screen.selectedRouteIndex,
            autoStartSnapshot = screen.routeOverviewAutoStartController.currentSnapshot(),
            isNight = isNight,
            precomputedSnapshot = canonicalSnapshot,
            evUsageEstimate = evUsageEstimate,
            evAlertTier = evAlertTier,
            useMetricUnits = useMetricUnits
        )
        updateRouteOverviewFallbackNoticeView(isNight = isNight)
        overlay.visibility = View.VISIBLE
        screen.bottomHudBarRow?.visibility = View.GONE
        screen.hudContainer?.visibility = View.GONE
        screen.quickReportButton?.visibility = View.GONE
        screen.riskCircleBadgeView?.visibility = View.GONE
        screen.trafficStatusBoxView?.visibility = View.GONE
        screen.topLeftTurnStackView?.hideAll(includeHazardAlert = true)
        screen.turnManeuverView?.visibility = View.GONE
        screen.secondaryTurnPreviewView?.visibility = View.GONE
        screen.thenTurnPreviewView?.visibility = View.GONE
        screen.drivingSessionPanelView?.visibility = View.GONE
        screen.hotspotCountdownAlertView?.visibility = View.GONE
        screen.topRightAlertView?.visibility = View.GONE
        screen.playCompliantWazeAlertView?.visibility = View.GONE
        screen.rightActionRailView?.visibility = View.GONE
        screen.fasterRoutePromptView?.visibility = View.GONE
        dismissIncidentReportOverlay()
        scheduleDeferredHudSafeZoneSync()
    }

    private fun updateRouteOverviewFallbackNoticeView(isNight: Boolean) {
        val noticeView = screen.routeOverviewFallbackNoticeView ?: return
        val notice = screen.routingFallbackNotice
        if (RadarAppState.playCompliantAaLayoutEnabled.value || !notice.isZeroKeyOsrmFallback) {
            noticeView.visibility = View.GONE
            return
        }
        val resId = when {
            notice.avoidTollsUnmet && notice.avoidHighwaysUnmet ->
                R.string.routing_fallback_chip_tolls_and_highways
            notice.avoidTollsUnmet ->
                R.string.routing_fallback_chip_tolls
            notice.avoidHighwaysUnmet ->
                R.string.routing_fallback_chip_highways
            else ->
                R.string.routing_fallback_chip_traffic_only
        }
        val label = screen.carContext.getString(resId)
        noticeView.text = label
        noticeView.contentDescription = label
        val textColor = if (notice.hasUnmetAvoidance) {
            if (isNight) Color.rgb(251, 191, 36) else Color.rgb(180, 83, 9)
        } else {
            if (isNight) Color.rgb(148, 163, 184) else Color.rgb(71, 85, 105)
        }
        noticeView.setTextColor(textColor)
        AutoHudTextFit.applyScaledSingleLineText(
            noticeView,
            12f,
            isCompactLowDpi = screen.viewportMetrics.isCompactLowDpi
        )
        noticeView.visibility = View.VISIBLE
    }

    internal fun startRouteOverviewAutoStartLoop() {
        screen.routeOverviewAutoStartController.enterOverview()
        screen.routeOverviewAutoStartJob?.cancel()
        screen.routeOverviewAutoStartJob = screen.screenScope.launch {
            while (isActive && screen.isRouteOverviewMode) {
                val hwMps = RadarAppState.carHardwareSpeedMps.value
                val effectiveMph = if (hwMps != null && hwMps.isFinite() && hwMps >= 0.0) {
                    hwMps * 2.23693629
                } else {
                    screen.speedMph
                }
                val snap = screen.routeOverviewAutoStartController.onTick(
                    speedMph = effectiveMph,
                    nowMs = System.currentTimeMillis()
                )
                if (snap.shouldAutoStartNow) {
                    commitRouteOverviewToActiveNavigation(autoStarted = true)
                    break
                }
                screen.routeOverviewPendingDestination?.let { dest ->
                    val tickIsNight = resolveOverlayIsNight()
                    val useMetricUnits = RadarAppState.settings.value.useMetricUnits
                    val canonicalSnapshot = RouteOverviewGeometry.computeRouteOverviewSnapshot(
                        alternatives = screen.routeAlternatives,
                        selectedIndex = screen.selectedRouteIndex
                    )
                    val selectedPlan = screen.routeAlternatives.getOrNull(canonicalSnapshot.selectedIndex)
                    val (evUsageEstimate, evAlertTier) = resolveRouteOverviewEvState(
                        selectedPlan = selectedPlan,
                        useMetricUnits = useMetricUnits
                    )
                    screen.routeOverviewOverlay?.updateState(
                        destination = dest,
                        alternatives = screen.routeAlternatives,
                        selectedIndex = screen.selectedRouteIndex,
                        autoStartSnapshot = snap,
                        isNight = tickIsNight,
                        precomputedSnapshot = canonicalSnapshot,
                        evUsageEstimate = evUsageEstimate,
                        evAlertTier = evAlertTier,
                        useMetricUnits = useMetricUnits
                    )
                    updateRouteOverviewFallbackNoticeView(isNight = tickIsNight)
                }
                delay(1_000L)
            }
        }
    }

    internal fun stopRouteOverviewAutoStartLoop() {
        screen.routeOverviewAutoStartJob?.cancel()
        screen.routeOverviewAutoStartJob = null
        screen.routeOverviewAutoStartController.exitOverview()
    }

    internal fun selectRouteOverviewAlternative(index: Int) {
        if (screen.routeAlternatives.isEmpty()) return
        val clamped = index.coerceIn(0, screen.routeAlternatives.lastIndex)
        screen.selectedRouteIndex = clamped
        screen.routeOverviewAutoStartController.onUserInteractedWithAlternatives()
        RadarAppState.requestSelectRouteAlternative(clamped)
        updateRouteOverviewOverlay()
        screen.surfaceController.renderRouteCorridor()
        screen.surfaceController.renderSabreMarkers()
        CarToast.makeText(screen.carContext, "Selected Route ${clamped + 1}", CarToast.LENGTH_SHORT).show()
    }

    internal fun commitRouteOverviewToActiveNavigation(autoStarted: Boolean) {
        stopRouteOverviewAutoStartLoop()
        screen.surfaceController.clearRouteOverviewMapOverlays()
        RadarAppState.commitRouteOverviewToActiveNavigation()
        val msg = if (autoStarted) {
            "Auto-started navigation on selected route"
        } else {
            "Navigation started"
        }
        CarToast.makeText(screen.carContext, msg, CarToast.LENGTH_SHORT).show()
        updateRouteOverviewOverlay()
        screen.surfaceController.renderRouteCorridor()
        screen.surfaceController.ensurePersistentHeatmapLayersAttached(notifyViewportMoved = true)
        screen.surfaceController.handleRecenter()
        screen.stateObserver.syncClusterNavigation(forceUpdate = true)
        screen.invalidateTemplateIfChanged()
    }

    internal fun cancelRouteOverviewPreview() {
        stopRouteOverviewAutoStartLoop()
        screen.surfaceController.clearRouteOverviewMapOverlays()
        RadarAppState.cancelRouteOverviewPreview()
        CarToast.makeText(screen.carContext, "Route preview canceled", CarToast.LENGTH_SHORT).show()
        updateRouteOverviewOverlay()
        screen.surfaceController.renderRouteCorridor()
        screen.surfaceController.handleRecenter()
        screen.invalidateTemplateIfChanged()
    }

    internal fun buildHudOverlayView(context: Context): LinearLayout {
        val density = context.resources.displayMetrics.density
        val hPad = (14 * density).toInt()
        val vPad = (10 * density).toInt()

        val currentSettings = RadarAppState.settings.value
        val viewTheme = currentSettings.mapViewTheme
        val isNight = MapThemeResolver.resolve(
            mode = currentSettings.mapStyleMode,
            carHeadlightsDarkMode = screen.carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = viewTheme,
            appThemeMode = currentSettings.appThemeMode
        ).isDark
        val isBandit = RadarAppState.banditModeEnabled.value
        val banditGold = Color.rgb(212, 175, 55)         // #D4AF37
        val banditGlossBlack = Color.argb(242, 9, 9, 11) // #09090B

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * density
            when {
                isBandit -> {
                    setColor(banditGlossBlack)
                    setStroke((2.5f * density).roundToInt().coerceAtLeast(1), banditGold)
                }
                isNight -> {
                    setColor(Color.argb(220, 11, 17, 30))
                    setStroke((1.2f * density).toInt(), Color.argb(180, 0, 229, 255))
                }
                else -> {
                    setColor(Color.argb(235, 241, 245, 249))
                    setStroke((1.2f * density).toInt(), Color.argb(190, 15, 23, 42))
                }
            }
        }

        val gaugeView = HudSpeedRadarGaugeView(context).apply {
            updateTelemetry(
                speedMph = screen.speedMph,
                speedLimitMph = screen.speedLimitMph,
                activeRadar = null,
                unidenState = screen.unidenState,
                isMuted = RadarAppState.r8Muted.value,
                isNight = isNight,
                useMetricUnits = currentSettings.useMetricUnits
            )
        }
        val telemetryView = AutoTelemetryGaugeView(context).apply {
            updateState(
                nextState = screen.telemetryGaugeState,
                useMetricUnits = currentSettings.useMetricUnits,
                isNight = isNight
            )
            visibility = View.GONE
        }
        val altimeterView = AutoTelemetryGaugeView(context).apply {
            configureDisplayRole(
                mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                tapToSwapEnabled = false
            )
            updateState(
                nextState = screen.telemetryGaugeState,
                useMetricUnits = currentSettings.useMetricUnits,
                isNight = isNight
            )
            visibility = View.GONE
        }
        val detectorPill = DetectorStatusPillView(context).apply {
            updateStatus(
                unidenState = screen.unidenState,
                capabilities = screen.activeDetectorCapabilities,
                isManualScanFeedbackActive = System.currentTimeMillis() < screen.manualBleScanFeedbackUntilMs
            )
        }

        val podTopRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(gaugeView)
            addView(
                telemetryView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = (8f * density).roundToInt()
                    gravity = Gravity.CENTER_VERTICAL
                }
            )
        }

        val podBottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6f * density).roundToInt()
            }
            addView(
                altimeterView,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginEnd = (8f * density).roundToInt()
                    gravity = Gravity.CENTER_VERTICAL
                }
            )
            addView(
                detectorPill,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.CENTER
                }
            )
        }
        podBottomRowView = podBottomRow

        val sabreView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.rgb(226, 232, 240)) // #E2E8F0
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(
                (10f * density).roundToInt(),
                (4.5f * density).roundToInt(),
                (10f * density).roundToInt(),
                (4.5f * density).roundToInt()
            )
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                if (isBandit) {
                    setColor(Color.argb(235, 9, 9, 11))
                    setStroke((1.2f * density).roundToInt().coerceAtLeast(1), banditGold)
                } else {
                    setColor(0xCC0B0F17.toInt())
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(92, 148, 163, 184))
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6f * density).roundToInt()
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        val voiceView = TextView(context).apply {
            textSize = 13.5f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(if (isNight || isBandit) Color.rgb(0, 230, 118) else Color.rgb(2, 132, 199))
            visibility = View.GONE
        }

        screen.lastHudOverlayIsNight = isNight
        screen.lastHudOverlayBanditMode = isBandit
        screen.hudGaugeView = gaugeView
        screen.autoTelemetryGaugeView = telemetryView
        screen.autoAltimeterGaugeView = altimeterView
        screen.detectorStatusPillView = detectorPill
        screen.hudSabreText = sabreView
        screen.hudVoiceText = voiceView

        return object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val widthMode = MeasureSpec.getMode(widthMeasureSpec)
                val widthSize = MeasureSpec.getSize(widthMeasureSpec)
                if (widthMode != MeasureSpec.EXACTLY) {
                    val horizPad = paddingLeft + paddingRight
                    val maxInnerW = if (widthMode == MeasureSpec.AT_MOST) {
                        (widthSize - horizPad).coerceAtLeast(0)
                    } else {
                        Int.MAX_VALUE
                    }
                    val topRowSpec = if (maxInnerW < Int.MAX_VALUE) {
                        MeasureSpec.makeMeasureSpec(maxInnerW, MeasureSpec.AT_MOST)
                    } else {
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                    }
                    podTopRow.measure(topRowSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                    val row1Width = podTopRow.measuredWidth
                    val targetInnerW = if (altimeterView.visibility == View.VISIBLE && telemetryView.visibility != View.VISIBLE) {
                        val minAltDp = if (altimeterView.isCompactScaled) {
                            AutoTelemetryGaugeView.TIER1_WIDE_ALTIMETER_COMPACT_WIDTH_DP
                        } else {
                            AutoTelemetryGaugeView.TIER1_WIDE_ALTIMETER_MIN_WIDTH_DP
                        }
                        val minRow2W = ((minAltDp + 8f + DetectorStatusPillView.MIN_PILL_WIDTH_DP) * density).roundToInt()
                        maxOf(row1Width, minRow2W)
                    } else {
                        row1Width
                    }.coerceAtMost(maxInnerW)
                    val exactWidthSpec = MeasureSpec.makeMeasureSpec(
                        targetInnerW + horizPad,
                        MeasureSpec.EXACTLY
                    )
                    super.onMeasure(exactWidthSpec, heightMeasureSpec)
                } else {
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding((12 * density).toInt(), (8 * density).toInt(), (12 * density).toInt(), (8 * density).toInt())
            addView(podTopRow)
            addView(podBottomRow)
            sabreView.visibility = View.GONE
            addView(voiceView)
        }
    }

    internal fun updateHudOverlay() {
        val gaugeView = screen.hudGaugeView ?: return
        val sabreView = screen.hudSabreText ?: return

        val currentSettings = RadarAppState.settings.value
        val isNight = MapThemeResolver.resolve(
            mode = currentSettings.mapStyleMode,
            carHeadlightsDarkMode = screen.carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = currentSettings.mapViewTheme,
            appThemeMode = currentSettings.appThemeMode
        ).isDark
        val isSatelliteHalo = currentSettings.mapViewTheme == MapViewTheme.SATELLITE
        screen.topLeftTurnStackView?.setSatelliteHaloEnabled(isSatelliteHalo)
        screen.turnManeuverView?.setSatelliteHaloEnabled(isSatelliteHalo)
        screen.secondaryTurnPreviewView?.setSatelliteHaloEnabled(isSatelliteHalo)
        screen.thenTurnPreviewView?.setSatelliteHaloEnabled(isSatelliteHalo)
        screen.drivingSessionPanelView?.setSatelliteHaloEnabled(isSatelliteHalo)

        val isBandit = RadarAppState.banditModeEnabled.value
        val banditGold = Color.rgb(212, 175, 55)         // #D4AF37
        val banditGlossBlack = Color.argb(242, 9, 9, 11) // #09090B

        if (screen.lastHudOverlayIsNight != isNight || screen.lastHudOverlayBanditMode != isBandit) {
            screen.lastHudOverlayIsNight = isNight
            screen.lastHudOverlayBanditMode = isBandit
            val density = screen.carContext.resources.displayMetrics.density
            screen.hudContainer?.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                when {
                    isBandit -> {
                        setColor(banditGlossBlack)
                        setStroke((2.5f * density).roundToInt().coerceAtLeast(1), banditGold)
                    }
                    isNight -> {
                        setColor(Color.argb(226, 11, 17, 30))
                        setStroke((1.2f * density).toInt(), Color.argb(180, 0, 229, 255))
                    }
                    else -> {
                        setColor(Color.argb(235, 241, 245, 249))
                        setStroke((1.2f * density).toInt(), Color.argb(190, 15, 23, 42))
                    }
                }
            }
            screen.compactBottomTickerText?.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                if (isBandit) {
                    setColor(Color.argb(238, 9, 9, 11))
                    setStroke((2.5f * density).roundToInt().coerceAtLeast(1), banditGold)
                } else {
                    setColor(0xCC0B0F17.toInt())
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(145, 56, 189, 248))
                }
            }
            sabreView.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                if (isBandit) {
                    setColor(Color.argb(235, 9, 9, 11))
                    setStroke((1.2f * density).roundToInt().coerceAtLeast(1), banditGold)
                } else {
                    setColor(0xCC0B0F17.toInt())
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(92, 148, 163, 184))
                }
            }
            sabreView.setTextColor(Color.rgb(226, 232, 240))
            screen.tripSummaryOverlay?.refreshTheme(isNight)
            screen.topLeftTurnStackView?.refreshTheme(isNight)
            screen.quickReportButton?.applyTheme(isNight)
            screen.fasterRoutePromptView?.applyTheme(isNight)
            screen.incidentReportOverlay?.applyTheme(isNight)
            updateTopCornerBadges()
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateTopRightAlertOverlay(syncBottomTicker = false)
            updateRightActionRail()
            updateFasterRoutePromptOverlay()
        }
        val unifiedMuted = RadarAppState.isUnifiedHudMuted()
        val riskBadgeMuted = resolveRiskBadgeMutedState()
        screen.riskCircleBadgeView?.updateMuted(isMuted = riskBadgeMuted)

        if (!currentSettings.mapHeadingUp ||
            screen.isMapPanned ||
            screen.isInPanMode ||
            screen.isRouteOverviewMode ||
            screen.completedTripSummary != null
        ) {
            screen.osmMapView?.let { map ->
                if (screen.surfaceController.resetVerticalMapCenterOffsetImmediate(map) &&
                    !screen.isOsmMapPaused
                ) {
                    map.invalidate()
                }
            }
        }

        val effectiveSpeedLimitMph = screen.stateObserver.resolveActiveSegmentLockedSpeedLimit(screen.speedLimitMph)
        gaugeView.updateTelemetry(
            speedMph = screen.speedMph,
            speedLimitMph = effectiveSpeedLimitMph,
            activeRadar = null,
            unidenState = screen.unidenState,
            isMuted = unifiedMuted,
            isNight = isNight,
            bogeyCount = RadarAppState.activeBogeyCount.value,
            useMetricUnits = currentSettings.useMetricUnits
        )
        screen.autoTelemetryGaugeView?.updateState(
            nextState = screen.telemetryGaugeState,
            useMetricUnits = currentSettings.useMetricUnits,
            isNight = isNight
        )
        screen.autoAltimeterGaugeView?.updateState(
            nextState = screen.telemetryGaugeState,
            useMetricUnits = currentSettings.useMetricUnits,
            isNight = isNight
        )
        if (RadarAppState.activeDestination.value == null &&
            screen.completedTripSummary == null &&
            !screen.isRouteOverviewMode
        ) {
            updateTurnManeuverOverlay()
        }
        if (screen.completedTripSummary == null && !screen.isRouteOverviewMode) {
            val anyAlertCardVisible =
                screen.topRightAlertView?.visibility == View.VISIBLE ||
                    screen.topLeftWazeHazardView?.visibility == View.VISIBLE ||
                    screen.playCompliantWazeAlertView?.visibility == View.VISIBLE ||
                    screen.hotspotCountdownAlertView?.visibility == View.VISIBLE
            val shouldRefreshAlerts = shouldRefreshTopRightAlertOnHudTick(
                anyAlertCardVisible = anyAlertCardVisible,
                hasPrimaryThreat = screen.activeThreatUiState.primaryThreat != null ||
                    screen.activeThreatUiState.rankedThreats.isNotEmpty(),
                hasTopBanner = screen.activeTopRightBanner != null ||
                    screen.activePersistentSabreBanner != null,
                hasTrackedBogeys = screen.activeTrackedBogeys.isNotEmpty(),
                hasActiveRadar = screen.activeRadar != null ||
                    screen.activeThreatUiState.hasActiveRadarLock,
                hasHotspotAlert = screen.activeHotspotAlert != null,
                hasActiveCameraAlert = RadarAppState.activeCameraAlert.value != null,
                anyClearBufferHolding = secondaryBogeyClearBuffer.isHoldingClearedAlert ||
                    hazardAlertClearBuffer.isHoldingClearedAlert,
                muteCountdownActive = RadarAppState.remainingInstantMuteSeconds() > 0 ||
                    RadarAppState.remainingManualMuteSeconds() > 0
            )
            if (shouldRefreshAlerts) {
                updateTopRightAlertOverlay(syncBottomTicker = false)
            }
        }
        screen.detectorStatusPillView?.updateStatus(
            unidenState = screen.unidenState,
            capabilities = screen.activeDetectorCapabilities,
            isManualScanFeedbackActive = System.currentTimeMillis() < screen.manualBleScanFeedbackUntilMs
        )
        syncAutoTelemetrySlotLayout()
        syncCompactBottomTickerVisibility()

        if (screen.hudSabreText?.visibility == View.VISIBLE ||
            screen.compactBottomTickerText?.visibility == View.VISIBLE
        ) {
            val themeShort = currentSettings.mapViewTheme.shortLabel.uppercase(Locale.US)
            val primaryThreat = screen.activeThreatUiState.primaryThreat
            val syncedRiskScore = screen.activeThreatUiState.enforcementRisk.score
            val hasRadarLock = (screen.unidenState is UnidenConnectionState.Connected) &&
                (screen.activeThreatUiState.hasActiveRadarLock ||
                    screen.activeRadar != null ||
                    screen.activeTrackedBogeys.isNotEmpty())
            val inHotspotZone = primaryThreat?.category == ActiveThreatCategory.HOTSPOT ||
                isNearActiveHeatmapZone(
                    location = RadarAppState.currentLocation.value,
                    activeHotspotAlert = screen.activeHotspotAlert,
                    rfClusters = screen.hotspotClusters,
                    sabreZones = screen.sabreHeatZones
                )
            val corridorLevel = when {
                primaryThreat != null && primaryThreat.category == ActiveThreatCategory.POLICE ->
                    RadarNavScreen.Companion.CorridorStatusLevel.LIVE_ALERT
                primaryThreat != null && primaryThreat.category == ActiveThreatCategory.HAZARD ->
                    if (primaryThreat.isCritical) {
                        RadarNavScreen.Companion.CorridorStatusLevel.LIVE_ALERT
                    } else {
                        RadarNavScreen.Companion.CorridorStatusLevel.MODERATE_RISK
                    }
                primaryThreat != null && primaryThreat.category == ActiveThreatCategory.HOTSPOT ->
                    RadarNavScreen.Companion.CorridorStatusLevel.HOTSPOT
                else -> resolveCorridorStatusLevel(
                    riskScore = syncedRiskScore,
                    riskScoreEnabled = currentSettings.riskScoreEnabled,
                    isInHotspotZone = inHotspotZone,
                    activeRadarBandLabel = null,
                    nearestAlertLabel = null,
                    nearestAlertDistanceMiles = null
                )
            }
            val suppressHotspotTicker = isTopHotspotBannerActive()
            val matchedThreatCoord = primaryThreat?.let { pt ->
                screen.aheadAlerts.firstOrNull { it.id == pt.id }?.let { LatLngPoint(it.lat, it.lng) }
                    ?: screen.trafficIncidents.firstOrNull { it.id == pt.id }?.let { LatLngPoint(it.lat, it.lng) }
            }
            val nextSabreText = formatGaugeFooterStatus(
                themeShort = themeShort,
                riskScore = syncedRiskScore,
                riskScoreEnabled = currentSettings.riskScoreEnabled,
                isMapPanned = screen.isMapPanned,
                isInPanMode = screen.isInPanMode,
                isAutoZoomPaused = screen.isAutoZoomPaused,
                speedAutoZoomEnabled = currentSettings.speedAutoZoomEnabled,
                nearestAlertLabel = null,
                nearestAlertDistanceMiles = null,
                isInHotspotZone = inHotspotZone,
                activeRadarBandLabel = null,
                primaryThreat = primaryThreat,
                hasActiveRadarLock = hasRadarLock,
                suppressHotspotTicker = suppressHotspotTicker,
                suppressRadarTicker = true,
                driverMode = screen.driverMode,
                standaloneLockoutCue = screen.activeStandaloneLockoutCue,
                activeTopLeftWazeKeys = screen.activeTopLeftWazeKeys,
                primaryThreatCoordinate = matchedThreatCoord,
                gpsLossMuteState = screen.gpsLossMuteState
            )
            val isGarageFooterTag = screen.gpsLossMuteState.isMutedForGpsLoss &&
                (nextSabreText.contains("GARAGE MUTE") || nextSabreText.contains("GPS-LOSS MUTE"))
            val nextSabreColor = when {
                isGarageFooterTag ->
                    Color.rgb(52, 211, 153)
                nextSabreText.startsWith(themeShort) &&
                    corridorLevel == RadarNavScreen.Companion.CorridorStatusLevel.CLEAR ->
                    Color.rgb(226, 232, 240)
                corridorLevel == RadarNavScreen.Companion.CorridorStatusLevel.HOTSPOT ||
                    corridorLevel == RadarNavScreen.Companion.CorridorStatusLevel.HIGH_RISK ||
                    corridorLevel == RadarNavScreen.Companion.CorridorStatusLevel.LIVE_ALERT ->
                    Color.rgb(255, 118, 138)
                corridorLevel == RadarNavScreen.Companion.CorridorStatusLevel.MODERATE_RISK ->
                    Color.rgb(255, 196, 61)
                else ->
                    Color.rgb(226, 232, 240)
            }
            screen.lastCompactTickerText = nextSabreText
            screen.lastCompactTickerColor = nextSabreColor
            val sabreStateKey = "$nextSabreText|$nextSabreColor|$suppressHotspotTicker|${screen.viewportMetrics.isCompactLowDpi}"
            if (sabreStateKey != screen.lastHudSabreKey) {
                screen.lastHudSabreKey = sabreStateKey
                sabreView.text = nextSabreText
                sabreView.setTextColor(nextSabreColor)
                screen.compactBottomTickerText?.let { compactTicker ->
                    compactTicker.text = nextSabreText
                    compactTicker.setTextColor(nextSabreColor)
                }
            }
        }

        screen.hudVoiceText?.let { voiceView ->
            voiceStatusHudController.onVoiceStateObserved(screen.voiceState)
            if (voiceView.visibility == View.VISIBLE) {
                val targetColor = when (screen.voiceState) {
                    is VoiceListeningState.Listening -> Color.rgb(0, 230, 118)
                    else -> if (isNight) Color.rgb(0, 229, 255) else Color.rgb(2, 132, 199)
                }
                voiceView.setTextColor(targetColor)
            }
        }
    }

    internal fun releaseHudViewReferences() {
        cancelThinNavHoldExpiry()
        mainHandler.removeCallbacks(postLayoutTopClearanceReconcileRunnable)
        mainHandler.removeCallbacks(postSurfaceReanchorRunnable)
        mainHandler.removeCallbacks(deferredHudSafeZoneSyncRunnable)
        mainHandler.removeCallbacks(deferredBottomHudLayoutSyncRunnable)
        voiceStatusHudController.onViewReleased()
        thinNavMemory = ThinNavMemory()
        pendingManualQuickRerouteCycleTick = false
        isPostLayoutTopClearanceReconcilePending = false
        isSyncingTopClearanceFromLayout = false
        isPostSurfaceReanchorPending = false
        hasExecutedPostSurfaceReanchor = false
        isHudSafeZoneSyncPending = false
        pendingAutoTelemetrySlotSync = false
        isBottomHudLayoutSyncPending = false
        isSyncingHudSafeZones = false
        isSyncingBottomHudLayout = false
        screen.topRightContainer?.animate()?.cancel()
        screen.topRightContainer?.removeOnLayoutChangeListener(topClearanceLayoutListener)
        screen.topLeftTurnStackView?.removeOnLayoutChangeListener(topClearanceLayoutListener)
        screen.hudContainer?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.rightActionRailView?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.bottomHudBarRow?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.topRightContainer?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.topLeftTurnStackView?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.drivingSessionPanelView?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.rightAlertStackContainer?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.topRightAlertView?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.playCompliantWazeAlertView?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.hotspotCountdownAlertView?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.topLeftWazeHazardView?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.topCenterTransientStack?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.bottomLeftContainer?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.compactBottomTickerSlot?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        screen.persistentHudLayer = null
        screen.transientOverlayLayer = null
        screen.topCenterTransientStack = null
        screen.bottomHudBarRow = null
        screen.compactBottomTickerSlot = null
        screen.compactBottomTickerText = null
        screen.lastCompactTickerText = ""
        screen.hudContainer = null
        screen.hudGaugeView = null
        screen.autoTelemetryGaugeView = null
        screen.autoAltimeterGaugeView = null
        screen.detectorStatusPillView = null
        podBottomRowView = null
        screen.currentTelemetryPodTier = AutoTelemetryPodTier.TIER_3_HIDDEN
        screen.hudSabreText = null
        screen.hudVoiceText = null
        screen.riskCircleBadgeView = null
        screen.trafficStatusBoxView = null
        screen.topRightContainer = null
        screen.topMergedRowView = null
        screen.topAlertSubStack = null
        screen.rightActionRailView = null
        screen.rightAlertStackContainer = null
        screen.topLeftTurnStackView = null
        screen.startupDestinationChipsView = null
        stopStartupChipsTimeoutLoop()
        screen.topLeftWazeHazardView = null
        screen.playCompliantWazeAlertView = null
        screen.turnManeuverView = null
        screen.secondaryTurnPreviewView = null
        screen.thenTurnPreviewView = null
        screen.drivingSessionPanelView = null
        cancelSessionAlertRestoreCushion(resetHiddenFlag = true)
        cancelSecondaryAlertClearBuffers()
        laserJammerStateObserverJob?.cancel()
        laserJammerStateObserverJob = null
        rlcCameraAlertStateObserverJob?.cancel()
        rlcCameraAlertStateObserverJob = null
        evTelemetryStateObserverJob?.cancel()
        evTelemetryStateObserverJob = null
        aaDisplayConfigObserverJob?.cancel()
        aaDisplayConfigObserverJob = null
        quickRerouteDeltaObserverJob?.cancel()
        quickRerouteDeltaObserverJob = null
        activeShapeLatch = null
        lastLatchedStableRect = null
        lastLatchHadVisibleArea = false
        wingFallbackToSafeBoxActive = false
        lastViewportComputeKey = null
        lastMemoShapeLatch = null
        lastComputedMetrics = null
        clearCachedRouteOverviewEvEstimate()
        lastAppliedTopLeftEvExpanded = false
        screen.hotspotCountdownAlertView?.stopFlashing()
        screen.hotspotCountdownAlertView = null
        screen.topRightAlertView?.onDisarmLaserJammer = null
        screen.topRightAlertView?.onMuteAlert = null
        screen.topRightAlertView?.onUnmuteAlert = null
        screen.topRightAlertView = null
        screen.tripSummaryOverlay?.removeOnLayoutChangeListener(arrivalSummaryLayoutListener)
        screen.tripSummaryOverlay?.cancelAutoDismiss()
        screen.tripSummaryOverlay = null
        screen.routeOverviewOverlay = null
        screen.routeOverviewFallbackNoticeView = null
        stopRouteOverviewAutoStartLoop()
        screen.bottomLeftContainer = null
        screen.fasterRoutePromptView = null
        screen.quickReportButton = null
        screen.incidentReportOverlay = null
        screen.reportOverlayAutoDismissJob?.cancel()
        screen.reportOverlayAutoDismissJob = null
        screen.lastHudOverlayIsNight = null
        screen.lastHudOverlayBanditMode = null
    }
}

internal data class ViewportComputeInputKey(
    val visLeft: Int = 0,
    val visTop: Int = 0,
    val visRight: Int = 0,
    val visBottom: Int = 0,
    val stableLeft: Int = 0,
    val stableTop: Int = 0,
    val stableRight: Int = 0,
    val stableBottom: Int = 0,
    val surfaceW: Int = 0,
    val surfaceH: Int = 0,
    val surfaceDpi: Int = 0,
    val fallbackDensityBits: Int = 1.5f.toRawBits(),
    val fontScaleBits: Int = AutoHudTextFit.STANDARD_TEXT_SCALE.toRawBits(),
    val playCompliant: Boolean = false,
    val displayConfig: AaVehicleDisplayConfig = AaVehicleDisplayConfig.DEFAULT,
    val latchedSurfaceKey: String = "",
    val latchedShape: AaDisplayShapeClass = AaDisplayShapeClass.STANDARD_RECT,
    val latchedVisRight: Int = 0,
    val latchedStableBounds: ViewportBoundsPx = ViewportBoundsPx.EMPTY
)

internal data class StaticCameraBannerRenderKey(
    val shouldRender: Boolean = false,
    val cameraId: String? = null,
    val type: TrafficCameraType? = null,
    val formattedDistance: String? = null,
    val isSuppressedByLockout: Boolean = false,
    val mrcdConfirmed: Boolean = false,
    val isWithinCritical320m: Boolean = false,
    val underLimitMuted: Boolean = false
)

internal data class EvTurnHudDisplayKey(
    val isFreshActive: Boolean = false,
    val freeDriveTelemetryText: String = "",
    val freeDriveAlertTier: EvRangeAlertTier = EvRangeAlertTier.NORMAL,
    val arrivalPercentText: String = "",
    val arrivalAlertTier: EvRangeAlertTier = EvRangeAlertTier.NORMAL,
    val efficiencySummaryText: String = ""
)

internal data class BufferedHazardAlert(
    val alertId: String,
    val crowdThreat: ActiveThreatItem? = null,
    val additionalCrowdCount: Int = 0,
    val fallbackBanner: ThreatBanner? = null,
    val sabreAlertType: SabreAlertType? = null
)

/**
 * Reusable secondary-alert clear buffer that holds a cleared alert visible for [clearBufferMs]
 * (default 2.5s) to suppress transient dropout flicker while guaranteeing instant replacement
 * whenever a new alert arrives and deterministic cancellation on teardown, disconnect, or reset.
 */
internal class SecondaryAlertClearBuffer<T : Any>(
    private val scope: CoroutineScope,
    private val clearBufferMs: Long = RadarNavHudBinder.SECONDARY_ALERT_CLEAR_BUFFER_MS,
    private val coroutineContext: CoroutineContext = EmptyCoroutineContext,
    private val keySelector: (T) -> String,
    private val onBufferExpired: () -> Unit
) {
    private var lastLiveItem: T? = null
    private var bufferedItem: T? = null
    private var pendingClearJob: Job? = null
    private var timerGeneration: Long = 0L

    val isHoldingClearedAlert: Boolean
        get() = bufferedItem != null && pendingClearJob?.isActive == true

    val currentBufferedItem: T?
        get() = bufferedItem

    val lastLiveItemSnapshot: T?
        get() = lastLiveItem

    fun resolve(liveItem: T?, allowBuffer: Boolean = true): T? {
        if (!allowBuffer) {
            reset()
            return null
        }
        if (liveItem != null) {
            timerGeneration++
            pendingClearJob?.cancel()
            pendingClearJob = null
            bufferedItem = null
            lastLiveItem = liveItem
            return liveItem
        }
        val activeBuffered = bufferedItem
        if (activeBuffered != null && pendingClearJob?.isActive == true) {
            return activeBuffered
        }
        val toHold = lastLiveItem ?: return null
        lastLiveItem = null
        bufferedItem = toHold
        val heldKey = keySelector(toHold)
        val generation = ++timerGeneration
        pendingClearJob?.cancel()
        pendingClearJob = scope.launch(coroutineContext) {
            delay(clearBufferMs)
            if (timerGeneration == generation &&
                bufferedItem != null &&
                keySelector(bufferedItem!!) == heldKey
            ) {
                bufferedItem = null
                pendingClearJob = null
                onBufferExpired()
            }
        }
        return toHold
    }

    fun reset() {
        timerGeneration++
        pendingClearJob?.cancel()
        pendingClearJob = null
        lastLiveItem = null
        bufferedItem = null
    }
}
