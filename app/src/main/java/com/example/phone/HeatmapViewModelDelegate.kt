package com.example.phone

import android.content.Context
import com.example.db.AlertDatabaseRepository
import com.example.db.AlertHistoryEntity
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.ImportedTrafficCameraEntity
import com.example.db.LearnedRoadControlEntity
import com.example.db.ManualRoadControlAction
import com.example.db.RejectedSuggestionEntity
import com.example.db.TrafficCameraEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.AutoMuteSuggestion
import com.example.heatmap.ChartTimeWindow
import com.example.heatmap.HeatmapAlertGroup
import com.example.heatmap.HeatmapBackupCodec
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.HeatmapClusterSignature
import com.example.heatmap.HeatmapSpatialCluster
import com.example.heatmap.ImportedIntelPackRecord
import com.example.heatmap.ImportedIntelSuggestionRecord
import com.example.heatmap.IntelPackCodec
import com.example.heatmap.IntelPackDocument
import com.example.heatmap.IntelPackExportOptions
import com.example.heatmap.IntelPackImportOptions
import com.example.heatmap.IntelPackImportResult
import com.example.heatmap.IntelPackPreviewSummary
import com.example.heatmap.IntelRoadFilter
import com.example.heatmap.IntelSharePrefs
import com.example.heatmap.IntelTileCountSummary
import com.example.heatmap.MergeBackupPlan
import com.example.heatmap.RadarFrequencyChartEngine
import com.example.heatmap.RadarFrequencySeries
import com.example.lockout.LockoutEngine
import com.example.sabre.AheadFilter
import com.example.service.ConfirmedMrcdHotspotAnchor
import com.example.service.ExternalRoadControlNode
import com.example.service.RoadControlLearningEngine
import com.example.service.TrafficCameraRepository
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.CachedOsmRoadControl
import com.example.state.DemotedRlcPromotionEntry
import com.example.state.GeoLockoutRule
import com.example.state.HeatMapCluster
import com.example.state.HeatmapBandQuickFilter
import com.example.state.HeatmapFilterMode
import com.example.state.HeatmapRoadControlPin
import com.example.state.HeatmapTimeWindow
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarBandFilterGroup
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.TrafficCamera
import com.example.uniden.RadarSignalIntelligence
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

private data class DelegateHeatmapFilterConfig(
    val bandFilter: HeatmapBandQuickFilter,
    val timeWindow: HeatmapTimeWindow,
    val weakSignalThresholdTen: Int,
    val showMuted: Boolean
)

private data class RoadControlCoreInputs(
    val learnedEntities: List<LearnedRoadControlEntity>,
    val osmNodes: List<CachedOsmRoadControl>,
    val anchor: LatLngPoint?
)

private data class RoadControlCameraInputs(
    val cachedCameras: List<TrafficCamera>,
    val liveSabreAlerts: List<RoadAlert>,
    val rules: List<GeoLockoutRule>
)

private data class RoadControlPromotionInputs(
    val promotedRlcCameras: List<TrafficCamera>,
    val demotedEntries: List<DemotedRlcPromotionEntry>,
    val mrcdHotspots: List<ConfirmedMrcdHotspotAnchor>
)

private data class IntelExportBaseInputs(
    val alerts: List<AlertHistoryEntity>,
    val zones: List<AutoMuteZoneEntity>,
    val roadControls: List<LearnedRoadControlEntity>,
    val trafficCameras: List<TrafficCameraEntity>,
    val importedCameras: List<ImportedTrafficCameraEntity>
)

private data class FullRoadControlCacheSnapshot(
    val localPins: List<HeatmapRoadControlPin>,
    val unTombstonedOsmNodes: List<CachedOsmRoadControl>,
    val tombstones: List<LearnedRoadControlEntity>,
    val mergedCameras: List<TrafficCamera>,
    val rules: List<GeoLockoutRule>,
    val promotedRlcCameras: List<TrafficCamera> = emptyList(),
    val demotedEntries: List<DemotedRlcPromotionEntry> = emptyList(),
    val mrcdHotspots: List<ConfirmedMrcdHotspotAnchor> = emptyList()
)

/**
 * Cohesive delegate owning all Heatmap filter pipelines, spatial cluster projection,
 * auto-mute zone CRUD, suggestion handling, and JSON backup export/import for [RadarHudViewModel].
 */
internal class HeatmapViewModelDelegate(
    private val scope: CoroutineScope,
    private val alertDbRepository: AlertDatabaseRepository,
    private val settings: StateFlow<RadarHudSettings>,
    private val saveSettings: (RadarHudSettings) -> Unit,
    private val appContext: Context? = null
) {
    val autoMuteZones: StateFlow<List<AutoMuteZoneEntity>> = alertDbRepository.autoMuteZonesFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val rejectedSuggestions: StateFlow<List<RejectedSuggestionEntity>> = alertDbRepository.rejectedSuggestionsFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val alertEncounters: StateFlow<List<AlertEncounter>> = alertDbRepository.rollingRadarEncountersFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val activeRadarEncounters: StateFlow<List<AlertEncounter>> =
        combine(alertEncounters, autoMuteZones) { encounters, zones ->
            AutoMuteIntelligenceEngine.filterUnmutedRadarEncounters(encounters, zones)
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val filteredHeatmapEncounters: StateFlow<List<AlertEncounter>> =
        combine(
            activeRadarEncounters,
            RadarAppState.heatmapFilterMode,
            RadarAppState.visibleHeatmapBands
        ) { list, mode, bands ->
            HeatmapClusterEngine.filterEncounters(list, mode, bands)
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val heatmapClusters: StateFlow<List<HeatMapCluster>> =
        filteredHeatmapEncounters
            .map { filtered -> HeatmapClusterEngine.buildClusters(filtered) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val sabreHistoricalAlerts: StateFlow<List<SabreHistoricalAlert>> = alertDbRepository.rollingSabreHistoryFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val activeSabreHistory: StateFlow<List<SabreHistoricalAlert>> =
        combine(sabreHistoricalAlerts, autoMuteZones) { history, zones ->
            AutoMuteIntelligenceEngine.filterUnmutedSabreHistory(history, zones)
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _sabreEnforcementOnly = MutableStateFlow(false)
    val sabreEnforcementOnly: StateFlow<Boolean> = _sabreEnforcementOnly.asStateFlow()

    val filteredSabreHistory: StateFlow<List<SabreHistoricalAlert>> =
        combine(activeSabreHistory, _sabreEnforcementOnly) { list, enforcementOnly ->
            HeatmapClusterEngine.filterSabreHistory(list, enforcementOnly)
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val sabreHeatZones: StateFlow<List<SabreHeatZone>> =
        filteredSabreHistory
            .map { filtered -> HeatmapClusterEngine.buildSabreZones(filtered) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _heatmapTimeWindow = MutableStateFlow(HeatmapTimeWindow.DAYS_30)
    val heatmapTimeWindow: StateFlow<HeatmapTimeWindow> = _heatmapTimeWindow.asStateFlow()

    private val _heatmapBandQuickFilter = MutableStateFlow(HeatmapBandQuickFilter.ALL)
    val heatmapBandQuickFilter: StateFlow<HeatmapBandQuickFilter> = _heatmapBandQuickFilter.asStateFlow()

    private val _showMutedHeatmapAlerts = MutableStateFlow(false)
    val showMutedHeatmapAlerts: StateFlow<Boolean> = _showMutedHeatmapAlerts.asStateFlow()

    private val _showHeatmapCountCircles = MutableStateFlow(true)
    val showHeatmapCountCircles: StateFlow<Boolean> = _showHeatmapCountCircles.asStateFlow()

    private val _showMuteZonesOverlay = MutableStateFlow(true)
    val showMuteZonesOverlay: StateFlow<Boolean> = _showMuteZonesOverlay.asStateFlow()

    // OFF by default so the radar heatmap stays uncluttered until explicitly toggled ON
    private val _showRoadControlsOverlay = MutableStateFlow(false)
    val showRoadControlsOverlay: StateFlow<Boolean> = _showRoadControlsOverlay.asStateFlow()

    private val fullRoadControlCacheRef = AtomicReference<FullRoadControlCacheSnapshot?>(null)

    private val roadControlCoreInputs = combine(
        alertDbRepository.observeLearnedRoadControls(),
        RadarAppState.cachedOsmRoadControls,
        discreteRoadControlAnchor
    ) { learnedEntities, osmNodes, anchor ->
        RoadControlCoreInputs(
            learnedEntities = learnedEntities,
            osmNodes = osmNodes,
            anchor = anchor
        )
    }

    private val roadControlCameraInputs = combine(
        RadarAppState.trafficCameras,
        RadarAppState.rawSabreAlerts,
        alertDbRepository.geoLockoutRulesFlow
    ) { cachedCameras, liveSabreAlerts, rules ->
        RoadControlCameraInputs(
            cachedCameras = cachedCameras,
            liveSabreAlerts = liveSabreAlerts,
            rules = rules
        )
    }

    private val confirmedMrcdHotspots = combine(
        alertEncounters,
        autoMuteZones
    ) { encounters, zones ->
        RoadControlLearningEngine.clusterConfirmedMrcdHotspots(
            encounters = encounters,
            enabledAutoMuteZones = zones.filter { it.enabled }
        )
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    private val roadControlPromotionInputs = combine(
        RadarAppState.promotedRlcCameras,
        RadarAppState.demotedRlcPromotions,
        confirmedMrcdHotspots
    ) { promotedRlcCameras, demotedEntries, mrcdHotspots ->
        RoadControlPromotionInputs(
            promotedRlcCameras = promotedRlcCameras,
            demotedEntries = demotedEntries,
            mrcdHotspots = mrcdHotspots
        )
    }

    /**
     * Unified Heatmap Road Controls canvas list combining ALL active local Room overrides
     * (`USER_LOCKED` / `CONFIRMED`, excluding legacy passive `CANDIDATE` rows and tombstones —
     * NEVER counted against the 250-pin OSM cap) and up to [MAX_DISPLAY_OSM_ROAD_CONTROL_PINS]
     * nearest-first non-suppressed cached OSM/API nodes around the discrete viewport anchor.
     *
     * Any spot with `userDeleted == true` (or `DISMISSED`) is hidden and suppresses nearby
     * OSM/API nodes within `25.0 m`, while active local overrides cleanly replace nearby
     * OSM/API nodes within `25.0 m`.
     *
     * Also retains the full un-tombstoned cache snapshot in [fullRoadControlCacheRef] so 25 m
     * long-press resolution scans the complete cache rather than only the 250-pin map subset.
     */
    val heatmapRoadControlPins: StateFlow<List<HeatmapRoadControlPin>> =
        combine(
            roadControlCoreInputs,
            roadControlCameraInputs,
            roadControlPromotionInputs
        ) { core, camInputs, promoInputs ->
            val learnedEntities = core.learnedEntities
            val osmNodes = core.osmNodes
            val mergedCameras = TrafficCameraRepository.mergedCachedAndLiveCameras(
                cachedCameras = camInputs.cachedCameras,
                liveSabreAlerts = camInputs.liveSabreAlerts
            )
            val rules = camInputs.rules
            val promotedRlcCameras = promoInputs.promotedRlcCameras
            val demotedEntries = promoInputs.demotedEntries
            val mrcdHotspots = promoInputs.mrcdHotspots
            val suppressionRadius = RoadControlLearningEngine.TOMBSTONE_SUPPRESSION_RADIUS_METERS
            val overrideMatchRadius = RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
            val activeLearned = learnedEntities.filter { entity ->
                !AlertDatabaseRepository.isLegacyPassiveCandidate(entity) &&
                    RoadControlLearningEngine.isActiveLocalOverride(entity)
            }
            val tombstones = learnedEntities.filter { entity ->
                RoadControlLearningEngine.isTombstoneEntity(entity)
            }
            val localPins = ArrayList<HeatmapRoadControlPin>(activeLearned.size)
            activeLearned.forEach { entity ->
                val rawType = RoadControlType.fromStorageName(entity.controlType)
                val rlcCorroborated = !entity.userLocked &&
                    RoadControlLearningEngine.findCorroboratingRlcCamera(
                        lat = entity.latitude,
                        lng = entity.longitude,
                        cameras = mergedCameras
                    ) != null
                val effectiveType = if (rlcCorroborated) RoadControlType.TRAFFIC_LIGHT else rawType
                val effectiveStatus = if (rlcCorroborated) {
                    RoadControlStatus.CONFIRMED
                } else {
                    RoadControlStatus.fromStorageName(entity.status)
                }
                val coLocatedCam = if (effectiveType == RoadControlType.TRAFFIC_LIGHT) {
                    LockoutEngine.findCoLocatedRlcCamera(
                        lat = entity.latitude,
                        lng = entity.longitude,
                        cameras = mergedCameras
                    )
                } else {
                    null
                }
                val isMuted = coLocatedCam != null &&
                    LockoutEngine.findActiveLinkedRlcMrcdLockout(coLocatedCam, rules) != null
                val rawDistinctTrips = entity.distinctTripCount()
                val effectiveDistinctTrips = if (entity.stopCount == 0 && entity.passThroughCount == 0) {
                    rawDistinctTrips
                } else {
                    rawDistinctTrips.coerceAtLeast(1)
                }
                val rawPin = HeatmapRoadControlPin(
                    id = entity.id,
                    controlType = effectiveType,
                    latitude = entity.latitude,
                    longitude = entity.longitude,
                    roadName = entity.roadName.orEmpty(),
                    source = if (entity.userLocked) RoadControlSource.USER_LOCKED else RoadControlSource.LEARNED,
                    status = effectiveStatus,
                    stopCount = entity.stopCount,
                    passThroughCount = entity.passThroughCount,
                    distinctTripCount = effectiveDistinctTrips,
                    userLocked = entity.userLocked,
                    headingDeg = entity.headingDeg,
                    coLocatedCameraId = coLocatedCam?.id,
                    coLocatedCameraType = coLocatedCam?.type,
                    isRlcMrcdMuted = isMuted
                )
                localPins.add(
                    applyRlcPromotionProjection(
                        pin = rawPin,
                        promotedRlcCameras = promotedRlcCameras,
                        demotedEntries = demotedEntries,
                        mrcdHotspots = mrcdHotspots
                    )
                )
            }

            val eligibleOsmNodes = ArrayList<CachedOsmRoadControl>(osmNodes.size)
            for (i in osmNodes.indices) {
                val osm = osmNodes[i]
                if (!osm.latitude.isFinite() || !osm.longitude.isFinite()) continue
                val osmPt = LatLngPoint(osm.latitude, osm.longitude)
                val suppressedByTombstone = RoadControlLearningEngine.isSuppressedByTombstone(
                    latitude = osm.latitude,
                    longitude = osm.longitude,
                    localOverrides = tombstones,
                    suppressionRadiusMeters = suppressionRadius
                )
                if (suppressedByTombstone) continue
                val replacedByActiveOverride = activeLearned.any { entity ->
                    AheadFilter.haversineMeters(
                        osmPt,
                        LatLngPoint(entity.latitude, entity.longitude)
                    ) <= overrideMatchRadius
                }
                if (replacedByActiveOverride) continue
                eligibleOsmNodes.add(osm)
            }

            fullRoadControlCacheRef.set(
                FullRoadControlCacheSnapshot(
                    localPins = localPins,
                    unTombstonedOsmNodes = eligibleOsmNodes,
                    tombstones = tombstones,
                    mergedCameras = mergedCameras,
                    rules = rules,
                    promotedRlcCameras = promotedRlcCameras,
                    demotedEntries = demotedEntries,
                    mrcdHotspots = mrcdHotspots
                )
            )

            val effectiveAnchor = core.anchor ?: RadarAppState.currentLocation.value
                ?.takeIf { it.latitude.isFinite() && it.longitude.isFinite() }
                ?.let { LatLngPoint(it.latitude, it.longitude) }
            val nearestOsmNodes = capOsmRoadControlsNearestFirst(
                osmNodes = eligibleOsmNodes,
                anchor = effectiveAnchor,
                maxOsmPins = MAX_DISPLAY_OSM_ROAD_CONTROL_PINS
            )

            val displayOsmPins = ArrayList<HeatmapRoadControlPin>(nearestOsmNodes.size)
            for (i in nearestOsmNodes.indices) {
                val osm = nearestOsmNodes[i]
                val osmPt = LatLngPoint(osm.latitude, osm.longitude)
                val effectiveOsmType = if (
                    osm.controlType != RoadControlType.TRAFFIC_LIGHT &&
                    RoadControlLearningEngine.findCorroboratingRlcCamera(
                        lat = osm.latitude,
                        lng = osm.longitude,
                        cameras = mergedCameras
                    ) != null
                ) {
                    RoadControlType.TRAFFIC_LIGHT
                } else {
                    osm.controlType
                }
                val duplicateOsm = displayOsmPins.any { existing ->
                    existing.controlType == effectiveOsmType &&
                        AheadFilter.haversineMeters(
                            osmPt,
                            LatLngPoint(existing.latitude, existing.longitude)
                        ) <= 18.0
                }
                if (!duplicateOsm && displayOsmPins.size < MAX_DISPLAY_OSM_ROAD_CONTROL_PINS) {
                    val coLocatedCam = if (effectiveOsmType == RoadControlType.TRAFFIC_LIGHT) {
                        LockoutEngine.findCoLocatedRlcCamera(
                            lat = osm.latitude,
                            lng = osm.longitude,
                            cameras = mergedCameras
                        )
                    } else {
                        null
                    }
                    val isMuted = coLocatedCam != null &&
                        LockoutEngine.findActiveLinkedRlcMrcdLockout(coLocatedCam, rules) != null
                    val rawOsmPin = HeatmapRoadControlPin(
                        id = osm.id,
                        controlType = effectiveOsmType,
                        latitude = osm.latitude,
                        longitude = osm.longitude,
                        roadName = osm.roadName,
                        source = RoadControlSource.OSM,
                        status = RoadControlStatus.CONFIRMED,
                        stopCount = 0,
                        passThroughCount = 0,
                        distinctTripCount = 0,
                        userLocked = false,
                        headingDeg = null,
                        coLocatedCameraId = coLocatedCam?.id,
                        coLocatedCameraType = coLocatedCam?.type,
                        isRlcMrcdMuted = isMuted
                    )
                    displayOsmPins.add(
                        applyRlcPromotionProjection(
                            pin = rawOsmPin,
                            promotedRlcCameras = promotedRlcCameras,
                            demotedEntries = demotedEntries,
                            mrcdHotspots = mrcdHotspots
                        )
                    )
                }
            }

            val pins = ArrayList<HeatmapRoadControlPin>(localPins.size + displayOsmPins.size)
            pins.addAll(localPins)
            pins.addAll(displayOsmPins)
            pins
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    /**
     * Verified/Manual Road Controls list projection: strictly excludes legacy passive `CANDIDATE`
     * rows and raw cached OSM/API nodes (which stay canvas-only).
     */
    val verifiedManualRoadControlPins: StateFlow<List<HeatmapRoadControlPin>> =
        heatmapRoadControlPins
            .map { pins -> filterVerifiedManualRoadControlPins(pins) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val heatmapFilterConfig = combine(
        _heatmapBandQuickFilter,
        _heatmapTimeWindow,
        settings.map { it.heatmapWeakSignalThresholdTen }.distinctUntilChanged(),
        _showMutedHeatmapAlerts
    ) { bandFilter, timeWindow, weakThreshold, showMuted ->
        DelegateHeatmapFilterConfig(
            bandFilter = bandFilter,
            timeWindow = timeWindow,
            weakSignalThresholdTen = weakThreshold,
            showMuted = showMuted
        )
    }.distinctUntilChanged()

    val filteredDisplayRadarEncounters: StateFlow<List<AlertEncounter>> =
        combine(
            alertEncounters,
            autoMuteZones,
            heatmapFilterConfig
        ) { encounters, zones, cfg ->
            AutoMuteIntelligenceEngine.filterHeatmapDisplayEncounters(
                encounters = encounters,
                zones = zones,
                visibleBands = cfg.bandFilter.bands,
                timeWindow = cfg.timeWindow,
                weakSignalThresholdTen = cfg.weakSignalThresholdTen,
                showMuted = cfg.showMuted
            )
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val filteredDisplaySabreHistory: StateFlow<List<SabreHistoricalAlert>> =
        combine(
            sabreHistoricalAlerts,
            autoMuteZones,
            _heatmapTimeWindow,
            _showMutedHeatmapAlerts
        ) { history, zones, timeWindow, showMuted ->
            val cutoffMs = timeWindow.cutoffMs()
            val timeFiltered = if (cutoffMs > 0L) {
                history.filter { it.lastSeenMs >= cutoffMs }
            } else {
                history
            }
            if (showMuted) timeFiltered
            else AutoMuteIntelligenceEngine.filterUnmutedSabreHistory(timeFiltered, zones)
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val spatialHeatmapClusters: StateFlow<List<HeatmapSpatialCluster>> =
        combine(filteredDisplayRadarEncounters, autoMuteZones) { encounters, zones ->
            AutoMuteIntelligenceEngine.buildSpatialClusters(
                encounters = encounters,
                zones = zones
            )
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val heatmapAlertGroups: StateFlow<List<HeatmapAlertGroup>> =
        combine(
            filteredDisplayRadarEncounters,
            filteredDisplaySabreHistory,
            _heatmapBandQuickFilter
        ) { displayRadar, displaySabre, bandFilter ->
            AutoMuteIntelligenceEngine.buildUnifiedHeatmapGroups(
                radarEncounters = displayRadar,
                sabreAlerts = displaySabre,
                zones = emptyList(),
                includeRadar = true,
                includeSabre = true,
                visibleBands = bandFilter.bands,
                alreadyZoneFiltered = true
            )
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _intelSharePrefs = MutableStateFlow(
        IntelSharePrefs(
            contributorHandle = IntelPackCodec.ANONYMOUS_CONTRIBUTOR_HANDLE,
            exportAnonymously = false
        )
    )
    val intelSharePrefs: StateFlow<IntelSharePrefs> = _intelSharePrefs.asStateFlow()

    private val _selectedIntelExportTileIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedIntelExportTileIds: StateFlow<Set<String>> = _selectedIntelExportTileIds.asStateFlow()

    private val _intelExportRoadFilter = MutableStateFlow(IntelRoadFilter.ALL_ROADS)
    val intelExportRoadFilter: StateFlow<IntelRoadFilter> = _intelExportRoadFilter.asStateFlow()

    private val _importedIntelPacks = MutableStateFlow<List<ImportedIntelPackRecord>>(emptyList())
    val importedIntelPacks: StateFlow<List<ImportedIntelPackRecord>> = _importedIntelPacks.asStateFlow()

    private val _importedIntelSuggestions = MutableStateFlow<List<ImportedIntelSuggestionRecord>>(emptyList())
    val importedIntelSuggestions: StateFlow<List<ImportedIntelSuggestionRecord>> = _importedIntelSuggestions.asStateFlow()

    private val intelExportBaseInputs = combine(
        alertDbRepository.allAlertsFlow,
        autoMuteZones,
        alertDbRepository.observeLearnedRoadControls(),
        alertDbRepository.observeTrafficCameras(),
        alertDbRepository.observeImportedCameras()
    ) { alerts, zones, roadControls, trafficCameras, importedCameras ->
        IntelExportBaseInputs(
            alerts = alerts,
            zones = zones,
            roadControls = roadControls,
            trafficCameras = trafficCameras,
            importedCameras = importedCameras
        )
    }

    val exportableIntelTileSummaries: StateFlow<List<IntelTileCountSummary>> =
        combine(
            intelExportBaseInputs,
            _intelExportRoadFilter,
            RadarAppState.promotedRlcCameras
        ) { base, roadFilter, promotedRlcCameras ->
            AlertDatabaseRepository.computeIntelTileCountSummaries(
                alertHistory = base.alerts,
                autoMuteZones = base.zones,
                roadControls = base.roadControls,
                trafficCameras = base.trafficCameras,
                importedCameras = base.importedCameras,
                roadFilter = roadFilter,
                promotedRlcCameras = promotedRlcCameras
            )
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    init {
        refreshIntelShareState()
        loadPersistedDemotedRlcPromotionsIfEmpty()
    }

    private val localAutoMuteSuggestions: StateFlow<List<AutoMuteSuggestion>> =
        combine(
            alertEncounters,
            autoMuteZones,
            rejectedSuggestions,
            settings.map { it.heatmapWeakSignalThresholdTen }.distinctUntilChanged(),
            RadarAppState.trafficCameras
        ) { allRadar, zones, rejected, weakThreshold, cameras ->
            AutoMuteIntelligenceEngine.generateStaticLowValueSuggestions(
                radarEncounters = allRadar,
                activeZones = zones,
                rejectedSuggestions = rejected,
                weakSignalThresholdTen = weakThreshold,
                cachedCameras = cameras
            )
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val autoMuteSuggestions: StateFlow<List<AutoMuteSuggestion>> =
        combine(
            localAutoMuteSuggestions,
            _importedIntelSuggestions,
            autoMuteZones,
            rejectedSuggestions
        ) { local, imported, zones, rejected ->
            mergeImportedIntelSuggestions(
                localSuggestions = local,
                importedRecords = imported,
                activeZones = zones,
                rejectedSuggestions = rejected
            )
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val total30DayAlertsCount: StateFlow<Int> =
        combine(alertEncounters, sabreHistoricalAlerts) { r, s -> r.size + s.size }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), 0)

    private val _chartTimeWindow = MutableStateFlow(ChartTimeWindow.LAST_24H)
    val chartTimeWindow: StateFlow<ChartTimeWindow> = _chartTimeWindow.asStateFlow()

    val radarFrequencySeries: StateFlow<RadarFrequencySeries> =
        combine(
            alertEncounters,
            RadarAppState.recentR8Telemetry,
            _chartTimeWindow,
            RadarAppState.visibleHeatmapBands
        ) { encounters, telemetry, window, bands ->
            RadarFrequencyChartEngine.buildSeries(
                encounters = encounters,
                recentTelemetry = telemetry,
                window = window,
                visibleBands = bands
            )
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(
                scope,
                SharingStarted.WhileSubscribed(5_000L),
                RadarFrequencyChartEngine.buildSeries(emptyList(), emptyList(), ChartTimeWindow.LAST_24H)
            )

    val lockoutRules: StateFlow<List<GeoLockoutRule>> = alertDbRepository.geoLockoutRulesFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    fun setHeatmapFilterMode(mode: HeatmapFilterMode) = RadarAppState.updateHeatmapFilterMode(mode)
    fun toggleHeatmapBandGroup(group: RadarBandFilterGroup) = RadarAppState.toggleHeatmapBandGroup(group)
    fun setVisibleHeatmapBands(bands: Set<RadarBand>) = RadarAppState.setVisibleHeatmapBands(bands)
    fun setChartTimeWindow(window: ChartTimeWindow) { _chartTimeWindow.value = window }
    fun setHeatmapTimeWindow(window: HeatmapTimeWindow) { _heatmapTimeWindow.value = window }
    fun setHeatmapBandQuickFilter(filter: HeatmapBandQuickFilter) {
        _heatmapBandQuickFilter.value = filter
        RadarAppState.setVisibleHeatmapBands(filter.bands)
    }
    fun setShowMutedHeatmapAlerts(show: Boolean) { _showMutedHeatmapAlerts.value = show }
    fun setShowHeatmapCountCircles(show: Boolean) { _showHeatmapCountCircles.value = show }
    fun setShowMuteZonesOverlay(show: Boolean) { _showMuteZonesOverlay.value = show }
    fun setShowRoadControlsOverlay(show: Boolean) { _showRoadControlsOverlay.value = show }

    fun findActiveHeatmapRoadControlNear(
        latitude: Double,
        longitude: Double,
        radiusMeters: Double = RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
    ): HeatmapRoadControlPin? {
        val snapshot = fullRoadControlCacheRef.get()
        if (snapshot != null) {
            val resolved = findActiveRoadControlAcrossFullCache(
                localOverrides = snapshot.localPins,
                osmNodes = snapshot.unTombstonedOsmNodes,
                tombstones = snapshot.tombstones,
                lat = latitude,
                lon = longitude,
                radiusMeters = radiusMeters
            ) ?: return null
            if (resolved.source != RoadControlSource.OSM) return resolved
            val effectiveOsmType = if (
                resolved.controlType != RoadControlType.TRAFFIC_LIGHT &&
                RoadControlLearningEngine.findCorroboratingRlcCamera(
                    lat = resolved.latitude,
                    lng = resolved.longitude,
                    cameras = snapshot.mergedCameras
                ) != null
            ) {
                RoadControlType.TRAFFIC_LIGHT
            } else {
                resolved.controlType
            }
            val coLocatedCam = if (effectiveOsmType == RoadControlType.TRAFFIC_LIGHT) {
                LockoutEngine.findCoLocatedRlcCamera(
                    lat = resolved.latitude,
                    lng = resolved.longitude,
                    cameras = snapshot.mergedCameras
                )
            } else {
                null
            }
            val isMuted = coLocatedCam != null &&
                LockoutEngine.findActiveLinkedRlcMrcdLockout(coLocatedCam, snapshot.rules) != null
            return applyRlcPromotionProjection(
                pin = resolved.copy(
                    controlType = effectiveOsmType,
                    coLocatedCameraId = coLocatedCam?.id,
                    coLocatedCameraType = coLocatedCam?.type,
                    isRlcMrcdMuted = isMuted
                ),
                promotedRlcCameras = snapshot.promotedRlcCameras,
                demotedEntries = snapshot.demotedEntries,
                mrcdHotspots = snapshot.mrcdHotspots
            )
        }
        val currentPins = heatmapRoadControlPins.value
        val localOverrides = currentPins.filter { it.source != RoadControlSource.OSM }
        return findActiveRoadControlAcrossFullCache(
            localOverrides = localOverrides,
            osmNodes = RadarAppState.cachedOsmRoadControls.value,
            tombstones = emptyList(),
            lat = latitude,
            lon = longitude,
            radiusMeters = radiusMeters
        ) ?: findActiveHeatmapPinWithinRadius(
            pins = currentPins,
            lat = latitude,
            lon = longitude,
            radiusMeters = radiusMeters
        )
    }

    fun insertOrResolveHeatmapRoadControl(
        controlType: RoadControlType,
        latitude: Double,
        longitude: Double,
        roadName: String? = null,
        serviceRunning: Boolean,
        onResolvedPinId: (String) -> Unit = {}
    ) {
        if (!latitude.isFinite() || !longitude.isFinite()) return
        val existingPin = findActiveHeatmapRoadControlNear(
            latitude = latitude,
            longitude = longitude,
            radiusMeters = RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
        )
        if (existingPin != null) {
            onResolvedPinId(existingPin.id)
            return
        }
        val sanitizedRoadName = AlertDatabaseRepository.sanitizeManualRoadLabel(roadName, controlType)
        val approachHeadingDeg = RadarAppState.currentLocation.value
            ?.takeIf { it.hasBearing() && it.bearing.isFinite() }
            ?.bearing
            ?.toDouble()
        if (serviceRunning) {
            RadarAppState.requestInsertManualRoadControl(
                controlType = controlType,
                latitude = latitude,
                longitude = longitude,
                roadName = sanitizedRoadName,
                headingDeg = approachHeadingDeg
            )
            RadarAppState.appendLog(
                "ROAD CTRL",
                "Requested manual ${controlType.label} at $sanitizedRoadName"
            )
            scope.launch(Dispatchers.Default) {
                val resolvedEntity = withTimeoutOrNull(2_000L) {
                    alertDbRepository.observeLearnedRoadControls()
                        .map { entities ->
                            val targetPt = LatLngPoint(latitude, longitude)
                            entities
                                .filter { entity ->
                                    !AlertDatabaseRepository.isLegacyPassiveCandidate(entity) &&
                                        RoadControlLearningEngine.isActiveLocalOverride(entity)
                                }
                                .minByOrNull { entity ->
                                    AheadFilter.haversineMeters(
                                        targetPt,
                                        LatLngPoint(entity.latitude, entity.longitude)
                                    )
                                }
                                ?.takeIf { entity ->
                                    AheadFilter.haversineMeters(
                                        targetPt,
                                        LatLngPoint(entity.latitude, entity.longitude)
                                    ) <= RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
                                }
                        }
                        .firstOrNull { it != null }
                }
                if (resolvedEntity != null) {
                    withContext(Dispatchers.Main.immediate) {
                        onResolvedPinId(resolvedEntity.id)
                    }
                }
            }
        } else {
            scope.launch(Dispatchers.IO) {
                val resolution = runCatching {
                    alertDbRepository.insertOrResolveManualRoadControl(
                        controlType = controlType,
                        latitude = latitude,
                        longitude = longitude,
                        roadName = sanitizedRoadName,
                        headingDeg = approachHeadingDeg
                    )
                }.getOrNull()
                if (resolution != null) {
                    refreshInMemoryRoadControlsFromDb()
                    val actionLabel = when (resolution.action) {
                        ManualRoadControlAction.CREATED_NEW -> "Added manual"
                        ManualRoadControlAction.RESURRECTED_TOMBSTONE -> "Restored"
                        ManualRoadControlAction.MATCHED_EXISTING_ACTIVE -> "Selected existing"
                    }
                    RadarAppState.appendLog(
                        "ROAD CTRL",
                        "$actionLabel ${controlType.label} at ${resolution.entity.roadName.orEmpty().ifBlank { sanitizedRoadName }}"
                    )
                    withContext(Dispatchers.Main.immediate) {
                        onResolvedPinId(resolution.entity.id)
                    }
                }
            }
        }
    }

    fun switchHeatmapRoadControlType(pin: HeatmapRoadControlPin, serviceRunning: Boolean) {
        val nextType = pin.controlType.toggled()
        if (serviceRunning) {
            RadarAppState.requestSwitchRoadControlType(
                controlId = pin.id,
                targetType = nextType,
                latitude = pin.latitude,
                longitude = pin.longitude,
                roadName = pin.roadName
            )
        } else {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    alertDbRepository.switchRoadControlTypeAndLock(
                        id = pin.id,
                        targetControlType = nextType.name,
                        fallbackLatitude = pin.latitude,
                        fallbackLongitude = pin.longitude,
                        fallbackRoadName = pin.roadName
                    )
                    if (nextType == RoadControlType.STOP_SIGN) {
                        val mergedCameras = TrafficCameraRepository.mergedCachedAndLiveCameras(
                            cachedCameras = RadarAppState.trafficCameras.value,
                            liveSabreAlerts = RadarAppState.rawSabreAlerts.value
                        )
                        alertDbRepository.cleanupOrphanedRlcLockoutsForRoadControl(
                            lat = pin.latitude,
                            lng = pin.longitude,
                            cameras = mergedCameras
                        )
                    }
                    refreshInMemoryRoadControlsFromDb()
                }
            }
        }
        RadarAppState.appendLog(
            "ROAD CTRL",
            "Switched & locked ${pin.roadName.ifBlank { "intersection" }} to ${nextType.label}"
        )
    }

    fun confirmHeatmapRoadControl(pin: HeatmapRoadControlPin, serviceRunning: Boolean) {
        if (serviceRunning) {
            RadarAppState.requestConfirmRoadControl(
                controlId = pin.id,
                controlType = pin.controlType,
                latitude = pin.latitude,
                longitude = pin.longitude,
                roadName = pin.roadName
            )
        } else {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    alertDbRepository.confirmAndLockRoadControl(
                        id = pin.id,
                        fallbackControlType = pin.controlType.name,
                        fallbackLatitude = pin.latitude,
                        fallbackLongitude = pin.longitude,
                        fallbackRoadName = pin.roadName
                    )
                    refreshInMemoryRoadControlsFromDb()
                }
            }
        }
        RadarAppState.appendLog(
            "ROAD CTRL",
            "Confirmed & locked ${pin.controlType.label} at ${pin.roadName.ifBlank { "intersection" }}"
        )
    }

    fun deleteAndIgnoreHeatmapRoadControl(pin: HeatmapRoadControlPin, serviceRunning: Boolean) {
        if (serviceRunning) {
            RadarAppState.requestTombstoneRoadControl(
                controlId = pin.id,
                controlType = pin.controlType,
                latitude = pin.latitude,
                longitude = pin.longitude,
                roadName = pin.roadName
            )
        } else {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    alertDbRepository.tombstoneRoadControl(
                        id = pin.id,
                        fallbackControlType = pin.controlType.name,
                        fallbackLatitude = pin.latitude,
                        fallbackLongitude = pin.longitude,
                        fallbackRoadName = pin.roadName
                    )
                    val mergedCameras = TrafficCameraRepository.mergedCachedAndLiveCameras(
                        cachedCameras = RadarAppState.trafficCameras.value,
                        liveSabreAlerts = RadarAppState.rawSabreAlerts.value
                    )
                    alertDbRepository.cleanupOrphanedRlcLockoutsForRoadControl(
                        lat = pin.latitude,
                        lng = pin.longitude,
                        cameras = mergedCameras
                    )
                    refreshInMemoryRoadControlsFromDb()
                }
            }
        }
        RadarAppState.appendLog(
            "ROAD CTRL",
            "Ignored & tombstoned ${pin.controlType.label} at ${pin.roadName.ifBlank { "intersection" }}"
        )
    }

    private suspend fun refreshInMemoryRoadControlsFromDb() {
        runCatching {
            val refreshed = alertDbRepository.getLearnedRoadControlsSnapshot()
                .filterNot { AlertDatabaseRepository.isLegacyPassiveCandidate(it) }
                .map { RoadControlLearningEngine.toDomainModel(it) }
            RadarAppState.updateLearnedRoadControls(refreshed)
        }
    }

    fun setTrafficLightRlcMrcdLockout(
        pin: HeatmapRoadControlPin,
        enabled: Boolean,
        serviceRunning: Boolean
    ) {
        if (pin.controlType != RoadControlType.TRAFFIC_LIGHT) return
        val mergedCameras = TrafficCameraRepository.mergedCachedAndLiveCameras(
            cachedCameras = RadarAppState.trafficCameras.value,
            liveSabreAlerts = RadarAppState.rawSabreAlerts.value
        )
        val camera = pin.coLocatedCameraId?.let { targetId ->
            mergedCameras.firstOrNull { it.id == targetId && LockoutEngine.isRedLightOrCombinedCamera(it) }
        } ?: LockoutEngine.findCoLocatedRlcCameraForPin(pin, mergedCameras)
            ?: return

        val approachHeadingDeg = pin.headingDeg
            ?: RadarAppState.currentLocation.value
                ?.takeIf { it.hasBearing() && it.bearing.isFinite() }
                ?.bearing
                ?.toDouble()

        if (serviceRunning) {
            RadarAppState.requestSetTrafficLightRlcMrcdLockout(
                pin = pin,
                camera = camera,
                enabled = enabled,
                approachHeadingDeg = approachHeadingDeg
            )
        } else {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    alertDbRepository.setTrafficLightRlcMrcdLockout(
                        pin = pin,
                        camera = camera,
                        enabled = enabled,
                        approachHeadingDeg = approachHeadingDeg
                    )
                }
            }
        }
        RadarAppState.appendLog(
            "LOCKOUT",
            if (enabled) {
                "Muted co-located RLC & MRCD at ${pin.roadName.ifBlank { camera.roadName.ifBlank { "intersection" } }} (MRCD Confirmed)"
            } else {
                "Unmuted co-located RLC & MRCD at ${pin.roadName.ifBlank { camera.roadName.ifBlank { "intersection" } }}"
            }
        )
    }

    private fun demotedRlcPromotionsFile(filesDirOverride: File? = null): File? {
        val dir = filesDirOverride ?: appContext?.filesDir ?: return null
        return File(dir, RoadControlLearningEngine.DEMOTED_RLC_PROMOTIONS_FILENAME)
    }

    private fun loadPersistedDemotedRlcPromotionsIfEmpty() {
        val file = demotedRlcPromotionsFile() ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val persisted = RoadControlLearningEngine.loadDemotedRlcPromotions(file)
                if (persisted.isNotEmpty() && RadarAppState.demotedRlcPromotions.value.isEmpty()) {
                    RadarAppState.updateDemotedRlcPromotions(persisted)
                }
            }
        }
    }

    /**
     * Marks a traffic light as "Not a Camera", persisting the [DemotedRlcPromotionEntry] sidecar
     * atomically on [Dispatchers.IO] and updating [RadarAppState.demotedRlcPromotions] and
     * [RadarAppState.promotedRlcCameras] immediately so AA, Phone Nav, and Heatmap stay in lockstep.
     */
    fun demoteHeatmapRoadControlFromRlc(
        pin: HeatmapRoadControlPin,
        filesDirOverride: File? = null
    ) {
        if (!pin.latitude.isFinite() || !pin.longitude.isFinite()) return
        val nowMs = System.currentTimeMillis()
        val existing = RadarAppState.demotedRlcPromotions.value
        val filtered = existing.filterNot { entry ->
            entry.nodeId.trim() == pin.id.trim() ||
                (entry.latitude.isFinite() && entry.longitude.isFinite() &&
                    AheadFilter.haversineMeters(
                        LatLngPoint(pin.latitude, pin.longitude),
                        LatLngPoint(entry.latitude, entry.longitude)
                    ) <= RoadControlLearningEngine.IDEA01_DEMOTE_SUPPRESSION_RADIUS_METERS)
        }
        val updatedDemoted = filtered + DemotedRlcPromotionEntry(
            nodeId = pin.id,
            latitude = pin.latitude,
            longitude = pin.longitude,
            demotedAtMs = nowMs
        )
        RadarAppState.updateDemotedRlcPromotions(updatedDemoted)

        val remainingPromoted = RadarAppState.promotedRlcCameras.value.filterNot { cam ->
            val refId = cam.promotedFromRoadControlId ?: cam.id.removePrefix("idea01_rlc_")
            RoadControlLearningEngine.isDemotedRlcPromotion(
                nodeId = refId,
                lat = cam.lat,
                lon = cam.lng,
                demotedEntries = updatedDemoted
            )
        }
        if (remainingPromoted != RadarAppState.promotedRlcCameras.value) {
            RadarAppState.updatePromotedRlcCameras(remainingPromoted)
        }

        val targetFile = demotedRlcPromotionsFile(filesDirOverride)
        if (targetFile != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    RoadControlLearningEngine.saveDemotedRlcPromotions(targetFile, updatedDemoted)
                }
            }
        }
        RadarAppState.appendLog(
            "ROAD CTRL",
            "Demoted ${pin.roadName.ifBlank { "intersection" }} from MRCD Red-Light Camera"
        )
    }

    /**
     * Clears any demotion suppression for [pin], persisting the updated sidecar atomically on
     * [Dispatchers.IO] and immediately recomputing promoted RLC cameras so AA, Phone Nav, and
     * Heatmap restore in lockstep even when the foreground service is idle.
     */
    fun restoreHeatmapRoadControlToRlc(
        pin: HeatmapRoadControlPin,
        filesDirOverride: File? = null
    ) {
        if (!pin.latitude.isFinite() || !pin.longitude.isFinite()) return
        val existing = RadarAppState.demotedRlcPromotions.value
        val updatedDemoted = existing.filterNot { entry ->
            entry.nodeId.trim() == pin.id.trim() ||
                (entry.latitude.isFinite() && entry.longitude.isFinite() &&
                    AheadFilter.haversineMeters(
                        LatLngPoint(pin.latitude, pin.longitude),
                        LatLngPoint(entry.latitude, entry.longitude)
                    ) <= RoadControlLearningEngine.IDEA01_DEMOTE_SUPPRESSION_RADIUS_METERS)
        }
        RadarAppState.updateDemotedRlcPromotions(updatedDemoted)

        val targetFile = demotedRlcPromotionsFile(filesDirOverride)
        scope.launch(Dispatchers.IO) {
            if (targetFile != null) {
                runCatching {
                    RoadControlLearningEngine.saveDemotedRlcPromotions(targetFile, updatedDemoted)
                }
            }
            runCatching {
                val learnedControls = alertDbRepository.getLearnedRoadControlsSnapshot()
                val externalNodes = RadarAppState.cachedOsmRoadControls.value.map { cached ->
                    ExternalRoadControlNode(
                        id = cached.id,
                        controlType = cached.controlType,
                        latitude = cached.latitude,
                        longitude = cached.longitude,
                        roadName = cached.roadName
                    )
                }
                val encounters = alertEncounters.value
                val enabledZones = autoMuteZones.value.filter { it.enabled }
                val hotspots = RoadControlLearningEngine.clusterConfirmedMrcdHotspots(
                    encounters = encounters,
                    enabledAutoMuteZones = enabledZones
                )
                val resolvedControls = RoadControlLearningEngine.resolveEffectiveRoadControls(
                    externalNodes = externalNodes,
                    localOverrides = learnedControls,
                    trafficCameras = emptyList()
                )
                val nextPromoted = RoadControlLearningEngine.resolveIdea01PromotedRlcCameras(
                    resolvedControls = resolvedControls,
                    mrcdHotspots = hotspots,
                    demotedEntries = updatedDemoted
                )
                if (nextPromoted != RadarAppState.promotedRlcCameras.value) {
                    RadarAppState.updatePromotedRlcCameras(nextPromoted)
                }
            }
        }
        RadarAppState.appendLog(
            "ROAD CTRL",
            "Restored MRCD Red-Light Camera eligibility at ${pin.roadName.ifBlank { "intersection" }}"
        )
    }

    fun setHeatmapWeakSignalThreshold(thresholdTen: Int) {
        saveSettings(settings.value.copy(heatmapWeakSignalThresholdTen = thresholdTen.coerceIn(1, 4)))
    }
    fun toggleSabreEnforcementOnly() { _sabreEnforcementOnly.value = !_sabreEnforcementOnly.value }

    fun lockoutCluster(cluster: HeatMapCluster) {
        if (!LockoutEngine.isEligibleForAutoLockout(cluster.dominantBand)) {
            RadarAppState.appendLog("LOCKOUT", "Ka/Laser hotspots cannot be locked out for safety", isWarning = true)
            return
        }
        val clusterPt = com.example.state.LatLngPoint(cluster.centerLat, cluster.centerLng)
        val duplicate = lockoutRules.value.any { existing ->
            existing.band == cluster.dominantBand &&
                com.example.sabre.AheadFilter.haversineMeters(
                    clusterPt,
                    com.example.state.LatLngPoint(existing.lat, existing.lng)
                ) <= existing.radiusMeters &&
                (existing.frequencyGhz == null || cluster.dominantFrequencyGhz == null ||
                    com.example.uniden.RadarSignalIntelligence.frequenciesMatch(
                        existing.frequencyGhz,
                        cluster.dominantFrequencyGhz,
                        existing.frequencyToleranceGhz
                    ))
        }
        if (duplicate) {
            RadarAppState.appendLog("LOCKOUT", "Hotspot at ${cluster.roadName.ifBlank { "spot" }} is already locked out")
            return
        }
        scope.launch {
            alertDbRepository.saveGeoLockoutRule(
                GeoLockoutRule(
                    id = java.util.UUID.randomUUID().toString(),
                    lat = cluster.centerLat,
                    lng = cluster.centerLng,
                    band = cluster.dominantBand,
                    frequencyGhz = cluster.dominantFrequencyGhz,
                    roadName = cluster.roadName,
                    isAutoLearned = false,
                    passCount = cluster.encounterCount,
                    enabled = true
                ),
                origin = AutoMuteOrigin.MANUAL_HEATMAP
            )
            RadarAppState.appendLog("LOCKOUT", "Locked out ${cluster.dominantBand.displayName} at ${cluster.roadName}")
        }
    }

    fun createAutoMuteZoneFromGroup(
        group: HeatmapAlertGroup,
        radiusMeters: Double = group.suggestedRadiusMeters
    ): AutoMuteZoneEntity? {
        val zone = AutoMuteIntelligenceEngine.createZoneFromGroup(group, radiusMeters)
        if (zone == null) {
            RadarAppState.appendLog("AUTO-MUTE", "Ka and Laser alerts are protected and cannot be auto-muted", isWarning = true)
            return null
        }
        scope.launch {
            alertDbRepository.saveAutoMuteZone(zone)
            RadarAppState.appendLog(
                "AUTO-MUTE",
                "Saved auto-mute zone for ${group.primaryLabel} at ${group.roadName} (${radiusMeters.toInt()}m)"
            )
        }
        return zone
    }

    fun acceptAutoMuteSuggestion(suggestion: AutoMuteSuggestion): AutoMuteZoneEntity {
        val zone = AutoMuteIntelligenceEngine.createZoneFromSuggestion(suggestion)
        RadarAppState.removePendingMrcdCameraSuggestion(suggestion.id)
        RadarAppState.removePendingMrcdCameraSuggestion(suggestion.fingerprintKey)
        scope.launch {
            alertDbRepository.saveAutoMuteZone(zone)
            val remaining = withContext(Dispatchers.IO) {
                alertDbRepository.dismissImportedIntelSuggestion(suggestion.id)
                alertDbRepository.dismissImportedIntelSuggestion(suggestion.fingerprintKey)
            }
            _importedIntelSuggestions.value = remaining
            RadarAppState.appendLog(
                "AUTO-MUTE",
                "Accepted auto-mute suggestion for ${suggestion.band.displayName} at ${suggestion.roadName}"
            )
        }
        return zone
    }

    fun rejectAutoMuteSuggestion(suggestion: AutoMuteSuggestion) {
        val rejected = AutoMuteIntelligenceEngine.createRejectedFromSuggestion(suggestion)
        RadarAppState.removePendingMrcdCameraSuggestion(suggestion.id)
        RadarAppState.removePendingMrcdCameraSuggestion(suggestion.fingerprintKey)
        scope.launch {
            alertDbRepository.rejectSuggestion(rejected)
            val remaining = withContext(Dispatchers.IO) {
                alertDbRepository.dismissImportedIntelSuggestion(suggestion.id)
                alertDbRepository.dismissImportedIntelSuggestion(suggestion.fingerprintKey)
            }
            _importedIntelSuggestions.value = remaining
            RadarAppState.appendLog("AUTO-MUTE", "Rejected auto-mute suggestion at ${suggestion.roadName}")
        }
    }

    fun toggleAutoMuteZone(zoneId: String) {
        scope.launch { alertDbRepository.toggleAutoMuteZone(zoneId) }
    }

    fun deleteAutoMuteZone(zoneId: String) {
        scope.launch {
            alertDbRepository.deleteAutoMuteZone(zoneId)
            RadarAppState.appendLog("AUTO-MUTE", "Removed saved auto-mute zone")
        }
    }

    fun resetRejectedSuggestions() {
        scope.launch {
            alertDbRepository.clearRejectedSuggestions()
            RadarAppState.appendLog("AUTO-MUTE", "Restored previously rejected suggestions")
        }
    }

    fun muteClusterSignature(
        cluster: HeatmapSpatialCluster,
        signature: HeatmapClusterSignature,
        radiusMeters: Double = 180.0,
        matchHeading: Boolean = (signature.band == RadarBand.MRCD && signature.avgBearingDeg != null),
        headingToleranceDeg: Double = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
    ): AutoMuteZoneEntity? {
        val zone = AutoMuteIntelligenceEngine.createZoneFromSignature(
            cluster = cluster,
            signature = signature,
            radiusMeters = radiusMeters,
            matchHeading = matchHeading,
            headingToleranceDeg = headingToleranceDeg
        )
        if (zone == null) {
            RadarAppState.appendLog(
                "AUTO-MUTE",
                "Ka, Laser, and POP alerts are protected and cannot be muted",
                isWarning = true
            )
            return null
        }
        scope.launch {
            alertDbRepository.saveAutoMuteZone(zone)
            val headingNote = if (zone.matchHeading && zone.bearingDeg != null) {
                " (${AutoMuteIntelligenceEngine.formatCardinalHeading(zone.bearingDeg)} ±${zone.headingToleranceDeg.toInt()}°)"
            } else {
                " (Any dir)"
            }
            RadarAppState.appendLog(
                "AUTO-MUTE",
                "Muted ${signature.displayLabel} at ${cluster.roadName} (${zone.radiusMeters.toInt()}m)$headingNote"
            )
        }
        return zone
    }

    fun unmuteClusterSignature(signature: HeatmapClusterSignature) {
        val zone = signature.matchedZone ?: return
        scope.launch {
            alertDbRepository.deleteAutoMuteZone(zone.id)
            RadarAppState.appendLog("AUTO-MUTE", "Unmuted ${signature.displayLabel}")
        }
    }

    fun updateAutoMuteZoneHeadingMatch(
        zoneId: String,
        matchHeading: Boolean,
        headingToleranceDeg: Double = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
    ) {
        scope.launch {
            alertDbRepository.updateAutoMuteZoneHeadingMatch(zoneId, matchHeading, headingToleranceDeg)
            RadarAppState.appendLog(
                "AUTO-MUTE",
                if (matchHeading) "Updated mute zone to directional (±${headingToleranceDeg.toInt()}°)"
                else "Updated mute zone to any direction"
            )
        }
    }

    fun updateAutoMuteZoneRadius(zoneId: String, radiusMeters: Double) {
        scope.launch { alertDbRepository.updateAutoMuteZoneRadius(zoneId, radiusMeters) }
    }

    fun deleteEncounterById(alertId: String) {
        if (alertId.isBlank()) return
        scope.launch {
            alertDbRepository.deleteAlertById(alertId)
            RadarAppState.appendLog("DATABASE", "Deleted alert event from heatmap history")
        }
    }

    fun deleteClusterEncounters(alertIds: List<String>) {
        if (alertIds.isEmpty()) return
        scope.launch {
            val count = alertDbRepository.deleteAlertsByIds(alertIds)
            RadarAppState.appendLog("DATABASE", "Deleted $count event(s) from heatmap history")
        }
    }

    suspend fun exportHeatmapBackupJson(
        includeAutoLearnedAndCachedOsm: Boolean = false
    ): String {
        val snapshot = alertDbRepository.fetchBackupSnapshot(
            includeAutoLearnedAndCachedOsm = includeAutoLearnedAndCachedOsm
        )
        return HeatmapBackupCodec.encodeBackup(
            alerts = snapshot.alerts,
            zones = snapshot.autoMuteZones,
            rejected = snapshot.rejectedSuggestions,
            gpsLossMuteZones = snapshot.gpsLossMuteZones,
            learnedRoadControls = snapshot.learnedRoadControls,
            trafficCameras = snapshot.trafficCameras,
            importedTrafficCameras = snapshot.importedTrafficCameras,
            includeAutoLearnedAndCachedOsm = includeAutoLearnedAndCachedOsm
        )
    }

    suspend fun importHeatmapBackupJson(rawJson: String): Result<MergeBackupPlan> {
        val payload = HeatmapBackupCodec.decodeBackup(rawJson).getOrElse {
            return Result.failure(it)
        }
        return try {
            val baseline = alertDbRepository.fetchFullRestoreBaseline()
            val plan = HeatmapBackupCodec.planMergeAndDeduplicate(
                existingAlerts = baseline.alerts,
                existingZones = baseline.autoMuteZones,
                existingRejected = baseline.rejectedSuggestions,
                payload = payload,
                existingGpsLossZones = baseline.gpsLossMuteZones,
                existingRoadControls = baseline.learnedRoadControls,
                existingTrafficCameras = baseline.trafficCameras,
                existingImportedTrafficCameras = baseline.importedTrafficCameras
            )
            alertDbRepository.applyMergedBackupPlan(plan)
            refreshInMemoryStateAfterRestore(plan)
            if (plan.roadControlsMerged > 0) {
                val allLocal = alertDbRepository.getLearnedRoadControlsSnapshot()
                val mergedCameras = TrafficCameraRepository.mergedCachedAndLiveCameras(
                    cachedCameras = RadarAppState.trafficCameras.value,
                    liveSabreAlerts = RadarAppState.rawSabreAlerts.value
                )
                val orphanTargets = selectOrphanedRlcCleanupTargetsAfterImport(
                    importedRoadControls = plan.roadControlsToUpsert,
                    allLocalRoadControls = allLocal,
                    cachedOsmRoadControls = RadarAppState.cachedOsmRoadControls.value,
                    mergedCameras = mergedCameras
                )
                var removedCount = 0
                for (target in orphanTargets) {
                    removedCount += alertDbRepository.cleanupOrphanedRlcLockoutsForRoadControl(
                        lat = target.lat,
                        lng = target.lng,
                        cameras = mergedCameras
                    )
                }
                if (removedCount > 0) {
                    RadarAppState.appendLog(
                        "LOCKOUT",
                        "Cleaned up $removedCount orphaned RLC/MRCD lockout(s) after backup restore"
                    )
                }
            }
            RadarAppState.appendLog("BACKUP", plan.summaryMessage())
            Result.success(plan)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    private suspend fun refreshInMemoryStateAfterRestore(plan: MergeBackupPlan) {
        if (plan.gpsLossZonesAdded > 0) {
            val refreshedGpsLoss = alertDbRepository.getAllGpsLossMuteZonesSnapshot()
                .map { it.toModel() }
            RadarAppState.updateGpsLossZones(refreshedGpsLoss)
        }
        if (plan.roadControlsMerged > 0) {
            val partition = RoadControlLearningEngine.partitionManualRoadControlOverrides(
                alertDbRepository.getLearnedRoadControlsSnapshot()
            )
            val refreshedControls = (partition.activeOverrides + partition.tombstones)
                .map { RoadControlLearningEngine.toDomainModel(it) }
            RadarAppState.updateLearnedRoadControls(refreshedControls)
        }
        if (plan.trafficCamerasAdded > 0) {
            val baseCameras = alertDbRepository.getAllTrafficCamerasSnapshot()
                .map { it.toModel() }
            val importedCameras = alertDbRepository.getImportedCameras()
                .map { it.toTrafficCamera() }
            val nonSabreBase = baseCameras.filterNot { it.source.equals("SABRE", ignoreCase = true) }
            val sabreAndImported = baseCameras.filter { it.source.equals("SABRE", ignoreCase = true) } +
                importedCameras
            val mergedCameras = TrafficCameraRepository.deduplicateCameras(
                overpassCameras = nonSabreBase,
                sabreCameras = sabreAndImported
            )
            RadarAppState.updateTrafficCameras(mergedCameras)
        }
    }

    // -------------------------------------------------------------------------
    // Share Intel Mode (Tile Selection, Prefs, Export, Preview, Import, Remove)
    // -------------------------------------------------------------------------

    fun refreshIntelShareState(filesDir: File? = null) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                _intelSharePrefs.value = alertDbRepository.loadIntelSharePrefs(filesDir)
                _importedIntelPacks.value = alertDbRepository.loadImportedIntelPacks(filesDir)
                _importedIntelSuggestions.value = alertDbRepository.loadImportedIntelSuggestions(filesDir)
            }
        }
    }

    fun toggleIntelExportTile(tileId: String): Boolean {
        val normalized = IntelPackCodec.parseTileId(tileId)?.tileId ?: return false
        val current = _selectedIntelExportTileIds.value
        val updated = toggleIntelExportTileInSet(current, normalized, IntelPackCodec.MAX_SELECTED_TILES)
        if (updated == current) return false
        _selectedIntelExportTileIds.value = updated
        return true
    }

    fun setSelectedIntelExportTiles(tileIds: Collection<String>) {
        _selectedIntelExportTileIds.value = IntelPackCodec.normalizeSelectedTileIds(tileIds).toSet()
    }

    fun clearSelectedIntelExportTiles() {
        _selectedIntelExportTileIds.value = emptySet()
    }

    fun setIntelExportRoadFilter(filter: IntelRoadFilter) {
        _intelExportRoadFilter.value = filter
    }

    fun dropIntelExportTiles(tileIdsToDrop: Set<String>) {
        if (tileIdsToDrop.isEmpty()) return
        val normalizedDrop = tileIdsToDrop.mapNotNull { IntelPackCodec.parseTileId(it)?.tileId }.toSet()
        val dropSet = if (normalizedDrop.isNotEmpty()) normalizedDrop + tileIdsToDrop else tileIdsToDrop
        _selectedIntelExportTileIds.value = _selectedIntelExportTileIds.value - dropSet
    }

    fun updateIntelContributorHandle(rawHandle: String, filesDir: File? = null): IntelSharePrefs {
        val current = _intelSharePrefs.value
        val updated = current.copy(
            contributorHandle = IntelPackCodec.sanitizeContributorHandle(
                raw = rawHandle,
                fallback = current.contributorHandle.ifBlank { IntelPackCodec.generateScoutHandle() }
            )
        )
        _intelSharePrefs.value = updated
        scope.launch(Dispatchers.IO) {
            alertDbRepository.saveIntelSharePrefs(updated, filesDir)
        }
        return updated
    }

    fun regenerateIntelScoutHandle(filesDir: File? = null): IntelSharePrefs {
        val updated = _intelSharePrefs.value.copy(
            contributorHandle = IntelPackCodec.generateScoutHandle()
        )
        _intelSharePrefs.value = updated
        scope.launch(Dispatchers.IO) {
            alertDbRepository.saveIntelSharePrefs(updated, filesDir)
        }
        return updated
    }

    fun setIntelExportAnonymously(anonymous: Boolean, filesDir: File? = null): IntelSharePrefs {
        val updated = _intelSharePrefs.value.copy(exportAnonymously = anonymous)
        _intelSharePrefs.value = updated
        scope.launch(Dispatchers.IO) {
            alertDbRepository.saveIntelSharePrefs(updated, filesDir)
        }
        return updated
    }

    suspend fun exportIntelPackJson(
        options: IntelPackExportOptions
    ): Result<Pair<IntelPackDocument, String>> {
        return try {
            val resolvedTileIds = if (options.selectedTileIds.isEmpty()) {
                _selectedIntelExportTileIds.value
            } else {
                options.selectedTileIds
            }
            val effectiveOptions = options.copy(
                selectedTileIds = IntelPackCodec.normalizeSelectedTileIds(resolvedTileIds).toSet(),
                roadFilter = options.roadFilter
            )
            val result = alertDbRepository.exportIntelPackJson(
                options = effectiveOptions,
                promotedRlcCameras = RadarAppState.promotedRlcCameras.value
            )
            val summary = IntelPackCodec.summarizePack(result.first)
            RadarAppState.appendLog(
                "INTEL PACK",
                "Exported ${summary.totalItemCount} item(s) across ${summary.tileCount} tile(s) as ${summary.contributorHandle}"
            )
            Result.success(result)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    fun previewIntelPackJson(
        rawJson: String
    ): Result<Pair<IntelPackDocument, IntelPackPreviewSummary>> {
        return IntelPackCodec.decodePackJson(rawJson).map { doc ->
            doc to IntelPackCodec.summarizePack(doc)
        }
    }

    suspend fun importIntelPackJson(
        rawJson: String,
        options: IntelPackImportOptions = IntelPackImportOptions(),
        filesDir: File? = null
    ): Result<IntelPackImportResult> {
        val doc = IntelPackCodec.decodePackJson(rawJson).getOrElse {
            return Result.failure(it)
        }
        return try {
            val result = alertDbRepository.importIntelPack(
                document = doc,
                options = options,
                filesDir = filesDir
            )
            withContext(Dispatchers.IO) {
                _importedIntelPacks.value = alertDbRepository.loadImportedIntelPacks(filesDir)
                _importedIntelSuggestions.value = alertDbRepository.loadImportedIntelSuggestions(filesDir)
            }
            refreshInMemoryStateAfterIntelChange(
                refreshRoadControls = result.roadControlsImported > 0 || result.overwrittenCount > 0,
                refreshCameras = result.camerasImported > 0 || result.overwrittenCount > 0
            )
            RadarAppState.appendLog("INTEL PACK", result.summaryMessage())
            Result.success(result)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    suspend fun removeImportedIntelPack(
        packId: String,
        filesDir: File? = null
    ): Result<ImportedIntelPackRecord?> {
        return try {
            val removed = alertDbRepository.removeImportedIntelPack(
                packId = packId,
                filesDir = filesDir
            )
            withContext(Dispatchers.IO) {
                _importedIntelPacks.value = alertDbRepository.loadImportedIntelPacks(filesDir)
                _importedIntelSuggestions.value = alertDbRepository.loadImportedIntelSuggestions(filesDir)
            }
            if (removed != null) {
                refreshInMemoryStateAfterIntelChange(
                    refreshRoadControls = removed.importedRoadControlIds.isNotEmpty(),
                    refreshCameras = removed.importedCameraIds.isNotEmpty()
                )
                RadarAppState.appendLog(
                    "INTEL PACK",
                    "Removed imported Intel Pack from ${removed.contributorHandle} (${removed.tileIds.size} tile(s))"
                )
            }
            Result.success(removed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    private suspend fun refreshInMemoryStateAfterIntelChange(
        refreshRoadControls: Boolean,
        refreshCameras: Boolean
    ) {
        if (refreshRoadControls) {
            val partition = RoadControlLearningEngine.partitionManualRoadControlOverrides(
                alertDbRepository.getLearnedRoadControlsSnapshot()
            )
            val refreshedControls = (partition.activeOverrides + partition.tombstones)
                .map { RoadControlLearningEngine.toDomainModel(it) }
            RadarAppState.updateLearnedRoadControls(refreshedControls)
        }
        if (refreshCameras) {
            val baseCameras = alertDbRepository.getAllTrafficCamerasSnapshot()
                .map { it.toModel() }
            val importedCameras = alertDbRepository.getImportedCameras()
                .map { it.toTrafficCamera() }
            val nonSabreBase = baseCameras.filterNot { it.source.equals("SABRE", ignoreCase = true) }
            val sabreAndImported = baseCameras.filter { it.source.equals("SABRE", ignoreCase = true) } +
                importedCameras
            val mergedCameras = TrafficCameraRepository.deduplicateCameras(
                overpassCameras = nonSabreBase,
                sabreCameras = sabreAndImported
            )
            RadarAppState.updateTrafficCameras(mergedCameras)
        }
    }

    fun pruneExpired30DayHistory() {
        scope.launch { alertDbRepository.pruneExpiredAlerts(force = true) }
    }

    fun clearAllAlertHistory() {
        scope.launch {
            alertDbRepository.clearAllAlerts()
            RadarAppState.appendLog("DATABASE", "Cleared alert history database")
        }
    }

    fun clearAllLockoutRules() {
        scope.launch {
            alertDbRepository.clearAllAutoMuteZones()
            RadarAppState.appendLog("LOCKOUT", "Cleared all remembered auto-mute zones")
        }
    }

    fun clearEncounters() {
        scope.launch { alertDbRepository.clearRadarAlerts() }
    }

    fun clearSabreHistory() {
        scope.launch {
            alertDbRepository.clearSabreAlerts()
            RadarAppState.appendLog("SABRE HEAT", "Cleared historical SABRE alert zones")
        }
    }

    companion object {
        const val MAX_DISPLAY_OSM_ROAD_CONTROL_PINS: Int = 250

        private val _discreteRoadControlAnchor = MutableStateFlow<LatLngPoint?>(null)
        internal val discreteRoadControlAnchor: StateFlow<LatLngPoint?> =
            _discreteRoadControlAnchor.asStateFlow()

        /**
         * Updates the discrete Heatmap road-control anchor from discrete events only
         * (first GPS fix, list-to-map focus tap, long-press, or >= 750 ms idle pan settle).
         */
        internal fun updateDiscreteRoadControlAnchor(latitude: Double, longitude: Double) {
            if (!latitude.isFinite() || !longitude.isFinite() ||
                latitude !in -90.0..90.0 || longitude !in -180.0..180.0
            ) {
                return
            }
            val next = LatLngPoint(latitude, longitude)
            val prev = _discreteRoadControlAnchor.value
            if (prev != null && AheadFilter.haversineMeters(prev, next) < 1.0) return
            _discreteRoadControlAnchor.value = next
        }

        internal fun seedInitialDiscreteRoadControlAnchorIfUnset(latitude: Double, longitude: Double) {
            if (_discreteRoadControlAnchor.value != null) return
            updateDiscreteRoadControlAnchor(latitude, longitude)
        }

        internal fun resetDiscreteRoadControlAnchorForTest() {
            _discreteRoadControlAnchor.value = null
        }

        /**
         * Pure-JVM nearest-first display capper for cached OSM road controls (`AUD-03`):
         * - Sorts valid OSM nodes ascending by Haversine distance to [anchor] (deterministic
         *   tie-break by `id`) before applying [maxOsmPins] (default `250`).
         * - Local manual/verified overrides are intentionally NOT passed here so they are
         *   never counted against the OSM cap and are always rendered.
         */
        fun capOsmRoadControlsNearestFirst(
            osmNodes: List<CachedOsmRoadControl>,
            anchor: LatLngPoint?,
            maxOsmPins: Int = MAX_DISPLAY_OSM_ROAD_CONTROL_PINS
        ): List<CachedOsmRoadControl> {
            val safeCap = maxOsmPins.coerceAtLeast(0)
            if (safeCap == 0 || osmNodes.isEmpty()) return emptyList()
            val valid = osmNodes.filter { it.latitude.isFinite() && it.longitude.isFinite() }
            if (valid.isEmpty()) return emptyList()
            if (anchor == null || !anchor.lat.isFinite() || !anchor.lng.isFinite()) {
                return valid.take(safeCap)
            }
            return valid
                .map { node ->
                    node to AheadFilter.haversineMeters(
                        anchor,
                        LatLngPoint(node.latitude, node.longitude)
                    )
                }
                .filter { it.second.isFinite() }
                .sortedWith(
                    compareBy<Pair<CachedOsmRoadControl, Double>> { it.second }
                        .thenBy { it.first.id }
                )
                .take(safeCap)
                .map { it.first }
        }

        /**
         * Pure-JVM projection returning only curated local overrides (Verified/Manual pins),
         * excluding raw cached OSM/API canvas nodes as well as legacy passive `CANDIDATE` and
         * `DISMISSED` rows.
         */
        fun filterVerifiedManualRoadControlPins(
            pins: List<HeatmapRoadControlPin>
        ): List<HeatmapRoadControlPin> = pins.filter { pin ->
            pin.source != RoadControlSource.OSM &&
                pin.status != RoadControlStatus.CANDIDATE &&
                pin.status != RoadControlStatus.DISMISSED
        }

        /**
         * Pure-JVM 25 m long-press resolver locating the nearest active Heatmap road-control pin
         * within [radiusMeters] (default `25.0 m`). Breaks near-ties in favor of local overrides
         * over raw cached OSM nodes so long-pressing near an existing pin edits rather than duplicates.
         */
        fun findActiveHeatmapPinWithinRadius(
            pins: List<HeatmapRoadControlPin>,
            lat: Double,
            lon: Double,
            radiusMeters: Double = RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
        ): HeatmapRoadControlPin? {
            if (pins.isEmpty() || !lat.isFinite() || !lon.isFinite()) return null
            val safeRadius = if (radiusMeters.isFinite()) {
                radiusMeters.coerceAtLeast(0.0)
            } else {
                RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
            }
            val targetPt = LatLngPoint(lat, lon)
            var bestPin: HeatmapRoadControlPin? = null
            var bestDistance = Double.POSITIVE_INFINITY
            for (i in pins.indices) {
                val pin = pins[i]
                if (pin.status == RoadControlStatus.CANDIDATE ||
                    pin.status == RoadControlStatus.DISMISSED
                ) {
                    continue
                }
                if (!pin.latitude.isFinite() || !pin.longitude.isFinite()) continue
                val dist = AheadFilter.haversineMeters(
                    targetPt,
                    LatLngPoint(pin.latitude, pin.longitude)
                )
                if (!dist.isFinite() || dist > safeRadius) continue
                val isBetter = bestPin == null ||
                    dist < bestDistance - 0.05 ||
                    (abs(dist - bestDistance) <= 0.05 &&
                        pin.source != RoadControlSource.OSM &&
                        bestPin.source == RoadControlSource.OSM)
                if (isBetter) {
                    bestPin = pin
                    bestDistance = dist
                }
            }
            return bestPin
        }

        /**
         * Pure-JVM full-cache 25 m long-press resolver (`AUD-03`): scans ALL active local
         * overrides plus the FULL un-tombstoned [osmNodes] cache (not merely the 250-pin map
         * display subset) so tapping an unrendered/nearby OSM node still resolves cleanly
         * without creating a duplicate override.
         */
        fun findActiveRoadControlAcrossFullCache(
            localOverrides: List<HeatmapRoadControlPin>,
            osmNodes: List<CachedOsmRoadControl>,
            tombstones: List<LearnedRoadControlEntity>,
            lat: Double,
            lon: Double,
            radiusMeters: Double = RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
        ): HeatmapRoadControlPin? {
            if (!lat.isFinite() || !lon.isFinite()) return null
            val safeRadius = if (radiusMeters.isFinite()) {
                radiusMeters.coerceAtLeast(0.0)
            } else {
                RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
            }
            val targetPt = LatLngPoint(lat, lon)
            val candidates = ArrayList<HeatmapRoadControlPin>()
            for (i in localOverrides.indices) {
                val pin = localOverrides[i]
                if (pin.status == RoadControlStatus.CANDIDATE ||
                    pin.status == RoadControlStatus.DISMISSED
                ) {
                    continue
                }
                if (!pin.latitude.isFinite() || !pin.longitude.isFinite()) continue
                val dist = AheadFilter.haversineMeters(targetPt, LatLngPoint(pin.latitude, pin.longitude))
                if (dist.isFinite() && dist <= safeRadius) {
                    candidates.add(pin)
                }
            }
            for (i in osmNodes.indices) {
                val osm = osmNodes[i]
                if (!osm.latitude.isFinite() || !osm.longitude.isFinite()) continue
                val dist = AheadFilter.haversineMeters(targetPt, LatLngPoint(osm.latitude, osm.longitude))
                if (!dist.isFinite() || dist > safeRadius) continue
                if (tombstones.isNotEmpty() && RoadControlLearningEngine.isSuppressedByTombstone(
                        latitude = osm.latitude,
                        longitude = osm.longitude,
                        localOverrides = tombstones
                    )
                ) {
                    continue
                }
                candidates.add(
                    HeatmapRoadControlPin(
                        id = osm.id,
                        controlType = osm.controlType,
                        latitude = osm.latitude,
                        longitude = osm.longitude,
                        roadName = osm.roadName,
                        source = RoadControlSource.OSM,
                        status = RoadControlStatus.CONFIRMED,
                        stopCount = 0,
                        passThroughCount = 0,
                        distinctTripCount = 0,
                        userLocked = false,
                        headingDeg = null
                    )
                )
            }
            return findActiveHeatmapPinWithinRadius(
                pins = candidates,
                lat = lat,
                lon = lon,
                radiusMeters = safeRadius
            )
        }

        /**
         * Pure-JVM orphan RLC/MRCD cleanup selector for backup imports (`AUD-06b`):
         * inspects imported tombstones and `STOP_SIGN` overrides and returns coordinates whose
         * co-located intersection no longer has any remaining active local `TRAFFIC_LIGHT`
         * override or un-tombstoned, non-overridden cached OSM traffic light within
         * [linkRadiusMeters]. Keeps Ka/Laser/POP untouched downstream.
         */
        fun selectOrphanedRlcCleanupTargetsAfterImport(
            importedRoadControls: List<LearnedRoadControlEntity>,
            allLocalRoadControls: List<LearnedRoadControlEntity>,
            cachedOsmRoadControls: List<CachedOsmRoadControl>,
            mergedCameras: List<TrafficCamera>,
            linkRadiusMeters: Double = LockoutEngine.TRAFFIC_LIGHT_RLC_LINK_RADIUS_METERS
        ): List<LatLngPoint> {
            if (importedRoadControls.isEmpty()) return emptyList()
            val safeLinkRadius = (if (linkRadiusMeters.isFinite()) {
                linkRadiusMeters
            } else {
                LockoutEngine.TRAFFIC_LIGHT_RLC_LINK_RADIUS_METERS
            }).coerceIn(10.0, 250.0)

            val activeLocalOverrides = allLocalRoadControls.filter { entity ->
                entity.latitude.isFinite() &&
                    entity.longitude.isFinite() &&
                    RoadControlLearningEngine.isActiveLocalOverride(entity)
            }
            val tombstones = allLocalRoadControls.filter { entity ->
                entity.latitude.isFinite() &&
                    entity.longitude.isFinite() &&
                    RoadControlLearningEngine.isTombstoneEntity(entity)
            }

            val remainingTrafficLightPoints = ArrayList<LatLngPoint>()
            for (entity in activeLocalOverrides) {
                val rawType = RoadControlType.fromStorageName(entity.controlType)
                val effectiveType = if (
                    rawType != RoadControlType.TRAFFIC_LIGHT &&
                    !entity.userLocked &&
                    RoadControlLearningEngine.findCorroboratingRlcCamera(
                        lat = entity.latitude,
                        lng = entity.longitude,
                        cameras = mergedCameras
                    ) != null
                ) {
                    RoadControlType.TRAFFIC_LIGHT
                } else {
                    rawType
                }
                if (effectiveType == RoadControlType.TRAFFIC_LIGHT) {
                    remainingTrafficLightPoints.add(LatLngPoint(entity.latitude, entity.longitude))
                }
            }

            val overrideMatchRadius = RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
            for (osm in cachedOsmRoadControls) {
                if (!osm.latitude.isFinite() || !osm.longitude.isFinite()) continue
                if (RoadControlLearningEngine.isSuppressedByTombstone(
                        latitude = osm.latitude,
                        longitude = osm.longitude,
                        localOverrides = tombstones
                    )
                ) {
                    continue
                }
                val osmPt = LatLngPoint(osm.latitude, osm.longitude)
                val replacedByLocal = activeLocalOverrides.any { local ->
                    AheadFilter.haversineMeters(
                        osmPt,
                        LatLngPoint(local.latitude, local.longitude)
                    ) <= overrideMatchRadius
                }
                if (replacedByLocal) continue
                val effectiveType = if (
                    osm.controlType != RoadControlType.TRAFFIC_LIGHT &&
                    RoadControlLearningEngine.findCorroboratingRlcCamera(
                        lat = osm.latitude,
                        lng = osm.longitude,
                        cameras = mergedCameras
                    ) != null
                ) {
                    RoadControlType.TRAFFIC_LIGHT
                } else {
                    osm.controlType
                }
                if (effectiveType == RoadControlType.TRAFFIC_LIGHT) {
                    remainingTrafficLightPoints.add(osmPt)
                }
            }

            val rlcCameras = mergedCameras.filter { cam ->
                LockoutEngine.isRedLightOrCombinedCamera(cam) &&
                    cam.lat.isFinite() &&
                    cam.lng.isFinite()
            }

            val targets = ArrayList<LatLngPoint>()
            for (imported in importedRoadControls) {
                if (!imported.latitude.isFinite() || !imported.longitude.isFinite()) continue
                val isTombstone = RoadControlLearningEngine.isTombstoneEntity(imported)
                val isStopOverride = RoadControlLearningEngine.isActiveLocalOverride(imported) &&
                    RoadControlType.fromStorageName(imported.controlType) == RoadControlType.STOP_SIGN
                if (!isTombstone && !isStopOverride) continue

                val candidatePt = LatLngPoint(imported.latitude, imported.longitude)
                val coLocatedCams = rlcCameras.filter { cam ->
                    AheadFilter.haversineMeters(candidatePt, LatLngPoint(cam.lat, cam.lng)) <= safeLinkRadius
                }
                val backedByRemainingLight = remainingTrafficLightPoints.any { lightPt ->
                    AheadFilter.haversineMeters(candidatePt, lightPt) <= safeLinkRadius ||
                        coLocatedCams.any { cam ->
                            AheadFilter.haversineMeters(LatLngPoint(cam.lat, cam.lng), lightPt) <= safeLinkRadius
                        }
                }
                if (!backedByRemainingLight) {
                    val alreadyQueued = targets.any { existing ->
                        AheadFilter.haversineMeters(existing, candidatePt) <= 5.0
                    }
                    if (!alreadyQueued) {
                        targets.add(candidatePt)
                    }
                }
            }
            return targets
        }

        /**
         * Pure-JVM helper toggling [tileId] inside [current] while strictly enforcing
         * [maxTiles] (`IntelPackCodec.MAX_SELECTED_TILES = 20`).
         */
        fun toggleIntelExportTileInSet(
            current: Set<String>,
            tileId: String,
            maxTiles: Int = IntelPackCodec.MAX_SELECTED_TILES
        ): Set<String> {
            val normalized = IntelPackCodec.parseTileId(tileId)?.tileId ?: return current
            if (normalized in current) {
                return current - normalized
            }
            val safeCap = maxTiles.coerceAtLeast(1)
            if (current.size >= safeCap) {
                return current
            }
            return current + normalized
        }

        /**
         * Pure-JVM merger combining local history-derived [localSuggestions] with persisted
         * Share Intel Mode `SEND_TO_SUGGESTIONS` [importedRecords], strictly enforcing:
         * - Hard Ka / Laser / POP lockout protection via [LockoutEngine.isIntelPackLockoutBandAllowed].
         * - Filtering out rejected fingerprints and already-active overlapping zones.
         * - Deduplicating by `id` / `fingerprintKey`.
         */
        fun mergeImportedIntelSuggestions(
            localSuggestions: List<AutoMuteSuggestion>,
            importedRecords: List<ImportedIntelSuggestionRecord>,
            activeZones: List<AutoMuteZoneEntity>,
            rejectedSuggestions: List<RejectedSuggestionEntity>
        ): List<AutoMuteSuggestion> {
            if (importedRecords.isEmpty()) return localSuggestions
            val rejectedKeys = rejectedSuggestions.mapTo(HashSet(rejectedSuggestions.size)) { it.fingerprintKey }
            val existingIds = localSuggestions.mapTo(HashSet(localSuggestions.size)) { it.id }
            val existingFingerprints = localSuggestions.mapTo(HashSet(localSuggestions.size)) { it.fingerprintKey }
            val enabledRadarZones = activeZones.filter { zone ->
                zone.enabled && zone.alertSource() == com.example.db.AlertSource.RADAR &&
                    zone.lat.isFinite() && zone.lng.isFinite()
            }

            val merged = ArrayList<AutoMuteSuggestion>(localSuggestions.size + importedRecords.size)
            merged.addAll(localSuggestions)

            for (i in importedRecords.indices) {
                val rec = importedRecords[i]
                if (rec.band == RadarBand.UNKNOWN || !LockoutEngine.isIntelPackLockoutBandAllowed(rec.band)) {
                    continue
                }
                val suggestion = rec.toAutoMuteSuggestion() ?: continue
                if (suggestion.fingerprintKey in rejectedKeys) continue
                if (suggestion.id in existingIds || suggestion.fingerprintKey in existingFingerprints) continue

                val sugPt = LatLngPoint(suggestion.centerLat, suggestion.centerLng)
                val alreadyActive = enabledRadarZones.any { zone ->
                    if (zone.resolvedRadarBand() != suggestion.band) return@any false
                    val maxDist = maxOf(
                        if (zone.radiusMeters.isFinite()) zone.radiusMeters else 120.0,
                        AlertDatabaseRepository.INTEL_LOCKOUT_COLLISION_RADIUS_METERS
                    )
                    val dist = AheadFilter.haversineMeters(sugPt, LatLngPoint(zone.lat, zone.lng))
                    if (!dist.isFinite() || dist > maxDist) return@any false
                    val zoneFreqMhz = Bogey.normalizeGhzToMhz(zone.frequencyGhz)
                    val sugFreqMhz = rec.frequencyMhz ?: Bogey.normalizeGhzToMhz(suggestion.frequencyGhz)
                    val tolMhz = (zone.frequencyToleranceGhz.takeIf { it.isFinite() } ?: 0.010)
                        .let { (it * 1_000.0).roundToInt().coerceAtLeast(5) }
                    zoneFreqMhz == null || sugFreqMhz == null ||
                        RadarSignalIntelligence.frequenciesMatchMhz(zoneFreqMhz, sugFreqMhz, tolMhz)
                }
                if (alreadyActive) continue

                existingIds.add(suggestion.id)
                existingFingerprints.add(suggestion.fingerprintKey)
                merged.add(suggestion)
            }
            return merged
        }

        /**
         * Pure-JVM projection attaching `IDEA-01` MRCD-promoted Red-Light Camera state,
         * demotion suppression status, and confirmed MRCD pass count onto a [HeatmapRoadControlPin].
         */
        internal fun applyRlcPromotionProjection(
            pin: HeatmapRoadControlPin,
            promotedRlcCameras: List<TrafficCamera>,
            demotedEntries: List<DemotedRlcPromotionEntry>,
            mrcdHotspots: List<ConfirmedMrcdHotspotAnchor>
        ): HeatmapRoadControlPin {
            if (pin.controlType != RoadControlType.TRAFFIC_LIGHT) {
                return pin.copy(
                    isMrcdPromotedRlc = false,
                    isDemotedFromRlc = false,
                    mrcdPassCount = 0
                )
            }
            val isDemoted = RoadControlLearningEngine.isDemotedRlcPromotion(
                nodeId = pin.id,
                lat = pin.latitude,
                lon = pin.longitude,
                demotedEntries = demotedEntries
            )
            val matchedPromoted = if (isDemoted) {
                null
            } else {
                findMatchingPromotedRlcCamera(pin, promotedRlcCameras)
            }
            val isPromoted = matchedPromoted != null
            val passCount = resolveMrcdPassCountForPin(
                pin = pin,
                mrcdHotspots = mrcdHotspots,
                isPromoted = isPromoted
            )
            val effectiveCamId = if (isDemoted && pin.coLocatedCameraId?.startsWith("idea01_rlc_") == true) {
                null
            } else {
                pin.coLocatedCameraId ?: matchedPromoted?.id
            }
            val effectiveCamType = if (effectiveCamId == null) {
                null
            } else {
                pin.coLocatedCameraType ?: matchedPromoted?.type
            }
            return pin.copy(
                coLocatedCameraId = effectiveCamId,
                coLocatedCameraType = effectiveCamType,
                isMrcdPromotedRlc = isPromoted,
                isDemotedFromRlc = isDemoted,
                mrcdPassCount = passCount
            )
        }

        private fun findMatchingPromotedRlcCamera(
            pin: HeatmapRoadControlPin,
            promotedRlcCameras: List<TrafficCamera>
        ): TrafficCamera? {
            if (promotedRlcCameras.isEmpty()) return null
            val cleanPinId = pin.id.trim()
            val expectedCamId = "idea01_rlc_$cleanPinId"
            promotedRlcCameras.firstOrNull { cam ->
                cam.promotedFromRoadControlId?.trim() == cleanPinId || cam.id == expectedCamId
            }?.let { return it }

            if (!pin.latitude.isFinite() || !pin.longitude.isFinite()) return null
            val pinPt = LatLngPoint(pin.latitude, pin.longitude)
            var best: TrafficCamera? = null
            var bestDist = Double.POSITIVE_INFINITY
            for (i in promotedRlcCameras.indices) {
                val cam = promotedRlcCameras[i]
                if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
                val dist = AheadFilter.haversineMeters(pinPt, LatLngPoint(cam.lat, cam.lng))
                if (dist.isFinite() &&
                    dist <= RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS &&
                    dist < bestDist
                ) {
                    best = cam
                    bestDist = dist
                }
            }
            return best
        }

        private fun resolveMrcdPassCountForPin(
            pin: HeatmapRoadControlPin,
            mrcdHotspots: List<ConfirmedMrcdHotspotAnchor>,
            isPromoted: Boolean
        ): Int {
            if (mrcdHotspots.isEmpty() || !pin.latitude.isFinite() || !pin.longitude.isFinite()) {
                return if (isPromoted) 1 else 0
            }
            val pinPt = LatLngPoint(pin.latitude, pin.longitude)
            val pinHeading = pin.headingDeg?.takeIf { it.isFinite() }
            var bestStrictPassCount = 0
            var bestWidePassCount = 0
            for (i in mrcdHotspots.indices) {
                val hotspot = mrcdHotspots[i]
                if (!hotspot.anchorLat.isFinite() || !hotspot.anchorLon.isFinite()) continue
                val dist = AheadFilter.haversineMeters(
                    pinPt,
                    LatLngPoint(hotspot.anchorLat, hotspot.anchorLon)
                )
                if (!dist.isFinite() || dist > RoadControlLearningEngine.IDEA01_SIGNAL_MATCH_RADIUS_METERS) {
                    continue
                }
                if (hotspot.distinctPassCount > bestWidePassCount) {
                    bestWidePassCount = hotspot.distinctPassCount
                }
                val hotspotHeading = hotspot.bearingDeg?.takeIf { it.isFinite() }
                val matchesStrict = if (pinHeading != null && hotspotHeading != null) {
                    val diff = abs((pinHeading - hotspotHeading + 540.0) % 360.0 - 180.0).coerceIn(0.0, 180.0)
                    diff <= RoadControlLearningEngine.IDEA01_SIGNAL_HEADING_TOLERANCE_DEG
                } else {
                    dist <= RoadControlLearningEngine.IDEA01_SIGNAL_HEADINGLESS_FALLBACK_METERS
                }
                if (matchesStrict && hotspot.distinctPassCount > bestStrictPassCount) {
                    bestStrictPassCount = hotspot.distinctPassCount
                }
            }
            val resolved = if (bestStrictPassCount > 0) bestStrictPassCount else if (isPromoted) bestWidePassCount else 0
            return if (isPromoted) resolved.coerceAtLeast(1) else resolved
        }
    }
}
