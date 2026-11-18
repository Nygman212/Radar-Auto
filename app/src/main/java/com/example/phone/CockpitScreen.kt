package com.example.phone

import android.Manifest
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.state.NavSdkStatus
import com.example.state.ThreatSummaryStatus
import com.example.state.UnidenConnectionState
import com.example.voice.VoiceListeningState

@Composable
fun CockpitScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean,
    onOpenDevicesTab: () -> Unit,
    onOpenNavigateTab: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val serviceRunning by viewModel.serviceRunning.collectAsStateWithLifecycle()
    val navStatus by viewModel.navSdkStatus.collectAsStateWithLifecycle()
    val navMessage by viewModel.navSdkMessage.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val activeAlert by viewModel.activeRadarAlert.collectAsStateWithLifecycle()
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val sabreStatus by viewModel.sabreStatus.collectAsStateWithLifecycle()
    val filteredAlerts by viewModel.filteredSabreAlerts.collectAsStateWithLifecycle()
    val filterMode by viewModel.filterMode.collectAsStateWithLifecycle()
    val speedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val speedLimitMph by viewModel.speedLimitMph.collectAsStateWithLifecycle()
    val activeDest by viewModel.activeDestination.collectAsStateWithLifecycle()
    val navStep by viewModel.navStepPreview.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val aiBriefState by viewModel.aiBriefState.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val activeTrip by viewModel.activeTrip.collectAsStateWithLifecycle()
    val tripHistory by viewModel.tripHistory.collectAsStateWithLifecycle()
    val recentR8Telemetry by viewModel.recentR8Telemetry.collectAsStateWithLifecycle()
    val r8ThreatSummaryState by viewModel.r8ThreatSummaryState.collectAsStateWithLifecycle()
    val bogeyCount by viewModel.activeBogeyCount.collectAsStateWithLifecycle()
    val isInstantOn by viewModel.activeInstantOn.collectAsStateWithLifecycle()
    val suppressionReason by viewModel.activeAlertSuppressionReason.collectAsStateWithLifecycle()
    val upcomingHotspot by viewModel.upcomingHotspotWarning.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (granted) {
            viewModel.startVoiceRecognition()
        }
    }

    val onVoiceAction = {
        if (voiceState is VoiceListeningState.Listening) {
            viewModel.stopVoiceRecognition()
        } else if (permissions.recordAudioGranted) {
            viewModel.startVoiceRecognition()
        } else {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val isR8Connected = unidenState is UnidenConnectionState.Connected
    val isAnalyzingR8 = r8ThreatSummaryState is ThreatSummaryStatus.Analyzing

    if (isExpandedWidth) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 96.dp)
            ) {
                item {
                    HeroTelemetryBanner(
                        destinationName = activeDest?.name,
                        navStatus = navStatus,
                        unidenState = unidenState,
                        sabreStatus = sabreStatus,
                        serviceRunning = serviceRunning,
                        onToggleService = {
                            if (serviceRunning) viewModel.stopHudService() else viewModel.startHudService()
                        }
                    )
                }
                item {
                    HudSpeedRadarGaugeOverlay(
                        speedMph = speedMph,
                        speedLimitMph = speedLimitMph,
                        activeRadar = activeAlert,
                        unidenState = unidenState,
                        isMuted = r8Muted,
                        onRadarGaugeClick = { viewModel.toggleMuteR8() },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    CockpitQuickActionDock(
                        isR8Connected = isR8Connected,
                        isMuted = r8Muted,
                        voiceState = voiceState,
                        isAnalyzingR8 = isAnalyzingR8,
                        onToggleMute = { viewModel.toggleMuteR8() },
                        onUserMark = { viewModel.sendUserMarkR8() },
                        onReportTrap = { viewModel.reportPoliceTrap() },
                        onVoiceClick = onVoiceAction,
                        onSummarizeR8 = { viewModel.requestR8ThreatSummary(speakResult = true) }
                    )
                }
                upcomingHotspot?.let { (cluster, distMi) ->
                    item {
                        PredictiveHotspotBanner(
                            cluster = cluster,
                            distanceMiles = distMi,
                            onOpenHeatMap = onOpenNavigateTab
                        )
                    }
                }
                if ((navStatus != NavSdkStatus.READY && navStatus != NavSdkStatus.NAVIGATING) || !permissions.allCoreGranted) {
                    item {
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
                item {
                    UnidenTelemetryCard(
                        connectionState = unidenState,
                        activeAlert = activeAlert,
                        isMuted = r8Muted,
                        bogeyCount = bogeyCount,
                        isInstantOn = isInstantOn,
                        suppressionReason = suppressionReason,
                        onLockoutActive = { viewModel.lockoutActiveAlert() },
                        onOpenDevices = onOpenDevicesTab,
                        onOpenDiagnostics = onOpenDiagnostics
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 96.dp)
            ) {
                item {
                    RouteAndTripCombinedCard(
                        destinationName = activeDest?.name,
                        instruction = navStep?.instruction,
                        roadName = navStep?.roadName,
                        distanceMeters = navStep?.distanceMeters,
                        trip = activeTrip,
                        latestSavedTrip = tripHistory.firstOrNull(),
                        onOpenRoute = onOpenNavigateTab,
                        onStopGuidance = { viewModel.stopNavigation() },
                        onSaveTrip = { viewModel.saveCurrentTrip() }
                    )
                }
                item {
                    AiIntelligenceHubCard(
                        recentAlertsCount = recentR8Telemetry.size,
                        threatStatus = r8ThreatSummaryState,
                        briefState = aiBriefState,
                        onSummarizeR8 = { viewModel.requestR8ThreatSummary(speakResult = true) },
                        onGenerateBrief = { viewModel.generateAiDriveBrief() },
                        onSpeak = { text -> viewModel.speakAiBrief(text) }
                    )
                }
                item {
                    AheadHeaderRow(
                        filterMode = filterMode,
                        count = filteredAlerts.size,
                        onPollNow = { viewModel.pollSabreNow() }
                    )
                }
                if (filteredAlerts.isEmpty()) {
                    item { ClearRoadEmptyState(filterMode = filterMode) }
                } else {
                    items(filteredAlerts, key = { it.id }) { alert ->
                        RoadAlertItemCard(
                            alert = alert,
                            onVote = { vote -> viewModel.submitCrowdVote(alert.id, vote) }
                        )
                    }
                }
            }
        }
    } else {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                HeroTelemetryBanner(
                    destinationName = activeDest?.name,
                    navStatus = navStatus,
                    unidenState = unidenState,
                    sabreStatus = sabreStatus,
                    serviceRunning = serviceRunning,
                    onToggleService = {
                        if (serviceRunning) viewModel.stopHudService() else viewModel.startHudService()
                    }
                )
            }
            item {
                HudSpeedRadarGaugeOverlay(
                    speedMph = speedMph,
                    speedLimitMph = speedLimitMph,
                    activeRadar = activeAlert,
                    unidenState = unidenState,
                    isMuted = r8Muted,
                    onRadarGaugeClick = { viewModel.toggleMuteR8() },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                CockpitQuickActionDock(
                    isR8Connected = isR8Connected,
                    isMuted = r8Muted,
                    voiceState = voiceState,
                    isAnalyzingR8 = isAnalyzingR8,
                    onToggleMute = { viewModel.toggleMuteR8() },
                    onUserMark = { viewModel.sendUserMarkR8() },
                    onReportTrap = { viewModel.reportPoliceTrap() },
                    onVoiceClick = onVoiceAction,
                    onSummarizeR8 = { viewModel.requestR8ThreatSummary(speakResult = true) }
                )
            }
            upcomingHotspot?.let { (cluster, distMi) ->
                item {
                    PredictiveHotspotBanner(
                        cluster = cluster,
                        distanceMiles = distMi,
                        onOpenHeatMap = onOpenNavigateTab
                    )
                }
            }
            if ((navStatus != NavSdkStatus.READY && navStatus != NavSdkStatus.NAVIGATING) || !permissions.allCoreGranted) {
                item {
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
            item {
                UnidenTelemetryCard(
                    connectionState = unidenState,
                    activeAlert = activeAlert,
                    isMuted = r8Muted,
                    bogeyCount = bogeyCount,
                    isInstantOn = isInstantOn,
                    suppressionReason = suppressionReason,
                    onLockoutActive = { viewModel.lockoutActiveAlert() },
                    onOpenDevices = onOpenDevicesTab,
                    onOpenDiagnostics = onOpenDiagnostics
                )
            }
            item {
                RouteAndTripCombinedCard(
                    destinationName = activeDest?.name,
                    instruction = navStep?.instruction,
                    roadName = navStep?.roadName,
                    distanceMeters = navStep?.distanceMeters,
                    trip = activeTrip,
                    latestSavedTrip = tripHistory.firstOrNull(),
                    onOpenRoute = onOpenNavigateTab,
                    onStopGuidance = { viewModel.stopNavigation() },
                    onSaveTrip = { viewModel.saveCurrentTrip() }
                )
            }
            item {
                AiIntelligenceHubCard(
                    recentAlertsCount = recentR8Telemetry.size,
                    threatStatus = r8ThreatSummaryState,
                    briefState = aiBriefState,
                    onSummarizeR8 = { viewModel.requestR8ThreatSummary(speakResult = true) },
                    onGenerateBrief = { viewModel.generateAiDriveBrief() },
                    onSpeak = { text -> viewModel.speakAiBrief(text) }
                )
            }
            item {
                AheadHeaderRow(
                    filterMode = filterMode,
                    count = filteredAlerts.size,
                    onPollNow = { viewModel.pollSabreNow() }
                )
            }
            if (filteredAlerts.isEmpty()) {
                item { ClearRoadEmptyState(filterMode = filterMode) }
            } else {
                items(filteredAlerts, key = { it.id }) { alert ->
                    RoadAlertItemCard(
                        alert = alert,
                        onVote = { vote -> viewModel.submitCrowdVote(alert.id, vote) }
                    )
                }
            }
            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

fun formatMetersShort(meters: Int): String {
    return if (meters >= 1000) {
        String.format(java.util.Locale.US, "%.1f mi", meters / 1609.344)
    } else {
        "$meters m"
    }
}
