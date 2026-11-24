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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.NavSdkStatus
import com.example.state.RoadAlert
import com.example.state.TelemetrySpeedSource
import com.example.state.ThreatSummaryStatus
import com.example.state.UnidenConnectionState
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import com.example.voice.VoiceListeningState
import java.util.Locale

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
    onOpenCopilot: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val navStatus by viewModel.navSdkStatus.collectAsStateWithLifecycle()
    val navMessage by viewModel.navSdkMessage.collectAsStateWithLifecycle()
    val filteredAlerts by viewModel.filteredSabreAlerts.collectAsStateWithLifecycle()
    val filterMode by viewModel.filterMode.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val averageSpeedZone by viewModel.averageSpeedZone.collectAsStateWithLifecycle()
    val upcomingHotspot by viewModel.upcomingHotspotWarning.collectAsStateWithLifecycle()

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
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 96.dp)
            ) {
                item(key = "hero_banner", contentType = "hero") {
                    CockpitHeroBannerSlot(viewModel = viewModel, navStatus = navStatus)
                }
                item(key = "speed_radar_gauge", contentType = "gauge") {
                    CockpitSpeedGaugeSlot(viewModel = viewModel)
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
                upcomingHotspot?.let { (cluster, distMi) ->
                    item(key = "hotspot_${cluster.id}", contentType = "hotspot") {
                        CockpitPredictiveHotspotSlot(
                            viewModel = viewModel,
                            cluster = cluster,
                            distanceMiles = distMi,
                            onOpenHeatMap = onOpenNavigateTab
                        )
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
                item(key = "section_r8", contentType = "collapsible") {
                    CockpitUnidenSectionSlot(
                        viewModel = viewModel,
                        onOpenDevicesTab = onOpenDevicesTab,
                        onOpenDiagnostics = onOpenDiagnostics
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 96.dp)
            ) {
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
                item(key = "section_trip", contentType = "collapsible") {
                    CockpitRouteAndTripSectionSlot(
                        viewModel = viewModel,
                        onOpenNavigateTab = onOpenNavigateTab
                    )
                }
                item(key = "section_copilot", contentType = "collapsible") {
                    CockpitAiCopilotSectionSlot(
                        viewModel = viewModel,
                        onOpenCopilot = onOpenCopilot
                    )
                }
            }
        }
    } else {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "hero_banner", contentType = "hero") {
                CockpitHeroBannerSlot(viewModel = viewModel, navStatus = navStatus)
            }
            item(key = "speed_radar_gauge", contentType = "gauge") {
                CockpitSpeedGaugeSlot(viewModel = viewModel)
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
            upcomingHotspot?.let { (cluster, distMi) ->
                item(key = "hotspot_${cluster.id}", contentType = "hotspot") {
                    CockpitPredictiveHotspotSlot(
                        viewModel = viewModel,
                        cluster = cluster,
                        distanceMiles = distMi,
                        onOpenHeatMap = onOpenNavigateTab
                    )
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
            item(key = "section_r8", contentType = "collapsible") {
                CockpitUnidenSectionSlot(
                    viewModel = viewModel,
                    onOpenDevicesTab = onOpenDevicesTab,
                    onOpenDiagnostics = onOpenDiagnostics
                )
            }
            item(key = "section_trip", contentType = "collapsible") {
                CockpitRouteAndTripSectionSlot(
                    viewModel = viewModel,
                    onOpenNavigateTab = onOpenNavigateTab
                )
            }
            item(key = "section_copilot", contentType = "collapsible") {
                CockpitAiCopilotSectionSlot(
                    viewModel = viewModel,
                    onOpenCopilot = onOpenCopilot
                )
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
    val sabreStatus by viewModel.sabreStatus.collectAsStateWithLifecycle()
    val serviceRunning by viewModel.serviceRunning.collectAsStateWithLifecycle()
    val drivingMode by viewModel.drivingEnvironmentMode.collectAsStateWithLifecycle()

    HeroTelemetryBanner(
        destinationName = activeDest?.name,
        navStatus = navStatus,
        unidenState = unidenState,
        sabreStatus = sabreStatus,
        serviceRunning = serviceRunning,
        drivingMode = drivingMode,
        onToggleService = {
            if (serviceRunning) viewModel.stopHudService() else viewModel.startHudService()
        }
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
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val isR8Primary = speedSource.speedSource == TelemetrySpeedSource.UNIDEN_R8
            Text(
                text = "SPEED: ${speedSource.speedSource.label.uppercase(Locale.US)}",
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = if (isR8Primary) colors.successAccent else colors.textSecondary
            )
            Text(
                text = "LIMIT: ${speedSource.speedLimitSource.label.uppercase(Locale.US)}",
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary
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
        shape = RoundedCornerShape(16.dp),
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
        shape = RoundedCornerShape(16.dp),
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
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val r8ThreatSummaryState by viewModel.r8ThreatSummaryState.collectAsStateWithLifecycle()

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (granted) {
            viewModel.startVoiceRecognition()
        }
    }

    CockpitQuickActionDock(
        isR8Connected = unidenState is UnidenConnectionState.Connected,
        isMuted = r8Muted,
        voiceState = voiceState,
        isAnalyzingR8 = r8ThreatSummaryState is ThreatSummaryStatus.Analyzing,
        onToggleMute = { viewModel.toggleMuteR8() },
        onUserMark = { viewModel.sendUserMarkR8() },
        onReportTrap = { viewModel.reportPoliceTrap() },
        onVoiceClick = {
            if (voiceState is VoiceListeningState.Listening) {
                viewModel.stopVoiceRecognition()
            } else if (recordAudioGranted) {
                viewModel.startVoiceRecognition()
            } else {
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onSummarizeR8 = { viewModel.requestR8ThreatSummary(speakResult = true) }
    )
}

@Composable
private fun CockpitEnforcementRiskSlot(viewModel: RadarHudViewModel) {
    val enforcementRisk by viewModel.enforcementRisk.collectAsStateWithLifecycle()
    EnforcementRiskGaugeCard(risk = enforcementRisk)
}

@Composable
private fun CockpitPredictiveHotspotSlot(
    viewModel: RadarHudViewModel,
    cluster: com.example.state.HeatMapCluster,
    distanceMiles: Double,
    onOpenHeatMap: () -> Unit
) {
    val muteRemainingMap by viewModel.alertMuteRemainingSecMap.collectAsStateWithLifecycle()
    val hotspotKey = "hotspot_${cluster.id}"
    val hotspotMuteSec = muteRemainingMap[hotspotKey] ?: 0
    PredictiveHotspotBanner(
        cluster = cluster,
        distanceMiles = distanceMiles,
        mutedRemainingSec = hotspotMuteSec,
        onTapToMute = { viewModel.muteAlertOnTap(hotspotKey, isRadar = false) },
        onOpenHeatMap = onOpenHeatMap
    )
}

@Composable
private fun CockpitRoadAlertItemSlot(
    viewModel: RadarHudViewModel,
    alert: RoadAlert
) {
    val muteRemainingMap by viewModel.alertMuteRemainingSecMap.collectAsStateWithLifecycle()
    val alertMuteSec = muteRemainingMap[alert.id] ?: 0
    RoadAlertItemCard(
        alert = alert,
        mutedRemainingSec = alertMuteSec,
        onTapToMute = { viewModel.muteAlertOnTap(alert.id, isRadar = false) },
        onVote = { vote -> viewModel.submitCrowdVote(alert.id, vote) }
    )
}

@Composable
private fun CockpitUnidenSectionSlot(
    viewModel: RadarHudViewModel,
    onOpenDevicesTab: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    val colors = RadarTheme.colors
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val activeAlert by viewModel.activeRadarAlert.collectAsStateWithLifecycle()
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val bogeyCount by viewModel.activeBogeyCount.collectAsStateWithLifecycle()
    val isInstantOn by viewModel.activeInstantOn.collectAsStateWithLifecycle()
    val suppressionReason by viewModel.activeAlertSuppressionReason.collectAsStateWithLifecycle()
    val unidenAutomation by viewModel.unidenAutomation.collectAsStateWithLifecycle()
    val instantMuteRemainingSec by viewModel.instantMuteRemainingSec.collectAsStateWithLifecycle()
    val muteRemainingMap by viewModel.alertMuteRemainingSecMap.collectAsStateWithLifecycle()

    val isR8Connected = unidenState is UnidenConnectionState.Connected
    val radarMuteKey = activeAlert?.let { "radar_${it.band.name}" }
    val activeRadarMuteSec = maxOf(
        instantMuteRemainingSec,
        radarMuteKey?.let { muteRemainingMap[it] } ?: 0
    )

    val r8BadgeText = when {
        activeAlert != null -> "${activeAlert!!.band.displayName} ${activeAlert!!.signalBars}/${activeAlert!!.maxBars}"
        isR8Connected -> if (r8Muted) "Muted" else "Armed"
        else -> "Standby"
    }
    val r8BadgeBg = when {
        activeAlert != null -> colors.dangerBg
        isR8Connected && r8Muted -> colors.warningBg
        isR8Connected -> colors.successBg
        else -> colors.accentContainer
    }
    val r8BadgeFg = when {
        activeAlert != null -> colors.onDanger
        isR8Connected && r8Muted -> colors.onWarning
        isR8Connected -> colors.onSuccess
        else -> colors.onAccentContainer
    }

    CollapsibleSectionCard(
        title = "Uniden R8 Telemetry",
        subtitle = if (activeAlert != null) "${activeAlert!!.band.displayName} ${activeAlert!!.formattedFrequency()}" else "Band monitor, lockouts & BLE diagnostics",
        icon = Icons.Default.Radar,
        badgeText = r8BadgeText,
        badgeColor = r8BadgeBg,
        badgeContentColor = r8BadgeFg,
        initiallyExpanded = activeAlert != null,
        testTag = "cockpit_section_r8"
    ) {
        UnidenTelemetryCard(
            connectionState = unidenState,
            activeAlert = activeAlert,
            isMuted = r8Muted,
            bogeyCount = bogeyCount,
            isInstantOn = isInstantOn,
            suppressionReason = suppressionReason,
            automationState = unidenAutomation,
            activeMuteRemainingSec = activeRadarMuteSec,
            onMuteActiveAlert = {
                activeAlert?.let { hit ->
                    viewModel.muteAlertOnTap("radar_${hit.band.name}", isRadar = true)
                }
            },
            onCycleR8Mode = { next -> viewModel.setManualR8SensitivityMode(next) },
            onLockoutActive = { viewModel.lockoutActiveAlert() },
            onOpenDevices = onOpenDevicesTab,
            onOpenDiagnostics = onOpenDiagnostics
        )
    }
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

    val tripSubtitle = if (activeDest != null) {
        "Routing to ${activeDest!!.name}"
    } else if (activeTrip.isActive) {
        String.format(Locale.US, "%.1f mi • Avg %d mph", activeTrip.distanceMiles, activeTrip.averageSpeedMph.toInt())
    } else {
        "Cruise Mode • No active route"
    }

    CollapsibleSectionCard(
        title = "Route & Trip Summary",
        subtitle = tripSubtitle,
        icon = Icons.Default.Route,
        initiallyExpanded = activeDest != null,
        testTag = "cockpit_section_trip"
    ) {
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
}

@Composable
private fun CockpitAiCopilotSectionSlot(
    viewModel: RadarHudViewModel,
    onOpenCopilot: () -> Unit
) {
    val recentR8Telemetry by viewModel.recentR8Telemetry.collectAsStateWithLifecycle()
    val r8ThreatSummaryState by viewModel.r8ThreatSummaryState.collectAsStateWithLifecycle()
    val aiBriefState by viewModel.aiBriefState.collectAsStateWithLifecycle()

    CollapsibleSectionCard(
        title = "AI Co-Pilot & Threat Brief",
        subtitle = "Live R8 threat triage, drive brief & telemetry Q&A",
        icon = Icons.Default.AutoAwesome,
        initiallyExpanded = false,
        testTag = "cockpit_section_copilot"
    ) {
        AiIntelligenceHubCard(
            recentAlertsCount = recentR8Telemetry.size,
            threatStatus = r8ThreatSummaryState,
            briefState = aiBriefState,
            onSummarizeR8 = { viewModel.requestR8ThreatSummary(speakResult = true) },
            onGenerateBrief = { viewModel.generateAiDriveBrief() },
            onSpeak = { text -> viewModel.speakAiBrief(text) }
        )
        OutlinedButton(
            onClick = onOpenCopilot,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("cockpit_open_copilot_button")
        ) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Open Full AI Co-Pilot Chat")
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
