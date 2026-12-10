package com.example.phone

import android.Manifest
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.text.format.DateFormat
import com.example.R
import com.example.service.EtaStabilizer
import com.example.state.ActiveThreatResolver
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavSdkStatus
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.UnidenConnectionState
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import com.example.voice.VoiceListeningState

/**
 * Primary Cockpit HUD screen.
 * High-frequency telemetry streams (1 Hz GPS speed, active trip stats, R8 signal bars,
 * and countdown mute timers) are collected inside leaf slot composables so live updates
 * recompose only the affected card rather than the full screen tree.
 */
@Composable
fun CockpitScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean,
    onOpenDevicesTab: () -> Unit,
    onOpenNavigateTab: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val navStatus by viewModel.navSdkStatus.collectAsStateWithLifecycle()
    val navMessage by viewModel.navSdkMessage.collectAsStateWithLifecycle()
    val filteredAlerts by viewModel.filteredSabreAlerts.collectAsStateWithLifecycle()
    val filterMode by viewModel.filterMode.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val driverMode by viewModel.driverMode.collectAsStateWithLifecycle()
    val uiPolicy = DriverModeSilo.uiPolicyFor(driverMode)
    val averageSpeedZone by viewModel.averageSpeedZone.collectAsStateWithLifecycle()
    val activeDest by viewModel.activeDestination.collectAsStateWithLifecycle()
    val navStep by viewModel.navStepPreview.collectAsStateWithLifecycle()
    val activeRoutePlan by viewModel.activeRoutePlan.collectAsStateWithLifecycle()
    val isRouteActive = activeDest != null ||
        navStatus == NavSdkStatus.NAVIGATING ||
        navStep != null ||
        activeRoutePlan != null

    val currentRouteKey = remember(activeDest?.placeId, activeRoutePlan) {
        activeDest?.placeId
            ?: activeRoutePlan?.destination?.placeId
            ?: IntersectionThumbnailRenderer.computeRouteSignature(activeRoutePlan)
    }
    var isNextTurnDrawerExpanded by rememberSaveable { mutableStateOf(false) }

    // Default to collapsed on new routes and auto-collapse cleanly when a route ends.
    LaunchedEffect(currentRouteKey, isRouteActive) {
        isNextTurnDrawerExpanded = false
    }
    // Keep collapsed by default in STANDARD driver mode.
    LaunchedEffect(driverMode) {
        if (driverMode == DriverMode.STANDARD) {
            isNextTurnDrawerExpanded = false
        }
    }

    val context = LocalContext.current
    val showOnboarding = (navStatus != NavSdkStatus.READY && navStatus != NavSdkStatus.NAVIGATING) ||
        !permissions.allCoreGranted

    if (isExpandedWidth) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LazyColumn(
                modifier = Modifier.weight(1.15f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 128.dp)
            ) {
                item(key = "hero_banner", contentType = "hero") {
                    CockpitHeroBannerSlot(viewModel = viewModel, navStatus = navStatus)
                }
                if (isRouteActive) {
                    item(key = "active_trip_info", contentType = "active_trip_info") {
                        CockpitActiveTripInfoSlot(
                            viewModel = viewModel,
                            destinationName = activeDest?.name ?: activeRoutePlan?.destination?.name,
                            useMetricUnits = settings.useMetricUnits,
                            onOpenNavigateTab = onOpenNavigateTab
                        )
                    }
                }
                item(key = "speed_radar_gauge", contentType = "gauge") {
                    CockpitSpeedGaugeSlot(viewModel = viewModel)
                }
                item(key = "unified_priority_threat", contentType = "priority_threat") {
                    CockpitPriorityThreatSlot(viewModel = viewModel)
                }
                item(key = "standalone_lockout_cue", contentType = "standalone_lockout") {
                    CockpitStandaloneLockoutBannerSlot(viewModel = viewModel, driverMode = driverMode)
                }
                item(key = "gps_loss_banner", contentType = "gps_loss") {
                    CockpitGpsLossBannerSlot(viewModel = viewModel)
                }
                item(key = "active_camera_banner", contentType = "camera_alert") {
                    CockpitActiveCameraBannerSlot(viewModel = viewModel)
                }
                item(key = "quick_action_dock", contentType = "dock") {
                    CockpitQuickActionDockSlot(
                        viewModel = viewModel,
                        recordAudioGranted = permissions.recordAudioGranted
                    )
                }
                if (averageSpeedZone.active) {
                    item(key = "avg_speed_zone", contentType = "banner") {
                        AverageSpeedZoneBanner(
                            zone = averageSpeedZone,
                            onStopSimulator = { viewModel.toggleAverageSpeedZoneSimulator() }
                        )
                    }
                }
                if (settings.riskScoreEnabled) {
                    item(key = "enforcement_risk", contentType = "risk") {
                        CockpitEnforcementRiskSlot(viewModel = viewModel)
                    }
                }
                if (showOnboarding) {
                    item(key = "onboarding_action", contentType = "onboarding") {
                        OnboardingActionCard(
                            navStatus = navStatus,
                            navMessage = navMessage,
                            permissionsGranted = permissions.allCoreGranted,
                            onAcceptTerms = {
                                (context as? Activity)?.let { viewModel.initializeNavSdkWithTerms(it) }
                            },
                            onOpenDevices = onOpenDevicesTab
                        )
                    }
                }
                item(key = "left_bottom_spacer", contentType = "spacer") {
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }

            LazyColumn(
                modifier = Modifier.weight(0.85f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 128.dp)
            ) {
                if (isRouteActive) {
                    item(key = "next_turn_intersection_preview", contentType = "next_turn_preview") {
                        CockpitNextTurnPreviewSlot(
                            viewModel = viewModel,
                            isExpanded = isNextTurnDrawerExpanded,
                            onToggleExpanded = { isNextTurnDrawerExpanded = !isNextTurnDrawerExpanded }
                        )
                    }
                }
                item(key = "ahead_header", contentType = "header") {
                    AheadHeaderRow(
                        filterMode = filterMode,
                        count = filteredAlerts.size,
                        onPollNow = { viewModel.pollSabreNow() }
                    )
                }
                if (filteredAlerts.isEmpty()) {
                    item(key = "clear_road_empty", contentType = "empty") {
                        ClearRoadEmptyState(filterMode = filterMode)
                    }
                } else {
                    items(
                        items = filteredAlerts,
                        key = { it.id },
                        contentType = { "road_alert" }
                    ) { alert ->
                        CockpitRoadAlertItemSlot(viewModel = viewModel, alert = alert)
                    }
                }
                item(key = "section_trip", contentType = "trip_summary") {
                    CockpitRouteAndTripSectionSlot(
                        viewModel = viewModel,
                        onOpenNavigateTab = onOpenNavigateTab
                    )
                }
                item(key = "section_saved_trips", contentType = "saved_trips") {
                    CockpitSavedTripsSection(
                        viewModel = viewModel,
                        useMetricUnits = settings.useMetricUnits
                    )
                }
                if (uiPolicy.showCockpitBandBogeyDeepDive) {
                    item(key = "section_band_bogey", contentType = "bogey_telemetry") {
                        CockpitActiveBandBogeySlot(
                            viewModel = viewModel,
                            onOpenDevicesTab = onOpenDevicesTab,
                            onOpenDiagnostics = onOpenDiagnostics
                        )
                    }
                }
                item(key = "right_bottom_spacer", contentType = "spacer") {
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    } else {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 128.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "hero_banner", contentType = "hero") {
                CockpitHeroBannerSlot(viewModel = viewModel, navStatus = navStatus)
            }
            if (isRouteActive) {
                item(key = "active_trip_info", contentType = "active_trip_info") {
                    CockpitActiveTripInfoSlot(
                        viewModel = viewModel,
                        destinationName = activeDest?.name ?: activeRoutePlan?.destination?.name,
                        useMetricUnits = settings.useMetricUnits,
                        onOpenNavigateTab = onOpenNavigateTab
                    )
                }
                item(key = "next_turn_intersection_preview", contentType = "next_turn_preview") {
                    CockpitNextTurnPreviewSlot(
                        viewModel = viewModel,
                        isExpanded = isNextTurnDrawerExpanded,
                        onToggleExpanded = { isNextTurnDrawerExpanded = !isNextTurnDrawerExpanded }
                    )
                }
            }
            item(key = "speed_radar_gauge", contentType = "gauge") {
                CockpitSpeedGaugeSlot(viewModel = viewModel)
            }
            item(key = "unified_priority_threat", contentType = "priority_threat") {
                CockpitPriorityThreatSlot(viewModel = viewModel)
            }
            item(key = "standalone_lockout_cue", contentType = "standalone_lockout") {
                CockpitStandaloneLockoutBannerSlot(viewModel = viewModel, driverMode = driverMode)
            }
            item(key = "gps_loss_banner", contentType = "gps_loss") {
                CockpitGpsLossBannerSlot(viewModel = viewModel)
            }
            item(key = "active_camera_banner", contentType = "camera_alert") {
                CockpitActiveCameraBannerSlot(viewModel = viewModel)
            }
            item(key = "quick_action_dock", contentType = "dock") {
                CockpitQuickActionDockSlot(
                    viewModel = viewModel,
                    recordAudioGranted = permissions.recordAudioGranted
                )
            }
            if (averageSpeedZone.active) {
                item(key = "avg_speed_zone", contentType = "banner") {
                    AverageSpeedZoneBanner(
                        zone = averageSpeedZone,
                        onStopSimulator = { viewModel.toggleAverageSpeedZoneSimulator() }
                    )
                }
            }
            if (settings.riskScoreEnabled) {
                item(key = "enforcement_risk", contentType = "risk") {
                    CockpitEnforcementRiskSlot(viewModel = viewModel)
                }
            }
            if (showOnboarding) {
                item(key = "onboarding_action", contentType = "onboarding") {
                    OnboardingActionCard(
                        navStatus = navStatus,
                        navMessage = navMessage,
                        permissionsGranted = permissions.allCoreGranted,
                        onAcceptTerms = {
                            (context as? Activity)?.let { viewModel.initializeNavSdkWithTerms(it) }
                        },
                        onOpenDevices = onOpenDevicesTab
                    )
                }
            }
            item(key = "ahead_header", contentType = "header") {
                AheadHeaderRow(
                    filterMode = filterMode,
                    count = filteredAlerts.size,
                    onPollNow = { viewModel.pollSabreNow() }
                )
            }
            if (filteredAlerts.isEmpty()) {
                item(key = "clear_road_empty", contentType = "empty") {
                    ClearRoadEmptyState(filterMode = filterMode)
                }
            } else {
                items(
                    items = filteredAlerts,
                    key = { it.id },
                    contentType = { "road_alert" }
                ) { alert ->
                    CockpitRoadAlertItemSlot(viewModel = viewModel, alert = alert)
                }
            }
            item(key = "section_trip", contentType = "trip_summary") {
                CockpitRouteAndTripSectionSlot(
                    viewModel = viewModel,
                    onOpenNavigateTab = onOpenNavigateTab
                )
            }
            item(key = "section_saved_trips", contentType = "saved_trips") {
                CockpitSavedTripsSection(
                    viewModel = viewModel,
                    useMetricUnits = settings.useMetricUnits
                )
            }
            if (uiPolicy.showCockpitBandBogeyDeepDive) {
                item(key = "section_band_bogey", contentType = "bogey_telemetry") {
                    CockpitActiveBandBogeySlot(
                        viewModel = viewModel,
                        onOpenDevicesTab = onOpenDevicesTab,
                        onOpenDiagnostics = onOpenDiagnostics
                    )
                }
            }
            item(key = "bottom_spacer", contentType = "spacer") {
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun CockpitHeroBannerSlot(
    viewModel: RadarHudViewModel,
    navStatus: NavSdkStatus
) {
    val activeDest by viewModel.activeDestination.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val detectorSessionMode by viewModel.detectorSessionMode.collectAsStateWithLifecycle()
    val detectorCapabilities by viewModel.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val sabreStatus by viewModel.sabreStatus.collectAsStateWithLifecycle()
    val serviceRunning by viewModel.serviceRunning.collectAsStateWithLifecycle()
    val drivingMode by viewModel.drivingEnvironmentMode.collectAsStateWithLifecycle()

    HeroTelemetryBanner(
        destinationName = activeDest?.name,
        navStatus = navStatus,
        unidenState = unidenState,
        detectorSessionMode = detectorSessionMode,
        detectorCapabilities = detectorCapabilities,
        sabreStatus = sabreStatus,
        serviceRunning = serviceRunning,
        drivingMode = drivingMode,
        onToggleService = {
            if (serviceRunning) viewModel.stopHudService() else viewModel.startHudService()
        },
        onScanForDetector = { viewModel.startSessionDetectorScan() }
    )
}

@Composable
private fun CockpitActiveTripInfoSlot(
    viewModel: RadarHudViewModel,
    destinationName: String?,
    useMetricUnits: Boolean,
    onOpenNavigateTab: () -> Unit
) {
    val navStep by viewModel.navStepPreview.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val is24Hour = DateFormat.is24HourFormat(context)
    val etaClockText = navStep?.let { step ->
        EtaStabilizer.formatArrivalClockTime(
            remainingSeconds = step.remainingSeconds,
            remainingMeters = step.remainingMeters,
            is24Hour = is24Hour
        )
    } ?: "--"
    val distanceText = navStep?.let { step ->
        EtaStabilizer.formatRemainingDistance(
            remainingMeters = step.remainingMeters,
            useMetricUnits = useMetricUnits
        )
    } ?: "--"
    val remainingTimeText = navStep?.let { step ->
        EtaStabilizer.formatRemainingMinutes(
            remainingSeconds = step.remainingSeconds,
            remainingMeters = step.remainingMeters
        )
    } ?: "--"
    val trafficDelayMin = (((navStep?.trafficDelaySeconds ?: 0) + 30) / 60).coerceAtLeast(0)

    CockpitActiveTripInfoBar(
        destinationName = destinationName ?: stringResource(R.string.cockpit_trip_info_title),
        etaClockText = etaClockText,
        distanceText = distanceText,
        remainingTimeText = remainingTimeText,
        trafficDelayMinutes = trafficDelayMin,
        onOpenNavigateTab = onOpenNavigateTab
    )
}

@Composable
private fun CockpitNextTurnPreviewSlot(
    viewModel: RadarHudViewModel,
    isExpanded: Boolean,
    onToggleExpanded: () -> Unit
) {
    val navStep by viewModel.navStepPreview.collectAsStateWithLifecycle()
    val activePlan by viewModel.activeRoutePlan.collectAsStateWithLifecycle()
    val activeStepIndex by viewModel.activeRouteStepIndex.collectAsStateWithLifecycle()
    val thumbnailBatch by viewModel.intersectionThumbnails.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val activeDest by viewModel.activeDestination.collectAsStateWithLifecycle()

    val isDarkMapTheme = RadarTheme.colors.isDark
    val density = LocalDensity.current.density

    LaunchedEffect(activePlan, activeStepIndex, isDarkMapTheme, density) {
        if (activePlan != null && activePlan?.steps?.isNotEmpty() == true) {
            IntersectionThumbnailRenderer.onNavigationOrThemeStateChanged(
                plan = activePlan,
                activeStepIndex = activeStepIndex,
                isDarkMapTheme = isDarkMapTheme,
                density = density
            )
        } else {
            IntersectionThumbnailRenderer.clearAndRecycle()
        }
    }

    val planSteps = activePlan?.steps.orEmpty()
    val safeStepIdx = if (planSteps.isEmpty()) 0 else activeStepIndex.coerceIn(0, planSteps.lastIndex)
    val currentPlanStep = planSteps.getOrNull(safeStepIdx)

    val primaryDirection = navStep?.maneuverDirection
        ?: currentPlanStep?.maneuverDirection
        ?: ManeuverDirection.STRAIGHT
    val primaryDistanceMeters = navStep?.distanceMeters
        ?: currentPlanStep?.distanceMeters
        ?: 0
    val primaryInstruction = navStep?.instruction?.takeIf { it.isNotBlank() }
        ?: currentPlanStep?.instruction?.takeIf { it.isNotBlank() }
        ?: activeDest?.name?.takeIf { it.isNotBlank() }?.let { "Proceed toward $it" }
        ?: activePlan?.destination?.name?.takeIf { it.isNotBlank() }?.let { "Proceed toward $it" }
        ?: "Proceed on route"
    val primaryRoadName = navStep?.roadName?.takeIf { it.isNotBlank() }
        ?: currentPlanStep?.roadName?.takeIf { it.isNotBlank() }
        ?: activeDest?.name?.takeIf { it.isNotBlank() }
        ?: activePlan?.destination?.name.orEmpty()
    val primaryExitNumber = navStep?.exitNumber?.takeIf { it.isNotBlank() }
        ?: currentPlanStep?.exitNumber?.takeIf { it.isNotBlank() }
    val isHighwayRoad = navStep?.isHighwayRoad
        ?: currentPlanStep?.isHighwayApproach
        ?: (!primaryExitNumber.isNullOrBlank())
    val laneGuidance = navStep?.laneGuidance?.takeIf { it.isNotEmpty() }
        ?: activePlan?.laneSections?.firstOrNull()?.lanes.orEmpty()

    val primaryThumbnailBitmap = thumbnailBatch?.primaryThumbnail?.bitmap?.takeIf { !it.isRecycled }
    val configuredUpcomingCount = settings.clampedCockpitUpcomingStepsCount

    val upcomingSteps = remember(
        planSteps,
        safeStepIdx,
        primaryDistanceMeters,
        configuredUpcomingCount,
        thumbnailBatch,
        navStep?.nextStep
    ) {
        if (planSteps.size > safeStepIdx + 1) {
            val subThumbs = thumbnailBatch?.subsequentThumbnails.orEmpty()
            var cumulativeMeters = primaryDistanceMeters.coerceAtLeast(0)
            val maxSubsequent = minOf(configuredUpcomingCount, planSteps.size - (safeStepIdx + 1))
            (1..maxSubsequent).map { offset ->
                val stepIdx = safeStepIdx + offset
                val step = planSteps[stepIdx]
                cumulativeMeters += step.distanceMeters.coerceAtLeast(0)
                val matchingThumb = (subThumbs.firstOrNull { it.stepIndex == stepIdx }
                    ?: subThumbs.getOrNull(offset - 1))
                    ?.bitmap
                    ?.takeIf { !it.isRecycled }
                CockpitUpcomingTurnStepUiModel(
                    stepIndex = stepIdx,
                    instruction = step.instruction,
                    roadName = step.roadName,
                    exitNumber = step.exitNumber,
                    maneuverDirection = step.maneuverDirection,
                    cumulativeDistanceMeters = cumulativeMeters,
                    thumbnailBitmap = matchingThumb
                )
            }
        } else {
            val fallbackNext = navStep?.nextStep
            if (fallbackNext != null) {
                val thumb = thumbnailBatch?.subsequentThumbnails
                    ?.firstOrNull()
                    ?.bitmap
                    ?.takeIf { !it.isRecycled }
                listOf(
                    CockpitUpcomingTurnStepUiModel(
                        stepIndex = safeStepIdx + 1,
                        instruction = fallbackNext.instruction,
                        roadName = fallbackNext.roadName,
                        exitNumber = fallbackNext.exitNumber,
                        maneuverDirection = fallbackNext.maneuverDirection,
                        cumulativeDistanceMeters = primaryDistanceMeters.coerceAtLeast(0) +
                            fallbackNext.distanceMeters.coerceAtLeast(0),
                        thumbnailBitmap = thumb
                    )
                )
            } else {
                emptyList()
            }
        }
    }

    CockpitNextTurnPreviewCard(
        primaryDirection = primaryDirection,
        primaryDistanceMeters = primaryDistanceMeters,
        primaryInstruction = primaryInstruction,
        primaryRoadName = primaryRoadName,
        primaryExitNumber = primaryExitNumber,
        isHighwayRoad = isHighwayRoad,
        laneGuidance = laneGuidance,
        primaryThumbnailBitmap = primaryThumbnailBitmap,
        upcomingSteps = upcomingSteps,
        configuredUpcomingCount = configuredUpcomingCount,
        isExpanded = isExpanded,
        useMetricUnits = settings.useMetricUnits,
        onToggleExpanded = onToggleExpanded
    )
}

@Composable
private fun CockpitSpeedGaugeSlot(viewModel: RadarHudViewModel) {
    val colors = RadarTheme.colors
    val speedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val speedLimitMph by viewModel.speedLimitMph.collectAsStateWithLifecycle()
    val activeAlert by viewModel.activeRadarAlert.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val speedSource by viewModel.speedSourceSnapshot.collectAsStateWithLifecycle()
    val telemetryState by viewModel.telemetryGaugeState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val driverMode by viewModel.driverMode.collectAsStateWithLifecycle()
    val uiPolicy = DriverModeSilo.uiPolicyFor(driverMode)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        HudSpeedRadarGaugeOverlay(
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            activeRadar = activeAlert,
            unidenState = unidenState,
            isMuted = r8Muted,
            onRadarGaugeClick = { viewModel.toggleMuteR8() },
            telemetryState = telemetryState,
            useMetricUnits = settings.useMetricUnits,
            onSwapTelemetryGauge = { viewModel.swapActiveTelemetryGauge() },
            onSelectTelemetryTripMode = { viewModel.setTelemetryTripMode(it) },
            onHoldResetTelemetryTrip = { viewModel.resetTelemetryTripBucket(it) },
            modifier = Modifier.fillMaxWidth()
        )
        if (uiPolicy.showCockpitSpeedSourceDiagnosticsCaption) {
            Text(
                text = speedSource.formatSourceCaption(),
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .padding(horizontal = 6.dp)
                    .testTag("cockpit_speed_source_caption")
            )
        }
    }
}

@Composable
private fun CockpitGpsLossBannerSlot(viewModel: RadarHudViewModel) {
    val colors = RadarTheme.colors
    val lossState by viewModel.gpsLossMuteState.collectAsStateWithLifecycle()
    if (!lossState.isMutedForGpsLoss && !lossState.shouldPromptSaveZone) return

    val isMuted = lossState.isMutedForGpsLoss
    val borderColor = if (isMuted) colors.successAccent else colors.warningAccent
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isMuted) colors.successBg.copy(alpha = 0.25f) else colors.warningBg.copy(alpha = 0.22f)
        ),
        border = BorderStroke(1.2.dp, borderColor),
        shape = RoundedCornerShape(colors.cardCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cockpit_gps_loss_banner")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.GpsOff,
                    contentDescription = null,
                    tint = borderColor,
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isMuted) {
                            "Garage Dead-Zone Mute Active"
                        } else {
                            "GPS Signal Lost — Parking Garage?"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Text(
                        text = if (isMuted) {
                            val zoneLabel = lossState.matchedZoneLabel ?: "Saved Dead Zone"
                            "All radar bands silenced in $zoneLabel until GPS lock returns."
                        } else {
                            val near = lossState.entryRoadName.takeIf { it.isNotBlank() }?.let { "near $it" } ?: "at last known GPS entry"
                            "Log entry $near and mute all radar alerts until GPS lock recovers."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            }
            if (lossState.shouldPromptSaveZone && !isMuted) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { viewModel.confirmSaveGpsLossZone() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.warningBg,
                            contentColor = colors.onWarning
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("cockpit_save_gps_loss_zone_button")
                    ) {
                        Text(stringResource(R.string.gps_loss_mute_and_save))
                    }
                    OutlinedButton(
                        onClick = { viewModel.dismissGpsLossPrompt() },
                        border = BorderStroke(1.dp, colors.outline),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("cockpit_dismiss_gps_loss_button")
                    ) {
                        Text(stringResource(R.string.gps_loss_dismiss))
                    }
                }
            }
        }
    }
}

@Composable
private fun CockpitActiveCameraBannerSlot(viewModel: RadarHudViewModel) {
    val colors = RadarTheme.colors
    val alert by viewModel.activeCameraAlert.collectAsStateWithLifecycle()
    val camAlert = alert ?: return

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.dangerBg.copy(alpha = 0.24f)),
        border = BorderStroke(1.2.dp, colors.dangerAccent),
        shape = RoundedCornerShape(colors.cardCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cockpit_active_camera_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.CameraAlt,
                contentDescription = null,
                tint = colors.dangerAccent,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${camAlert.camera.type.label} Ahead • ${camAlert.formattedDistance()}",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary
                )
                val limitSuffix = camAlert.camera.speedLimitMph?.let { " • Limit $it mph" }.orEmpty()
                val roadSuffix = camAlert.camera.roadName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                Text(
                    text = "${camAlert.camera.source}$limitSuffix$roadSuffix",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }
    }
}

@Composable
private fun CockpitQuickActionDockSlot(
    viewModel: RadarHudViewModel,
    recordAudioGranted: Boolean
) {
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val detectorCapabilities by viewModel.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val activeAlert by viewModel.activeRadarAlert.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (granted) {
            viewModel.startVoiceRecognition()
        }
    }

    val hasActiveLockoutCandidate = activeAlert != null &&
        (activeAlert?.band == RadarBand.K || activeAlert?.band == RadarBand.X) &&
        activeAlert?.isInstantOnHit != true &&
        activeAlert?.isGhostTail != true

    CockpitQuickActionDock(
        isR8Connected = unidenState is UnidenConnectionState.Connected,
        supportsUserMark = detectorCapabilities.supportsUserMark,
        hasActiveLockoutCandidate = hasActiveLockoutCandidate,
        voiceState = voiceState,
        onMarkClick = { viewModel.markActiveOrSendR8Mark() },
        onReportTrap = { viewModel.reportPoliceTrap() },
        onVoiceClick = {
            if (voiceState is VoiceListeningState.Listening) {
                viewModel.stopVoiceRecognition()
            } else if (recordAudioGranted) {
                viewModel.startVoiceRecognition()
            } else {
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    )
}

@Composable
private fun CockpitPriorityThreatSlot(viewModel: RadarHudViewModel) {
    val activeThreatState by viewModel.activeThreatUiState.collectAsStateWithLifecycle()
    val driverMode by viewModel.driverMode.collectAsStateWithLifecycle()
    if (activeThreatState.primaryThreat != null) {
        UnifiedPriorityThreatCard(
            state = activeThreatState,
            onTapPrimaryThreat = { viewModel.dismissPrimaryThreat() },
            driverMode = driverMode
        )
    }
}

@Composable
private fun CockpitStandaloneLockoutBannerSlot(
    viewModel: RadarHudViewModel,
    driverMode: DriverMode
) {
    val colors = RadarTheme.colors
    val cue by viewModel.activeStandaloneLockoutCue.collectAsStateWithLifecycle()
    val activeCue = cue ?: return

    Card(
        colors = CardDefaults.cardColors(
            containerColor = colors.cardElevated.copy(alpha = 0.88f)
        ),
        border = BorderStroke(colors.cardBorderWidth, colors.outline.copy(alpha = 0.85f)),
        shape = RoundedCornerShape(colors.cardCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cockpit_standalone_lockout_pill")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                contentDescription = stringResource(R.string.cd_standalone_lockout_zone),
                tint = colors.textSecondary,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = DriverModeSilo.formatStandaloneLockoutPillText(driverMode, activeCue),
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("cockpit_standalone_lockout_pill_title")
                )
                Text(
                    text = DriverModeSilo.formatStandaloneLockoutSubtitle(driverMode, activeCue),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("cockpit_standalone_lockout_pill_subtitle")
                )
            }
        }
    }
}

@Composable
private fun CockpitEnforcementRiskSlot(viewModel: RadarHudViewModel) {
    val activeThreatState by viewModel.activeThreatUiState.collectAsStateWithLifecycle()
    val enforcementRisk by viewModel.enforcementRisk.collectAsStateWithLifecycle()
    val syncedRisk = if (activeThreatState.updatedAtMs > 0L) {
        activeThreatState.enforcementRisk
    } else {
        enforcementRisk
    }
    EnforcementRiskGaugeCard(risk = syncedRisk)
}

@Composable
private fun CockpitRoadAlertItemSlot(
    viewModel: RadarHudViewModel,
    alert: RoadAlert
) {
    val muteRemainingMap by viewModel.alertMuteRemainingSecMap.collectAsStateWithLifecycle()
    val activeThreatState by viewModel.activeThreatUiState.collectAsStateWithLifecycle()
    val currentLocation by viewModel.currentLocation.collectAsStateWithLifecycle()
    val alertMuteSec = muteRemainingMap[alert.id] ?: 0

    val synchronizedAlert = remember(alert, activeThreatState, currentLocation) {
        val rankedMatchMiles = activeThreatState.rankedThreats
            .firstOrNull { it.isSabreAlert && it.id == alert.id }
            ?.distanceMiles
        if (rankedMatchMiles != null) {
            if (kotlin.math.abs(alert.distanceMiles - rankedMatchMiles) < 1e-7) {
                alert
            } else {
                alert.copy(distanceMiles = rankedMatchMiles)
            }
        } else {
            val carPt = currentLocation?.let { LatLngPoint(it.latitude, it.longitude) }
            ActiveThreatResolver.synchronizeAlertDistance(alert, carPt)
        }
    }

    RoadAlertItemCard(
        alert = synchronizedAlert,
        mutedRemainingSec = alertMuteSec,
        onTapToMute = { viewModel.muteAlertOnTap(alert.id, isRadar = false) },
        onVote = { vote -> viewModel.submitCrowdVote(alert.id, vote) }
    )
}

@Composable
private fun CockpitRouteAndTripSectionSlot(
    viewModel: RadarHudViewModel,
    onOpenNavigateTab: () -> Unit
) {
    val activeDest by viewModel.activeDestination.collectAsStateWithLifecycle()
    val navStep by viewModel.navStepPreview.collectAsStateWithLifecycle()
    val activeTrip by viewModel.activeTrip.collectAsStateWithLifecycle()
    val tripHistory by viewModel.tripHistory.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val detectorCapabilities by viewModel.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val detectorShortName = if (unidenState is UnidenConnectionState.Connected) {
        if (detectorCapabilities.adapterType == com.example.state.AdapterType.V1_GEN2) {
            "V1 Gen2"
        } else {
            detectorCapabilities.shortName.ifBlank { "Radar" }
        }
    } else {
        "Radar"
    }

    RouteAndTripCombinedCard(
        destinationName = activeDest?.name,
        instruction = navStep?.instruction,
        roadName = navStep?.roadName,
        distanceMeters = navStep?.distanceMeters,
        trip = activeTrip,
        latestSavedTrip = tripHistory.firstOrNull(),
        onOpenRoute = onOpenNavigateTab,
        onStopGuidance = { viewModel.stopNavigation() },
        onSaveTrip = { viewModel.saveCurrentTrip() },
        detectorShortName = detectorShortName
    )
}

@Composable
private fun CockpitActiveBandBogeySlot(
    viewModel: RadarHudViewModel,
    onOpenDevicesTab: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val detectorSessionMode by viewModel.detectorSessionMode.collectAsStateWithLifecycle()
    val detectorCapabilities by viewModel.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val v1AnalyzerMode by viewModel.v1AnalyzerMode.collectAsStateWithLifecycle()
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val trackedBogeys by viewModel.activeTrackedBogeys.collectAsStateWithLifecycle()
    val normalizedBogeys by viewModel.activeNormalizedBogeys.collectAsStateWithLifecycle()
    val recentR8Telemetry by viewModel.recentR8Telemetry.collectAsStateWithLifecycle()
    val unidenAutomation by viewModel.unidenAutomation.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val speedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val instantMuteRemainingSec by viewModel.instantMuteRemainingSec.collectAsStateWithLifecycle()
    val muteRemainingMap by viewModel.alertMuteRemainingSecMap.collectAsStateWithLifecycle()

    val activeAlert by viewModel.activeRadarAlert.collectAsStateWithLifecycle()
    val radarMuteKey = activeAlert?.let { "radar_${it.band.name}" }
    val activeRadarMuteSec = maxOf(
        instantMuteRemainingSec,
        radarMuteKey?.let { muteRemainingMap[it] } ?: 0
    )

    ActiveBandBogeyTelemetryCard(
        connectionState = unidenState,
        detectorSessionMode = detectorSessionMode,
        detectorCapabilities = detectorCapabilities,
        v1AnalyzerMode = v1AnalyzerMode,
        onSelectV1AnalyzerMode = { viewModel.setV1AnalyzerMode(it) },
        normalizedBogeys = normalizedBogeys,
        isMuted = r8Muted,
        trackedBogeys = trackedBogeys,
        lastHitRecord = recentR8Telemetry.lastOrNull(),
        automationState = unidenAutomation,
        settings = settings,
        currentSpeedMph = speedMph,
        activeMuteRemainingSec = activeRadarMuteSec,
        onPruneStaleBogeys = { viewModel.pruneTrackedBogeys() },
        onMuteBogey = { bogey ->
            viewModel.muteAlertOnTap("radar_${bogey.band.name}", isRadar = true)
        },
        onLockoutActive = { viewModel.lockoutActiveAlert() },
        onCycleR8Mode = { next -> viewModel.setManualR8SensitivityMode(next) },
        onOpenDevices = onOpenDevicesTab,
        onOpenDiagnostics = onOpenDiagnostics
    )
}

fun formatMetersShort(meters: Int): String {
    return if (meters >= 1000) {
        String.format(java.util.Locale.US, "%.1f mi", meters / 1609.344)
    } else {
        "$meters m"
    }
}
