package com.example.auto

import android.view.View
import androidx.car.app.CarToast
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Speed
import androidx.core.content.ContextCompat
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.HeatmapClusterEngine
import com.example.overlays.MachEHeadlightController
import com.example.service.AddressDisplayFormatter
import com.example.state.MysteryAnimationFrame
import com.example.state.RadarAppState
import com.example.state.ReactiveAvatarEffectsState
import com.example.state.ThreatSummaryStatus
import com.example.state.UnidenConnectionState
import com.example.state.VehicleAvatarModel
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Cohesive state-observation and telemetry wiring helper extracted from [RadarNavScreen].
 *
 * Collects [RadarAppState], [com.example.state.ActiveNavigationState],
 * [com.example.state.ActiveThreatUiState], database encounter/lockout flows, car hardware speed,
 * and LiveData feeds, updating shared screen state and dispatching to [RadarNavHudBinder] and
 * [RadarNavSurfaceController] with identical ordering and behavior.
 */
internal class RadarNavStateObserver(
    private val screen: RadarNavScreen
) {
    private data class OverlaySettingsKey(
        val showHeatmap: Boolean,
        val showSabreHeatmap: Boolean,
        val showWeather: Boolean,
        val showTraffic: Boolean,
        val showAircraft: Boolean,
        val showBreadcrumbs7Day: Boolean,
        val speedCameraAlertsEnabled: Boolean,
        val redLightCameraAlertsEnabled: Boolean,
        val showRoadControlsEnabled: Boolean = false
    )

    private var lastOverlaySettingsKey: OverlaySettingsKey? = null
    private var lastHeadingUpSetting: Boolean = RadarAppState.settings.value.mapHeadingUp
    private var lastVoiceToastState: VoiceListeningState? = null
    private var lastThreatSummaryToastAtMs: Long = 0L
    private var lastTrafficNoticeShown: String? = null
    private var carSpeedListenerRegistered: Boolean = false

    private val carHardwareSpeedListener = OnCarDataAvailableListener<Speed> { speed ->
        if (RadarAppState.isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isRunning.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return@OnCarDataAvailableListener
        }
        // Prefer head-unit displaySpeedMetersPerSecond (matches cluster/dash readout), falling back to rawSpeedMetersPerSecond.
        val vehicleSpeedMps = speed.displaySpeedMetersPerSecond.value?.toDouble()
            ?: speed.rawSpeedMetersPerSecond.value?.toDouble()
        if (vehicleSpeedMps != null && vehicleSpeedMps.isFinite() && vehicleSpeedMps >= 0.0) {
            val nowMs = System.currentTimeMillis()
            RadarAppState.updateCarHardwareSpeedMps(vehicleSpeedMps, updatedAtMs = nowMs)
            if (RadarAppState.playCompliantAaLayoutEnabled.value) {
                screen.hudBinder.syncAutoTelemetrySlotLayout()
                screen.hudBinder.updateTopRightAlertOverlay(syncBottomTicker = false)
                screen.invalidateTemplateIfChanged()
            }
        }
    }

    private data class FilteredEncounterEmission(
        val filtered: List<com.example.state.AlertEncounter>,
        val clusters: List<com.example.state.HeatMapCluster>,
        val filterKey: Pair<com.example.state.HeatmapFilterMode, Set<com.example.state.RadarBand>>,
        val mergedHasAny: Boolean
    )

    private var lastHeatmapFilterKey: Pair<com.example.state.HeatmapFilterMode, Set<com.example.state.RadarBand>>? = null
    private var hadNonEmptyRadarEncounters: Boolean = false

    internal fun startObserving() {
        registerCarHardwareSpeedListener()

        screen.screenScope.launch {
            combine(
                screen.alertDbRepository.rollingRadarEncountersFlow,
                screen.alertDbRepository.autoMuteZonesFlow,
                RadarAppState.heatmapFilterMode,
                RadarAppState.visibleHeatmapBands,
                RadarAppState.ephemeralSimulationEncounters
            ) { list, zones, mode, bands, ephemeralList ->
                val merged = if (ephemeralList.isEmpty()) list else (list + ephemeralList)
                val unmuted = AutoMuteIntelligenceEngine.filterUnmutedRadarEncounters(merged, zones)
                val filtered = HeatmapClusterEngine.filterEncounters(unmuted, mode, bands)
                val clusters = HeatmapClusterEngine.buildClusters(filtered).take(15)
                FilteredEncounterEmission(
                    filtered = filtered,
                    clusters = clusters,
                    filterKey = mode to bands,
                    mergedHasAny = merged.isNotEmpty()
                )
            }
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .collect { emission ->
                    val filterChanged = lastHeatmapFilterKey != null && lastHeatmapFilterKey != emission.filterKey
                    lastHeatmapFilterKey = emission.filterKey
                    val allowClear = emission.filtered.isEmpty() &&
                        (emission.mergedHasAny || hadNonEmptyRadarEncounters || filterChanged)
                    if (emission.filtered.isNotEmpty() || emission.mergedHasAny) {
                        hadNonEmptyRadarEncounters = true
                    }
                    screen.filteredEncounters = emission.filtered
                    screen.hotspotClusters = emission.clusters
                    screen.surfaceController.renderMapOverlays(
                        allowClearHeatmap = allowClear,
                        forceHeatmapCacheFlush = filterChanged
                    )
                    screen.hudBinder.updateHudOverlay()
                }
        }
        screen.screenScope.launch {
            combine(
                screen.alertDbRepository.rollingSabreHistoryFlow,
                screen.alertDbRepository.autoMuteZonesFlow
            ) { history, zones ->
                val unmuted = AutoMuteIntelligenceEngine.filterUnmutedSabreHistory(history, zones)
                Triple(unmuted, HeatmapClusterEngine.buildSabreZones(unmuted).take(15), zones.filter { it.enabled })
            }
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .collect { (unmuted, zones, activeLockouts) ->
                    screen.sabreHistoricalAlerts = unmuted
                    screen.sabreHeatZones = zones
                    screen.enabledAutoMuteZones = activeLockouts
                    screen.surfaceController.renderMapOverlays()
                    screen.hudBinder.updateHudOverlay()
                }
        }
        screen.screenScope.launch {
            RadarAppState.rawSabreAlerts.collect { raw ->
                screen.rawAlerts = raw
                screen.hudBinder.onSabreFeedUpdated(raw)
                screen.surfaceController.appendLiveSabreAlertsToHeatmap(raw)
                screen.surfaceController.renderSabreMarkers()
            }
        }
        screen.screenScope.launch {
            RadarAppState.sabreIpcDiagnostics.collect { diag ->
                screen.hudBinder.onSabreIpcResponse(diag)
            }
        }
        screen.screenScope.launch {
            var lastSeenRevision = RadarAppState.tomTomKeyRevision.value
            RadarAppState.tomTomKeyRevision.collect { rev ->
                if (rev != lastSeenRevision) {
                    lastSeenRevision = rev
                    screen.surfaceController.applyAutomaticMapStyle(forceKeyRefresh = true)
                    screen.surfaceController.renderMapOverlays()
                }
            }
        }
        screen.screenScope.launch {
            RadarAppState.routePoints.collect { points ->
                if (points.isEmpty()) {
                    screen.lastLiveTrailAnchorPoint = null
                }
                screen.routePoints = points
                screen.surfaceController.renderRouteCorridor()
                screen.surfaceController.renderBreadcrumbs7Day()
            }
        }
        screen.screenScope.launch {
            RadarAppState.threatRouteSegments.collect { segments ->
                screen.threatRouteSegments = segments
                screen.surfaceController.renderRouteCorridor()
            }
        }
        screen.screenScope.launch {
            RadarAppState.aircraftTargets.collect { targets ->
                screen.aircraftTargets = targets
                screen.surfaceController.renderAircraftMarkers()
            }
        }
        screen.screenScope.launch {
            RadarAppState.enforcementRisk.collect { risk ->
                screen.enforcementRisk = risk
                screen.hudBinder.updateTopCornerBadges()
                screen.hudBinder.updateHudOverlay()
            }
        }
        screen.screenScope.launch {
            RadarAppState.averageSpeedZone.collect { zone ->
                screen.averageSpeedZone = zone
                screen.hudBinder.updateTopCornerBadges()
            }
        }
        screen.screenScope.launch {
            RadarAppState.unidenAutomation.collect { autoState ->
                screen.unidenAutomation = autoState
                screen.hudBinder.updateHudOverlay()
            }
        }
        screen.screenScope.launch {
            RadarAppState.currentLocation.collect { loc ->
                if (loc != null) {
                    screen.surfaceController.updateVehiclePosition(loc)
                    screen.hudBinder.evaluateAndDismissStaleWazeBanners(loc)
                }
            }
        }
        screen.screenScope.launch {
            combine(
                RadarAppState.isSimulationLoopActive,
                com.example.service.SelfModeDriveReplayEngine.isRunning
            ) { loopActive, replayRunning ->
                loopActive || replayRunning
            }
                .distinctUntilChanged()
                .collect { simActive ->
                    if (simActive) {
                        screen.isMapPanned = false
                        screen.isInPanMode = false
                        screen.speedAutoZoomController.resumeAutoZoom()
                        screen.lastCameraCenterPoint = null
                        screen.interpolatedAvatarPoint = null
                        RadarAppState.currentLocation.value?.let { simLoc ->
                            if (simLoc.provider == com.example.service.SelfModeDriveReplayEngine.PROVIDER_SIMULATION_REPLAY) {
                                screen.surfaceController.updateVehiclePosition(simLoc)
                            }
                        }
                        screen.surfaceController.renderRouteCorridor()
                    }
                }
        }
        screen.screenScope.launch {
            RadarAppState.settings.collect { updated ->
                if (updated.mapHeadingUp != lastHeadingUpSetting) {
                    lastHeadingUpSetting = updated.mapHeadingUp
                    screen.surfaceController.applyMapOrientationForCurrentMode()
                }
                screen.hudBinder.updateTurnManeuverOverlay()
                screen.hudBinder.updateDrivingSessionOverlay()
                val overlayKey = OverlaySettingsKey(
                    showHeatmap = updated.showHeatmapLayer,
                    showSabreHeatmap = updated.showSabreHeatmapLayer,
                    showWeather = updated.showWeatherRadarLayer,
                    showTraffic = updated.showTrafficLayer,
                    showAircraft = updated.showAircraftLayer,
                    showBreadcrumbs7Day = updated.showBreadcrumbs7Day,
                    speedCameraAlertsEnabled = updated.speedCameraAlertsEnabled,
                    redLightCameraAlertsEnabled = updated.redLightCameraAlertsEnabled,
                    showRoadControlsEnabled = updated.showRoadControlsEnabled
                )
                if (overlayKey != lastOverlaySettingsKey) {
                    lastOverlaySettingsKey = overlayKey
                    screen.surfaceController.renderMapOverlays()
                    screen.surfaceController.renderBreadcrumbs7Day()
                    screen.surfaceController.renderTrafficCameras()
                    screen.surfaceController.renderRoadControlMarkers()
                    screen.surfaceController.renderAircraftMarkers()
                }
                screen.hudBinder.updateTopCornerBadges()
                screen.hudBinder.updateHudOverlay()
                screen.surfaceController.refreshVehicleMarkerHeadlights()
                syncClusterNavigation(forceUpdate = true)
                if (RadarAppState.playCompliantAaLayoutEnabled.value) {
                    screen.invalidateTemplateIfChanged()
                }
            }
        }
        // Re-evaluate local GPS sunrise/sunset headlight window every 2 minutes for dawn/dusk drives
        screen.screenScope.launch {
            while (isActive) {
                delay(MachEHeadlightController.SOLAR_REFRESH_INTERVAL_MS)
                screen.surfaceController.refreshVehicleMarkerHeadlights()
            }
        }
        // Re-evaluate weather-automated convertible top, rain-activated headlights, and Free-Drive ambient temp when ambient weather updates
        screen.screenScope.launch {
            RadarAppState.ambientWeather.collect { weather ->
                screen.ambientWeatherSnapshot = weather
                screen.surfaceController.refreshVehicleMarkerHeadlights()
                screen.hudBinder.updateTurnManeuverOverlay()
            }
        }
        screen.screenScope.launch {
            RadarAppState.activeNavigationState.collect { navState ->
                screen.activeNavigationState = navState
                screen.hudBinder.updateTurnManeuverOverlay()
                screen.hudBinder.updateTopCornerBadges()
                syncClusterNavigation()
                if (RadarAppState.playCompliantAaLayoutEnabled.value) {
                    screen.invalidateTemplateIfChanged()
                }
            }
        }
        // Lightweight Mystery (?), Bandit, Reactive Halo, Custom Theme, and Pit Wall Rain Light ticker running ONLY
        // when live frame animation, wet-track rain light, or active radar/police alert pulsing is required.
        screen.screenScope.launch {
            var wasAlertTickActive = false
            while (isActive) {
                val loc = RadarAppState.currentLocation.value
                val appearance = RadarAppState.settings.value.toVehicleAvatarAppearance()
                val alertFlashesAllowed = appearance.isAlertFlashesAllowed
                val hasLiveAlert = screen.surfaceController.resolveLiveMysteryAlertActive()
                val effectiveAlertPulseAllowed = alertFlashesAllowed && hasLiveAlert
                val banditOverrideActive =
                    RadarAppState.banditModeEnabled.value && RadarAppState.banditCarAvatarEnabled.value
                val liveSpeedMph = screen.surfaceController.resolveLiveVehicleSpeedMph(loc)
                val runtimeTheme = com.example.theme.RuntimeThemeResolver.current()
                val needsThemeFlash = com.example.theme.ThemeVehicleOverlayCompositor.needsAlertFlashTicker(
                    runtimeTheme = runtimeTheme,
                    hasLiveBogeyOrPoliceAlert = hasLiveAlert,
                    alertFlashesAllowed = alertFlashesAllowed
                )
                val isWetTrack = com.example.overlays.PitWallVehicleAvatarRenderer.isWetTrackActive(
                    RadarAppState.ambientWeather.value
                )
                val hasPitWallBogeyOrGhostTail = com.example.overlays.PitWallVehicleAvatarRenderer.hasActiveBogeyOrGhostTail(
                    activeRadarAlert = RadarAppState.activeRadarAlert.value,
                    bandDashboard = RadarAppState.bandDashboardState.value,
                    activeThreatUiState = screen.activeThreatUiState
                )
                val needsPitWallRainLight = com.example.overlays.PitWallVehicleAvatarRenderer.needsRainLightTicker(
                    runtimeTheme = runtimeTheme,
                    isWetTrack = isWetTrack,
                    hasActiveBogeyOrGhostTail = hasPitWallBogeyOrGhostTail,
                    alertFlashesAllowed = alertFlashesAllowed
                )
                val needsCoreTick = com.example.overlays.BanditAvatarRenderState.needsAlertFlashTicker(
                    banditModeEnabled = RadarAppState.banditModeEnabled.value,
                    banditCarAvatarEnabled = RadarAppState.banditCarAvatarEnabled.value,
                    banditAlertFlashesEnabled = RadarAppState.banditAlertFlashesEnabled.value,
                    hasLiveBogeyOrPoliceAlert = hasLiveAlert,
                    alertFlashesAllowed = alertFlashesAllowed
                ) || (
                    appearance.model == VehicleAvatarModel.MYSTERY &&
                        !banditOverrideActive &&
                        MysteryAnimationFrame.needsAnimationTicker(
                            appearance = appearance,
                            speedMph = liveSpeedMph,
                            hasLiveBogeyOrPoliceAlert = effectiveAlertPulseAllowed,
                            headlightsOn = screen.surfaceController.resolveVehicleHeadlightsOn(loc),
                            isPreviewCard = false
                        )
                    ) || ReactiveAvatarEffectsState.needsAnimationTicker(
                    appearance = appearance,
                    speedMph = liveSpeedMph,
                    hasLiveBogeyOrPoliceAlert = effectiveAlertPulseAllowed,
                    banditOverrideActive = banditOverrideActive
                )
                val needsTick = screen.isScreenStarted &&
                    screen.osmMapView != null &&
                    screen.vehicleMarker != null &&
                    (needsCoreTick || needsThemeFlash || needsPitWallRainLight)
                if (needsTick) {
                    wasAlertTickActive = true
                    val intervalMs = when {
                        needsCoreTick -> MysteryAnimationFrame.TICK_INTERVAL_MS
                        needsPitWallRainLight -> com.example.overlays.PitWallVehicleAvatarRenderer.rainLightTickerIntervalMs(
                            hasActiveBogeyOrGhostTail = hasPitWallBogeyOrGhostTail,
                            alertFlashesAllowed = alertFlashesAllowed
                        )
                        else -> com.example.theme.ThemeVehicleOverlayCompositor.alertFlashToggleIntervalMs(runtimeTheme)
                    }
                    delay(intervalMs)
                    if (needsCoreTick) {
                        screen.mysteryAnimationPhaseTick =
                            (screen.mysteryAnimationPhaseTick + 1) % MysteryAnimationFrame.PHASE_STEP_COUNT
                    }
                    screen.surfaceController.refreshVehicleMarkerHeadlights(location = RadarAppState.currentLocation.value)
                } else {
                    if (wasAlertTickActive || screen.mysteryAnimationPhaseTick != 0) {
                        wasAlertTickActive = false
                        screen.mysteryAnimationPhaseTick = 0
                        screen.surfaceController.refreshVehicleMarkerHeadlights(location = loc)
                    }
                    delay(450L)
                }
            }
        }
        // React immediately when the ephemeral Universal Theme Engine state, Pit Wall avatar config, or Bandit override changes
        screen.screenScope.launch {
            combine(
                RadarAppState.cockpitThemeState,
                RadarAppState.banditModeEnabled,
                RadarAppState.pitWallPreferences,
                RadarAppState.driverMode
            ) { themeState, banditOn, pitWallPrefs, mode ->
                com.example.theme.RuntimeThemeResolver.resolve(
                    driverMode = mode,
                    banditModeEnabled = banditOn,
                    themeState = themeState,
                    pitWallPreferences = pitWallPrefs
                ).signature
            }
                .distinctUntilChanged()
                .collect {
                    screen.hudBinder.updateDrivingSessionOverlay()
                    screen.hudBinder.updateHudOverlay()
                    screen.surfaceController.renderRouteCorridor()
                    screen.surfaceController.refreshVehicleMarkerHeadlights()
                }
        }
        screen.screenScope.launch {
            RadarAppState.activeTrip.collect { trip ->
                screen.activeTripTelemetry = trip
                screen.hudBinder.updateDrivingSessionOverlay()
            }
        }
        screen.screenScope.launch {
            while (isActive) {
                delay(1_000L)
                RadarAppState.enforceMuteExpirations()
                if (screen.activeFasterRouteOffer?.isExpired() == true) {
                    RadarAppState.dismissFasterRouteOffer()
                }
                if (screen.isScreenStarted && screen.osmMapView != null) {
                    if (screen.completedTripSummary == null && !screen.isRouteOverviewMode) {
                        screen.hudBinder.updateTurnManeuverOverlay()
                        screen.hudBinder.evaluateAndDismissStaleWazeBanners(RadarAppState.currentLocation.value)
                    }
                    if (screen.drivingSessionPanelView?.visibility == View.VISIBLE) {
                        screen.hudBinder.updateDrivingSessionOverlay()
                    }
                    if ((screen.activeThreatUiState.primaryThreat != null ||
                            screen.activeTopRightBanner != null ||
                            screen.activeTrackedBogeys.isNotEmpty() ||
                            screen.activeHotspotAlert != null) &&
                        (screen.topRightAlertView?.visibility == View.VISIBLE ||
                            screen.topLeftWazeHazardView?.visibility == View.VISIBLE ||
                            screen.playCompliantWazeAlertView?.visibility == View.VISIBLE ||
                            screen.hotspotCountdownAlertView?.visibility == View.VISIBLE)
                    ) {
                        screen.hudBinder.updateTopRightAlertOverlay()
                    }
                    if (screen.manualBleScanFeedbackUntilMs > 0L &&
                        System.currentTimeMillis() >= screen.manualBleScanFeedbackUntilMs
                    ) {
                        screen.manualBleScanFeedbackUntilMs = 0L
                        screen.hudBinder.updateHudOverlay()
                    }
                    if (screen.fasterRoutePromptView?.visibility == View.VISIBLE) {
                        screen.hudBinder.updateFasterRoutePromptOverlay()
                    }
                }
            }
        }
        screen.screenScope.launch {
            RadarAppState.mutedAlertDeadlines.collect {
                screen.hudBinder.updateTopRightAlertOverlay()
            }
        }
        screen.screenScope.launch {
            RadarAppState.activeDestination.collect {
                screen.hudBinder.updateTurnManeuverOverlay()
                screen.hudBinder.updateDrivingSessionOverlay()
                screen.hudBinder.updateTopCornerBadges()
                screen.hudBinder.updateFasterRoutePromptOverlay()
                screen.surfaceController.renderBreadcrumbs7Day()
                syncClusterNavigation(forceUpdate = true)
                screen.invalidateTemplateIfChanged()
            }
        }

        RadarAppState.breadcrumbs7DayLiveData.observe(screen) { segments ->
            if (segments.isEmpty()) {
                screen.lastLiveTrailAnchorPoint = null
            }
            screen.breadcrumbs7Day = segments
            screen.surfaceController.renderBreadcrumbs7Day()
        }
        RadarAppState.freeDriveLocationInfoLiveData.observe(screen) { info ->
            screen.freeDriveLocationInfo = info
            screen.hudBinder.updateTurnManeuverOverlay()
            screen.hudBinder.updateDrivingSessionOverlay()
        }
        RadarAppState.trafficCamerasLiveData.observe(screen) { cams ->
            screen.trafficCameras = cams
            screen.surfaceController.renderTrafficCameras()
        }
        RadarAppState.gpsLossMuteStateLiveData.observe(screen) { lossState ->
            screen.gpsLossMuteState = lossState
            screen.hudBinder.updateDrivingSessionOverlay()
            screen.hudBinder.updateHudOverlay()
        }
        RadarAppState.driverModeLiveData.observe(screen) { mode ->
            screen.driverMode = mode
            screen.hudBinder.updateTurnManeuverOverlay()
            screen.hudBinder.updateDrivingSessionOverlay()
            screen.hudBinder.updateTopRightAlertOverlay()
            screen.surfaceController.renderMapOverlays()
            screen.surfaceController.renderRouteCorridor()
            screen.surfaceController.refreshVehicleMarkerHeadlights()
            screen.hudBinder.updateHudOverlay()
            if (RadarAppState.playCompliantAaLayoutEnabled.value) {
                screen.invalidateTemplateIfChanged()
            }
        }
        RadarAppState.topHudFontScaleLiveData.observe(screen) {
            screen.hudBinder.refreshAllOverlayBounds()
            screen.hudBinder.updateTurnManeuverOverlay()
            screen.hudBinder.updateDrivingSessionOverlay()
            screen.hudBinder.updateTopRightAlertOverlay()
            screen.hudBinder.syncHudSafeZones()
        }
        RadarAppState.playCompliantAaLayoutEnabledLiveData.observe(screen) {
            screen.hudBinder.refreshAllOverlayBounds()
            screen.hudBinder.updateTurnManeuverOverlay()
            screen.hudBinder.updateDrivingSessionOverlay()
            screen.hudBinder.updateTopRightAlertOverlay()
            screen.hudBinder.updateRightActionRail()
            screen.hudBinder.updateHudOverlay()
            screen.hudBinder.syncHudSafeZones()
            screen.invalidateTemplateIfChanged()
            screen.invalidate()
        }
        RadarAppState.ambientWeatherLiveData.observe(screen) { weather ->
            screen.ambientWeatherSnapshot = weather
            screen.surfaceController.refreshVehicleMarkerHeadlights()
            screen.hudBinder.updateTurnManeuverOverlay()
        }
        RadarAppState.activeStandaloneLockoutCueLiveData.observe(screen) { cue ->
            screen.activeStandaloneLockoutCue = cue
            screen.hudBinder.updateDrivingSessionOverlay()
            screen.surfaceController.renderMapOverlays()
            screen.hudBinder.updateHudOverlay()
        }
        RadarAppState.telemetryGaugeStateLiveData.observe(screen) { state ->
            screen.telemetryGaugeState = state
            screen.hudBinder.updateHudOverlay()
        }

        RadarAppState.drivingEnvironmentModeLiveData.observe(screen) { mode ->
            screen.drivingEnvironmentMode = mode
            screen.hudBinder.updateTurnManeuverOverlay()
            screen.hudBinder.updateDrivingSessionOverlay()
            screen.hudBinder.updateHudOverlay()
            syncClusterNavigation()
            if (RadarAppState.playCompliantAaLayoutEnabled.value) {
                screen.invalidateTemplateIfChanged()
            }
        }
        RadarAppState.navStepPreviewLiveData.observe(screen) { preview ->
            screen.navStepPreview = preview
            screen.hudBinder.updateTurnManeuverOverlay()
            screen.hudBinder.updateDrivingSessionOverlay()
            screen.hudBinder.updateTopCornerBadges()
            syncClusterNavigation()
            screen.invalidateTemplateIfChanged()
        }
        RadarAppState.fasterRouteOfferLiveData.observe(screen) { offer ->
            screen.activeFasterRouteOffer = offer
            screen.hudBinder.updateFasterRoutePromptOverlay()
        }
        RadarAppState.activeThreatUiStateLiveData.observe(screen) { state ->
            screen.activeThreatUiState = state
            screen.enforcementRisk = state.enforcementRisk
            screen.hudBinder.updateTopRightAlertOverlay()
            screen.hudBinder.updateTopCornerBadges()
            screen.hudBinder.updateHudOverlay()
            screen.surfaceController.refreshVehicleMarkerHeadlights()
        }
        RadarAppState.activeHotspotAlertLiveData.observe(screen) { alert ->
            screen.activeHotspotAlert = alert
            screen.hudBinder.updateTopRightAlertOverlay()
            screen.hudBinder.updateHudOverlay()
        }
        RadarAppState.currentRoadNameLiveData.observe(screen) { road ->
            screen.currentRoadName = road
            screen.hudBinder.updateTurnManeuverOverlay()
            screen.hudBinder.updateDrivingSessionOverlay()
            screen.hudBinder.updateTopCornerBadges()
            syncClusterNavigation()
        }
        RadarAppState.trafficIncidentsLiveData.observe(screen) { incidents ->
            screen.trafficIncidents = incidents
            screen.surfaceController.renderIncidentMarkers()
            screen.hudBinder.updateTopCornerBadges()
        }
        RadarAppState.r8MutedLiveData.observe(screen) {
            screen.riskCircleBadgeView?.updateMuted(isMuted = screen.hudBinder.resolveRiskBadgeMutedState())
            screen.riskCircleBadgeView?.invalidate()
            screen.hudBinder.updateTopCornerBadges()
            screen.hudBinder.updateTopRightAlertOverlay(syncBottomTicker = false)
            screen.hudBinder.updateHudOverlay()
            screen.invalidateTemplateIfChanged()
        }
        RadarAppState.instantMuteUntilMsLiveData.observe(screen) {
            screen.riskCircleBadgeView?.updateMuted(isMuted = screen.hudBinder.resolveRiskBadgeMutedState())
            screen.riskCircleBadgeView?.invalidate()
            screen.hudBinder.updateTopCornerBadges()
            screen.hudBinder.updateTopRightAlertOverlay(syncBottomTicker = false)
            screen.hudBinder.updateHudOverlay()
            screen.invalidateTemplateIfChanged()
        }
        RadarAppState.deadReckoningStateLiveData.observe(screen) { dr ->
            screen.deadReckoningState = dr
            if (!dr.isActive) {
                screen.lastLiveTrailAnchorPoint = null
            }
            screen.surfaceController.refreshVehicleMarkerHeadlights()
            screen.surfaceController.renderBreadcrumbs7Day()
        }
        RadarAppState.deadReckoningPreviewPathLiveData.observe(screen) { previewPts ->
            screen.deadReckoningPreviewPath = previewPts
            val map = screen.osmMapView ?: return@observe
            val density = screen.carContext.resources.displayMetrics.density
            if (screen.overlayRenderer.renderDeadReckoningPreview(
                    map = map,
                    previewPoints = previewPts,
                    isDeadReckoningActive = screen.completedTripSummary == null && screen.deadReckoningState.isActive,
                    density = density
                )
            ) {
                screen.bringVehicleToFront(map)
                map.invalidate()
            }
        }
        RadarAppState.clusterHandedOffToExternalNavLiveData.observe(screen) { handedOff ->
            if (handedOff) {
                screen.clusterNavController.releaseForExternalNavigation()
            } else {
                syncClusterNavigation(forceUpdate = true)
            }
        }
        RadarAppState.activePersistentSabreBannerLiveData.observe(screen) { sabreBanner ->
            screen.activePersistentSabreBanner = sabreBanner
            if (sabreBanner == null) {
                if (screen.activeTopRightBanner?.isSabreAlert == true) {
                    screen.hudBinder.clearTopRightAlertBanner()
                }
            } else if (screen.activeThreatUiState.primaryThreat == null && screen.activeRadar == null) {
                screen.hudBinder.showTopRightAlertBanner(sabreBanner)
            }
        }
        RadarAppState.activeThreatEvent.observe(screen) { threat ->
            if (screen.activeThreatUiState.primaryThreat == null) {
                threat?.let { screen.hudBinder.showTopRightAlertBanner(it) }
            } else {
                screen.hudBinder.updateTopRightAlertOverlay()
            }
        }
        RadarAppState.filteredSabreAlertsLiveData.observe(screen) { alerts ->
            screen.aheadAlerts = alerts
            screen.surfaceController.appendLiveSabreAlertsToHeatmap(alerts)
            screen.surfaceController.renderSabreMarkers()
            screen.hudBinder.updateHudOverlay()
            screen.surfaceController.refreshVehicleMarkerHeadlights()
        }
        RadarAppState.activeRadarAlertLiveData.observe(screen) { alert ->
            screen.activeRadar = alert
            // Active in-progress alerts are intentionally held in AlertEncounterTracker until
            // session close at peak-signal GPS — never push raw per-tick telemetry into the heatmap.
            if (alert == null && screen.activeTopRightBanner?.isRadar == true) {
                val queuedSabre = screen.activePersistentSabreBanner
                if (queuedSabre != null) {
                    screen.hudBinder.showTopRightAlertBanner(queuedSabre)
                } else {
                    screen.hudBinder.clearTopRightAlertBanner()
                }
            }
            screen.hudBinder.updateTopRightAlertOverlay()
            screen.hudBinder.updateHudOverlay()
            screen.hudBinder.updateDrivingSessionOverlay()
            screen.surfaceController.refreshVehicleMarkerHeadlights()
        }
        RadarAppState.unidenConnectionStateLiveData.observe(screen) { state ->
            screen.unidenState = state
            if (state is UnidenConnectionState.Connected) {
                screen.manualBleScanFeedbackUntilMs = 0L
            }
            screen.hudBinder.updateTopRightAlertOverlay(syncBottomTicker = false)
            screen.hudBinder.updateHudOverlay()
            screen.invalidateTemplateIfChanged()
        }
        RadarAppState.currentSpeedMphLiveData.observe(screen) { mph ->
            screen.speedMph = mph
            screen.hudBinder.updateHudOverlay()
            if (RadarAppState.playCompliantAaLayoutEnabled.value) {
                screen.invalidateTemplateIfChanged()
            }
        }
        RadarAppState.speedLimitMphLiveData.observe(screen) { limit ->
            screen.speedLimitMph = resolveActiveSegmentLockedSpeedLimit(limit)
            screen.hudBinder.updateHudOverlay()
        }
        RadarAppState.carDarkModeLiveData.observe(screen) {
            screen.surfaceController.applyAutomaticMapStyle()
            screen.surfaceController.refreshVehicleMarkerHeadlights()
            screen.hudBinder.updateHudOverlay()
        }
        screen.screenScope.launch {
            RadarAppState.activeDetectorCapabilities.collect { capabilities ->
                screen.activeDetectorCapabilities = capabilities
                screen.detectorSupportsArrows = capabilities.supportsArrows
                screen.detectorShortName = capabilities.shortName
                screen.topRightAlertView?.applyCapabilities(capabilities)
                screen.hudBinder.updateTopRightAlertOverlay(syncBottomTicker = false)
                screen.hudBinder.updateHudOverlay()
                screen.invalidateTemplateIfChanged()
            }
        }
        screen.screenScope.launch {
            RadarAppState.activeNormalizedBogeys.collect { normalized ->
                screen.activeNormalizedBogeys = normalized
                screen.hudBinder.updateTopRightAlertOverlay(syncBottomTicker = false)
            }
        }
        screen.screenScope.launch {
            RadarAppState.activeBogeyCount.collect {
                screen.hudBinder.updateTopRightAlertOverlay(syncBottomTicker = false)
                screen.hudBinder.updateHudOverlay()
            }
        }
        screen.screenScope.launch {
            RadarAppState.activeTrackedBogeys.collect { bogeys ->
                screen.activeTrackedBogeys = bogeys
                screen.hudBinder.updateTopRightAlertOverlay(syncBottomTicker = false)
            }
        }
        screen.screenScope.launch {
            RadarAppState.activeVehicleProfile.collect {
                screen.surfaceController.refreshVehicleMarkerHeadlights()
                screen.surfaceController.renderSabreMarkers(forceRefresh = true)
                screen.surfaceController.renderIncidentMarkers(forceRefresh = true)
                screen.surfaceController.renderTrafficCameras()
                screen.surfaceController.renderRoadControlMarkers()
                syncClusterNavigation()
            }
        }
        screen.screenScope.launch {
            RadarAppState.dismissedSabreAlertIds.collect {
                screen.surfaceController.renderSabreMarkers()
                screen.surfaceController.renderIncidentMarkers()
                screen.hudBinder.updateTopRightAlertOverlay()
            }
        }
        screen.screenScope.launch {
            RadarAppState.isWzSabreInstalled.collect {
                screen.hudBinder.syncQuickReportButtonVisibility()
            }
        }
        screen.screenScope.launch {
            RadarAppState.upcomingRoadControls.collect {
                screen.surfaceController.renderRoadControlMarkers()
            }
        }
        screen.screenScope.launch {
            RadarAppState.banditModePreferences.collect {
                screen.hudBinder.updateHudOverlay()
                screen.surfaceController.refreshVehicleMarkerHeadlights()
            }
        }

        RadarAppState.mapStyleModeLiveData.observe(screen) {
            screen.surfaceController.applyAutomaticMapStyle()
            screen.hudBinder.updateHudOverlay()
            screen.invalidateTemplateIfChanged()
        }
        RadarAppState.mapViewThemeLiveData.observe(screen) {
            screen.surfaceController.applyAutomaticMapStyle()
            screen.hudBinder.updateHudOverlay()
            screen.invalidateTemplateIfChanged()
        }
        RadarAppState.voiceStateLiveData.observe(screen) { state ->
            screen.voiceState = state
            if (state != lastVoiceToastState) {
                lastVoiceToastState = state
                when (state) {
                    is VoiceListeningState.Executed -> {
                        CarToast.makeText(screen.carContext, state.feedback, CarToast.LENGTH_SHORT).show()
                    }
                    is VoiceListeningState.Error -> {
                        CarToast.makeText(screen.carContext, state.message, CarToast.LENGTH_LONG).show()
                    }
                    else -> Unit
                }
            }
            screen.hudBinder.updateHudOverlay()
            screen.invalidateTemplateIfChanged()
        }
        RadarAppState.r8ThreatSummaryLiveData.observe(screen) { status ->
            if (status is ThreatSummaryStatus.Ready &&
                status.summary.generatedAtMs > lastThreatSummaryToastAtMs
            ) {
                lastThreatSummaryToastAtMs = status.summary.generatedAtMs
                val badge = screen.activeDetectorCapabilities.shortName
                CarToast.makeText(
                    screen.carContext,
                    "$badge ${status.summary.threatLevel}: ${status.summary.headline}",
                    CarToast.LENGTH_SHORT
                ).show()
            }
        }
        RadarAppState.tripCompletedLiveData.observe(screen) { completed ->
            if (completed) {
                screen.clusterNavController.endTrip()
                val arrivalSummary = RadarAppState.completedTripSummary.value
                val toastText = if (arrivalSummary != null) {
                    "Destination reached • Trip Summary ready"
                } else {
                    "Trip finished • Auto will disconnect and exit on unplug"
                }
                CarToast.makeText(screen.carContext, toastText, CarToast.LENGTH_SHORT).show()
                screen.invalidateTemplateIfChanged()
            }
        }
        RadarAppState.completedTripSummaryLiveData.observe(screen) { summary ->
            val wasArrivalActive = screen.completedTripSummary != null
            screen.completedTripSummary = summary
            if (summary != null) {
                screen.clusterNavController.endTrip()
                screen.hudBinder.stopRouteOverviewAutoStartLoop()
                screen.isMapPanned = false
                screen.hudBinder.updateTripSummaryOverlay()
                screen.hudBinder.updateRouteOverviewOverlay()
                screen.surfaceController.refreshArrivalDebriefMapLayers()
                screen.osmMapView?.post { screen.surfaceController.frameArrivalFullRouteCamera(animate = !wasArrivalActive) }
            } else {
                screen.tripSummaryOverlay?.cancelAutoDismiss()
                screen.arrivalDebriefController.cancelCameraAnimation()
                screen.arrivalDebriefController.clearArrivalOverlays(screen.osmMapView)
                screen.lastFramedArrivalKey = null
                screen.lastStartedCountdownSummaryId = null
                if (wasArrivalActive) {
                    screen.lastLiveTrailAnchorPoint = null
                    screen.interpolatedAvatarPoint = null
                }
                screen.hudBinder.updateTripSummaryOverlay()
                screen.hudBinder.updateRouteOverviewOverlay()
                if (wasArrivalActive) {
                    screen.surfaceController.refreshArrivalDebriefMapLayers()
                    screen.surfaceController.handleRecenter()
                }
            }
            screen.invalidateTemplateIfChanged()
        }
        RadarAppState.routeOverviewPendingDestinationLiveData.observe(screen) { pendingDest ->
            val wasOverview = screen.routeOverviewPendingDestination != null
            screen.routeOverviewPendingDestination = pendingDest
            if (pendingDest != null) {
                screen.lastFramedOverviewSignature = null
                screen.isMapPanned = false
                screen.hudBinder.startRouteOverviewAutoStartLoop()
                screen.clusterNavController.endTrip()
            } else {
                screen.hudBinder.stopRouteOverviewAutoStartLoop()
                screen.surfaceController.clearRouteOverviewMapOverlays()
                if (wasOverview) {
                    screen.surfaceController.handleRecenter()
                }
            }
            screen.hudBinder.updateRouteOverviewOverlay()
            screen.surfaceController.renderRouteCorridor()
            screen.surfaceController.renderSabreMarkers()
            syncClusterNavigation(forceUpdate = true)
            screen.invalidateTemplateIfChanged()
        }
        RadarAppState.routeAlternativesLiveData.observe(screen) { alternatives ->
            screen.routeAlternatives = alternatives
            if (screen.isRouteOverviewMode) {
                screen.hudBinder.updateRouteOverviewOverlay()
                screen.surfaceController.renderRouteCorridor()
                screen.surfaceController.renderSabreMarkers()
            }
        }
        RadarAppState.selectedRouteIndexLiveData.observe(screen) { idx ->
            screen.selectedRouteIndex = idx
            if (screen.isRouteOverviewMode) {
                screen.hudBinder.updateRouteOverviewOverlay()
                screen.surfaceController.renderRouteCorridor()
            }
        }
        RadarAppState.routePoisLiveData.observe(screen) { pois ->
            screen.routePois = pois
            screen.surfaceController.renderPoiMarkers()
        }
        RadarAppState.activePitStopLiveData.observe(screen) { stop ->
            screen.activePitStop = stop
            screen.surfaceController.renderPoiMarkers()
        }
        RadarAppState.trafficSavingsNoticeLiveData.observe(screen) { notice ->
            if (!notice.isNullOrBlank() && notice != lastTrafficNoticeShown) {
                lastTrafficNoticeShown = notice
                CarToast.makeText(screen.carContext, notice, CarToast.LENGTH_LONG).show()
            }
        }
        RadarAppState.favoriteDestinationsLiveData.observe(screen) {
            if (!screen.startupDestinationChipsTracker.isLatchedDismissed) {
                screen.hudBinder.updateTurnManeuverOverlay()
            }
        }
        RadarAppState.favoriteEtasLiveData.observe(screen) {
            if (!screen.startupDestinationChipsTracker.isLatchedDismissed) {
                screen.hudBinder.updateTurnManeuverOverlay()
            }
        }
        RadarAppState.recentDestinationsLiveData.observe(screen) {
            if (!screen.startupDestinationChipsTracker.isLatchedDismissed) {
                screen.hudBinder.updateTurnManeuverOverlay()
            }
        }
    }

    internal fun registerCarHardwareSpeedListener() {
        if (carSpeedListenerRegistered) return
        try {
            val hardwareManager = screen.carContext.getCarService(CarHardwareManager::class.java)
            val mainExecutor = ContextCompat.getMainExecutor(screen.carContext)
            hardwareManager.carInfo.addSpeedListener(
                mainExecutor,
                carHardwareSpeedListener
            )
            carSpeedListenerRegistered = true
            if (screen.carContext.carAppApiLevel >= 3) {
                try {
                    hardwareManager.carInfo.fetchModel(mainExecutor) { model ->
                        val make = model.manufacturer.value
                        val modelName = model.name.value
                        val year = model.year.value
                        RadarAppState.updateCarHardwareModelInfo(
                            make = make,
                            model = modelName,
                            year = year
                        )
                    }
                } catch (e: SecurityException) {
                    RadarAppState.appendLog("AUTO-SPEED", "Car model info unavailable (permission): ${e.message}")
                } catch (e: IllegalStateException) {
                    RadarAppState.appendLog("AUTO-SPEED", "Car model info unavailable (state): ${e.message}")
                } catch (e: UnsupportedOperationException) {
                    RadarAppState.appendLog("AUTO-SPEED", "Car model info unsupported on head unit")
                } catch (_: Throwable) {
                    // Best-effort vehicle model lookup only
                }
            }
        } catch (e: SecurityException) {
            carSpeedListenerRegistered = false
            RadarAppState.appendLog("AUTO-SPEED", "CAR_SPEED denied by head unit; wheel-speed fallback disabled")
        } catch (e: IllegalStateException) {
            carSpeedListenerRegistered = false
            RadarAppState.appendLog("AUTO-SPEED", "CarHardwareManager unavailable in current state: ${e.message}")
        } catch (e: UnsupportedOperationException) {
            carSpeedListenerRegistered = false
            RadarAppState.appendLog("AUTO-SPEED", "CarHardware speed telemetry unsupported on head unit")
        } catch (t: Throwable) {
            carSpeedListenerRegistered = false
            RadarAppState.appendLog("AUTO-SPEED", "CarHardware speed listener skipped: ${t.javaClass.simpleName}")
        }
    }

    internal fun unregisterCarHardwareSpeedListener() {
        if (!carSpeedListenerRegistered) return
        carSpeedListenerRegistered = false
        try {
            val hardwareManager = screen.carContext.getCarService(CarHardwareManager::class.java)
            hardwareManager.carInfo.removeSpeedListener(carHardwareSpeedListener)
        } catch (_: SecurityException) {
            // Defensive no-op on tear-down
        } catch (_: IllegalStateException) {
            // Defensive no-op when CarContext is already destroyed
        } catch (_: UnsupportedOperationException) {
            // Defensive no-op on unsupported head units
        } catch (_: Throwable) {
            // Defensive no-op
        }
        RadarAppState.updateCarHardwareSpeedMps(null)
        RadarAppState.updateCarHardwareModelInfo(make = null, model = null, year = null)
    }

    internal fun syncClusterNavigation(
        speedMpsOverride: Double? = null,
        forceUpdate: Boolean = false
    ) {
        val loc = RadarAppState.currentLocation.value
        val speedMps = speedMpsOverride ?: when {
            loc != null && loc.hasSpeed() && loc.speed > 0f -> loc.speed.toDouble()
            screen.speedMph > 0.0 -> screen.speedMph / 2.23693629
            else -> 0.0
        }
        val currentSettings = RadarAppState.settings.value
        val activePlan = if (screen.isRouteOverviewMode) {
            null
        } else {
            screen.routeAlternatives.getOrNull(
                screen.selectedRouteIndex.coerceIn(0, (screen.routeAlternatives.size - 1).coerceAtLeast(0))
            )
        }
        val normalizedCurrentRoad = screen.currentRoadName
            ?.let { AddressDisplayFormatter.normalizeTriStateRoadName(it) }
            ?.takeIf { it.isNotBlank() }
            ?: screen.currentRoadName
        val normalizedStep = if (screen.isRouteOverviewMode) {
            null
        } else {
            screen.navStepPreview?.let { rawStep ->
                rawStep.copy(
                    instruction = AddressDisplayFormatter.normalizeNavigationInstruction(rawStep.instruction)
                        .ifBlank { rawStep.instruction },
                    roadName = AddressDisplayFormatter.normalizeTriStateRoadName(rawStep.roadName)
                        .ifBlank { rawStep.roadName },
                    nextStep = rawStep.nextStep?.let { next ->
                        next.copy(
                            instruction = AddressDisplayFormatter.normalizeNavigationInstruction(next.instruction)
                                .ifBlank { next.instruction },
                            roadName = AddressDisplayFormatter.normalizeTriStateRoadName(next.roadName)
                                .ifBlank { next.roadName }
                        )
                    }
                )
            }
        }
        screen.clusterNavController.syncState(
            destination = if (screen.isRouteOverviewMode) null else RadarAppState.activeDestination.value,
            step = normalizedStep,
            currentRoadName = normalizedCurrentRoad,
            currentSpeedMps = speedMps,
            drivingEnvironmentMode = screen.drivingEnvironmentMode,
            isTripCompleted = screen.completedTripSummary != null || RadarAppState.tripCompleted.value,
            isHandedOffToExternalNav = RadarAppState.clusterHandedOffToExternalNav.value,
            forceUpdate = forceUpdate,
            activeRoutePlan = activePlan,
            useMetricUnits = currentSettings.useMetricUnits
        )
    }

    internal fun handleClusterStopNavigation() {
        if (RadarAppState.isSimulationLoopActive.value ||
            RadarAppState.clusterHandedOffToExternalNav.value
        ) {
            return
        }
        RadarAppState.endActiveRouteEarly()
        CarToast.makeText(
            screen.carContext,
            "Route ended • Radar monitoring active",
            CarToast.LENGTH_SHORT
        ).show()
        screen.hudBinder.updateTurnManeuverOverlay()
        screen.hudBinder.updateTopCornerBadges()
        screen.hudBinder.updateFasterRoutePromptOverlay()
        screen.hudBinder.updateDrivingSessionOverlay()
        screen.invalidateTemplateIfChanged()
    }

    internal fun resolveActiveSegmentLockedSpeedLimit(rawLimitMph: Int?): Int? {
        val activeNav = RadarAppState.activeNavigationState.value
        val activeStep = activeNav.primaryStep
        val activePreview = activeNav.activeStepPreview ?: screen.navStepPreview
        val hasActiveRoute = activeNav.isActive || RadarAppState.activeDestination.value != null
        if (!hasActiveRoute) return rawLimitMph
        val activeRoadName = (activeStep?.roadName?.takeIf { it.isNotBlank() }
            ?: activePreview?.roadName?.takeIf { it.isNotBlank() }
            ?: RadarAppState.currentRoadName.value).orEmpty()
        val isSurfaceStreetSegment = when {
            activeStep != null -> !activeStep.isHighwayApproach
            activePreview != null -> !activePreview.isHighwayRoad
            else -> false
        }
        if (isSurfaceStreetSegment && (rawLimitMph == null || rawLimitMph >= 45)) {
            val loc = RadarAppState.currentLocation.value
            val currentBearing = loc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
            val locked = com.example.service.NavigatorHolder.resolveActiveRouteSegmentLockedSpeedLimitMph(
                candidateSpeedLimitMph = rawLimitMph,
                candidateRoadName = activeRoadName,
                activeStepRoadName = activeStep?.roadName ?: activePreview?.roadName,
                activeSegmentIsHighway = !isSurfaceStreetSegment,
                lateralDistanceMeters = 0.0,
                activeSegmentBearingDeg = currentBearing,
                candidateBearingDeg = currentBearing,
                fallbackSurfaceLimitMph = screen.speedLimitMph?.takeIf { it in 15..35 } ?: 25
            )
            return locked ?: 25
        }
        return rawLimitMph
    }
}
