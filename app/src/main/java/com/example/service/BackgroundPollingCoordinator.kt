package com.example.service

import android.location.Location
import com.example.overlays.MapOverlaysRepository
import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import com.example.state.PoiCategory
import com.example.state.PollingModeState
import com.example.state.RadarAppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates adaptive background polling loops for SABRE corridor alerts,
 * ADS-B aircraft overlays, traffic incidents, speed limits, route POIs, and favorite ETAs.
 */
internal class BackgroundPollingCoordinator(
    private val scope: CoroutineScope,
    private val pollingPolicy: AdaptivePollingPolicy,
    private val speedLimitProvider: SpeedLimitProvider,
    private val currentPollingStateProvider: () -> PollingModeState,
    private val onPollSabreOnce: suspend (Boolean) -> Unit,
    private val onRefreshEnforcementRisk: () -> Unit,
    private val onRefreshThreatSegments: () -> Unit,
    private val onRoadLimitResolved: (ResolvedRoadLimit) -> Unit = { resolved ->
        RadarAppState.updateSpeedLimitMph(resolved.limitMph)
    },
    private val onAnnounceAerialPatrol: (com.example.state.AircraftTarget) -> Unit = {},
    private val lockedFavoriteIdProvider: () -> String? = { null },
    private val lastDestinationPointProvider: () -> LatLngPoint? = { null },
    private val staleGarageStreetProvider: () -> String? = { null },
    private val handledByServiceDebounce: Boolean = false
) {
    companion object {
        /**
         * Pure-JVM guard (`[BUG-04]` / `[BUG-02a]` / `[AUD-120-07]`) ensuring background TomTom
         * speed-limit polling never overwrites an existing house-numbered `RadarAppState.currentRoadName`
         * (e.g., `"18 Vermont Ave"`) with an unnumbered same-street road-snapper label (`"Vermont Avenue"`)
         * while `speedMph < 25.0`, while a Favorite/Garage street lock is held, while within
         * `<= 75.0 m` of the active or just-arrived destination, when [resolvedSource] is
         * `"REJECTED_PARALLEL_STREET"`, or when [handledByServiceDebounce] is `true` and a
         * non-placeholder committed road is already published.
         */
        internal fun shouldAllowPolledRoadNameOverwrite(
            currentRoadName: String?,
            candidateRoadName: String?,
            speedMph: Double,
            lockedFavoriteId: String? = null,
            distanceToDestinationMeters: Double? = null,
            isExplicitHighway: Boolean = false,
            isActiveNav: Boolean = false,
            isActiveNavHighwayStep: Boolean = false,
            staleGarageStreet: String? = null,
            resolvedSource: String? = null,
            handledByServiceDebounce: Boolean = false
        ): Boolean {
            if (resolvedSource == "REJECTED_PARALLEL_STREET") {
                return false
            }
            if (handledByServiceDebounce &&
                !currentRoadName.isNullOrBlank() &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(currentRoadName)
            ) {
                return false
            }
            val cleanCandidate = AddressDisplayFormatter.stripLeadingBareStatePrefix(candidateRoadName).trim()
            if (!RadarForegroundService.shouldPublishCurrentRoadNameUpdate(
                    currentPublishedRoad = currentRoadName,
                    candidateRoad = cleanCandidate,
                    isActiveNav = isActiveNav,
                    isActiveNavHighwayStep = isActiveNavHighwayStep,
                    staleGarageStreet = staleGarageStreet
                )
            ) {
                return false
            }
            if (!lockedFavoriteId.isNullOrBlank() &&
                !currentRoadName.isNullOrBlank() &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(currentRoadName)
            ) {
                return AddressDisplayFormatter.hasLeadingHouseNumber(cleanCandidate) &&
                    !AddressDisplayFormatter.hasLeadingHouseNumber(currentRoadName) &&
                    AddressDisplayFormatter.doStreetNamesMatch(cleanCandidate, currentRoadName)
            }
            if (RadarForegroundService.shouldPreserveNumberedRoadOverUnnumberedSnap(
                    currentRoadName = currentRoadName,
                    candidateRoadName = cleanCandidate,
                    speedMph = speedMph,
                    lockedFavoriteId = lockedFavoriteId,
                    distanceToDestinationMeters = distanceToDestinationMeters,
                    isExplicitHighway = isExplicitHighway
                )
            ) {
                return false
            }
            return true
        }
    }
    private val pollingWakeSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    private var sabrePollingJob: Job? = null
    private var aircraftPollingJob: Job? = null
    private var trafficIncidentsPollingJob: Job? = null
    private var favoriteEtasJob: Job? = null
    private var poiRefreshJob: Job? = null
    private var speedLimitJob: Job? = null

    private var lastPoiQueryLocation: Location? = null
    private var lastPoiRouteSignature: Int = 0
    private var lastPoiCategories: Set<PoiCategory> = emptySet()
    private var lastFavoriteEtaLocation: Location? = null
    private var lastFavoriteEtaAtMs: Long = 0L
    private var lastFavoriteEtaIdsSig: Int = 0
    private var lastLoggedSpeedLimitMph: Int? = null

    fun wakeLoops() {
        pollingWakeSignal.tryEmit(Unit)
    }

    fun startAllLoops() {
        startSabrePollingLoop()
        startAircraftPollingLoop()
        startTrafficIncidentsPollingLoop()
    }

    fun cancelAll() {
        speedLimitJob?.cancel()
        sabrePollingJob?.cancel()
        aircraftPollingJob?.cancel()
        trafficIncidentsPollingJob?.cancel()
        favoriteEtasJob?.cancel()
        poiRefreshJob?.cancel()
    }

    fun onSettingsChanged(enabledPoiCategories: Set<PoiCategory>) {
        if (enabledPoiCategories != lastPoiCategories) {
            refreshRoutePoisIfNeeded(force = true)
        }
    }

    fun onRoutePointsChanged(points: List<LatLngPoint>) {
        val sig = routePointsSignature(points)
        if (sig != lastPoiRouteSignature && RadarAppState.settings.value.enabledPoiCategories.isNotEmpty()) {
            refreshRoutePoisIfNeeded(force = true)
        }
    }

    fun onFavoritesChanged(idsSignature: Int) {
        if (idsSignature != lastFavoriteEtaIdsSig) {
            refreshFavoriteEtasIfNeeded(force = true)
        }
    }

    fun refreshSpeedLimitIfNeeded(location: Location, intervalSec: Int = 12) {
        if (intervalSec <= 0) {
            val saved = pollingPolicy.recordSkippedPoll()
            RadarAppState.updatePollingModeState(
                currentPollingStateProvider().copy(estimatedCallsSaved = saved)
            )
            return
        }
        val minIntervalMs = intervalSec * 1_000L
        if (!speedLimitProvider.shouldQuery(location, minRefreshIntervalMs = minIntervalMs)) return
        if (speedLimitJob?.isActive == true) return
        speedLimitJob = scope.launch {
            speedLimitProvider.maybeFetchRoadLimit(location, minRefreshIntervalMs = minIntervalMs)
                .onSuccess { resolved ->
                    onRoadLimitResolved(resolved)
                    if (!resolved.roadName.isNullOrBlank()) {
                        val currentRoad = RadarAppState.currentRoadName.value
                        val speedMph = if (location.hasSpeed() && location.speed.isFinite()) {
                            maxOf(location.speed.toDouble() * 2.23693629, RadarAppState.currentSpeedMph.value)
                        } else {
                            RadarAppState.currentSpeedMph.value
                        }
                        val navSnapshot = RadarAppState.activeNavigationState.value
                        val stepRoadForHighway = navSnapshot.activeStep?.roadName?.takeIf { it.isNotBlank() }
                            ?: RadarAppState.navStepPreview.value?.roadName?.takeIf { it.isNotBlank() }
                            ?: navSnapshot.currentRoad.takeIf { it.isNotBlank() }
                        val isActiveNavHighwayStep = navSnapshot.isActive && (
                            RadarAppState.navStepPreview.value?.isHighwayRoad == true ||
                                LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                                    roadName = stepRoadForHighway,
                                    roadUseTags = emptyList()
                                )
                            )
                        val isHighway = LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                            roadName = resolved.roadName,
                            roadUseTags = resolved.roadUseTags
                        )
                        val carPt = if (location.latitude.isFinite() && location.longitude.isFinite()) {
                            LatLngPoint(location.latitude, location.longitude)
                        } else {
                            null
                        }
                        val destPt = navSnapshot.destination?.let { d ->
                            LatLngPoint(d.lat, d.lng).takeIf { it.lat.isFinite() && it.lng.isFinite() }
                        } ?: RadarAppState.activeDestination.value?.let { d ->
                            LatLngPoint(d.lat, d.lng).takeIf { it.lat.isFinite() && it.lng.isFinite() }
                        } ?: RadarAppState.completedTripSummary.value?.destinationPoint?.takeIf {
                            it.lat.isFinite() && it.lng.isFinite()
                        } ?: lastDestinationPointProvider()
                        val distToDestMeters = if (carPt != null && destPt != null) {
                            AheadFilter.haversineMeters(carPt, destPt).takeIf { it.isFinite() }
                        } else {
                            null
                        }
                        if (shouldAllowPolledRoadNameOverwrite(
                                currentRoadName = currentRoad,
                                candidateRoadName = resolved.roadName,
                                speedMph = speedMph,
                                lockedFavoriteId = lockedFavoriteIdProvider(),
                                distanceToDestinationMeters = distToDestMeters,
                                isExplicitHighway = isHighway,
                                isActiveNav = navSnapshot.isActive,
                                isActiveNavHighwayStep = isActiveNavHighwayStep,
                                staleGarageStreet = staleGarageStreetProvider(),
                                resolvedSource = resolved.source,
                                handledByServiceDebounce = this@BackgroundPollingCoordinator.handledByServiceDebounce
                            ) &&
                            RadarAppState.currentRoadName.value != resolved.roadName
                        ) {
                            RadarAppState.updateCurrentRoadName(resolved.roadName)
                        }
                    }
                    if (resolved.roadUseTags.isNotEmpty()) {
                        RadarAppState.updateCurrentRoadUseTags(resolved.roadUseTags)
                    }
                    if (resolved.limitMph != null && resolved.limitMph != lastLoggedSpeedLimitMph) {
                        lastLoggedSpeedLimitMph = resolved.limitMph
                        val roadSuffix = resolved.roadName?.let { " on $it" }.orEmpty()
                        RadarAppState.appendLog(
                            "LIMIT",
                            "TomTom limit ${resolved.limitMph} mph$roadSuffix (${resolved.source})"
                        )
                    }
                }
                .onFailure { err ->
                    RadarAppState.appendLog(
                        "LIMIT",
                        "Speed limit lookup error: ${err.localizedMessage ?: "network timeout"}",
                        isWarning = true
                    )
                }
        }
    }

    suspend fun refreshAircraftOnce() {
        val loc = RadarAppState.currentLocation.value ?: return
        val targets = MapOverlaysRepository.fetchNearbyAircraft(loc)
        RadarAppState.updateAircraftTargets(targets)
        val orbiting = targets.firstOrNull { it.isLikelyLawEnforcementOrbit }
        if (orbiting != null) {
            val detail = orbiting.lawEnforcementMatchReason ?: "Patrol Orbit"
            RadarAppState.appendLog(
                "ADS-B",
                "LE Aircraft ${orbiting.callsign} ($detail • ${orbiting.altitudeFeet} ft, ${orbiting.speedKnots} kt)",
                isWarning = true
            )
            if (com.example.audio.AlertAudioManager.isChannel19VoiceActive()) {
                onAnnounceAerialPatrol(orbiting)
            }
        }
        onRefreshEnforcementRisk()
    }

    fun refreshFavoriteEtasIfNeeded(force: Boolean) {
        val favorites = RadarAppState.favoriteDestinations.value
        if (favorites.isEmpty() || !MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.TRAFFIC)) {
            if (RadarAppState.favoriteEtas.value.isNotEmpty()) {
                RadarAppState.updateFavoriteEtas(emptyMap())
            }
            return
        }
        val loc = RadarAppState.currentLocation.value ?: return
        val nowMs = System.currentTimeMillis()
        val sig = favorites.fold(favorites.size) { acc, f -> 31 * acc + f.id.hashCode() }
        val movedFarEnough = lastFavoriteEtaLocation == null || lastFavoriteEtaLocation!!.distanceTo(loc) >= 1_000f
        val stale = (nowMs - lastFavoriteEtaAtMs) >= 300_000L
        if (!force && sig == lastFavoriteEtaIdsSig && !movedFarEnough && !stale) {
            return
        }
        if (favoriteEtasJob?.isActive == true && !force) return

        lastFavoriteEtaIdsSig = sig
        lastFavoriteEtaAtMs = nowMs
        val snapshotLoc = Location(loc)
        lastFavoriteEtaLocation = snapshotLoc
        val settings = RadarAppState.settings.value

        favoriteEtasJob?.cancel()
        favoriteEtasJob = scope.launch(Dispatchers.IO) {
            val etaMap = MapProviderRegistry.trafficProvider.fetchFavoriteEtas(
                origin = snapshotLoc,
                favorites = favorites,
                avoidTolls = settings.avoidTolls,
                avoidHighways = settings.avoidHighways
            )
            if (etaMap.isNotEmpty()) {
                RadarAppState.updateFavoriteEtas(etaMap)
            }
        }
    }

    fun refreshRoutePoisIfNeeded(force: Boolean) {
        val categories = RadarAppState.settings.value.enabledPoiCategories
        if (categories.isEmpty()) {
            lastPoiCategories = emptySet()
            if (RadarAppState.routePois.value.isNotEmpty()) {
                RadarAppState.updateRoutePois(emptyList())
            }
            return
        }
        val loc = RadarAppState.currentLocation.value ?: return
        val routePoints = RadarAppState.routePoints.value
        val routeSig = routePointsSignature(routePoints)
        val movedFarEnough = lastPoiQueryLocation == null || lastPoiQueryLocation!!.distanceTo(loc) >= 4_800f
        if (!force && categories == lastPoiCategories && routeSig == lastPoiRouteSignature && !movedFarEnough) {
            return
        }
        if (poiRefreshJob?.isActive == true && !force) return

        lastPoiCategories = categories
        lastPoiRouteSignature = routeSig
        val snapshotLoc = Location(loc)
        lastPoiQueryLocation = snapshotLoc

        poiRefreshJob?.cancel()
        poiRefreshJob = scope.launch(Dispatchers.IO) {
            val pois = if (routePoints.size >= 2) {
                TomTomPoiRepository.fetchPoisAlongRoute(
                    routePoints = routePoints,
                    currentLocation = snapshotLoc,
                    categories = categories
                )
            } else {
                TomTomPoiRepository.fetchNearbyPois(
                    location = snapshotLoc,
                    categories = categories
                )
            }
            if (RadarAppState.settings.value.enabledPoiCategories == categories) {
                RadarAppState.updateRoutePois(pois)
            }
        }
    }

    private suspend fun delayInterruptible(durationMs: Long) {
        if (durationMs <= 0L) return
        withTimeoutOrNull(durationMs) {
            pollingWakeSignal.first()
        }
    }

    private fun startSabrePollingLoop() {
        sabrePollingJob?.cancel()
        sabrePollingJob = scope.launch {
            while (isActive) {
                val settings = RadarAppState.settings.value
                val pollingState = currentPollingStateProvider()
                if (settings.adaptivePollingEnabled && (pollingState.isSabrePaused || pollingState.sabreIntervalSec <= 0)) {
                    val saved = pollingPolicy.recordSkippedPoll()
                    RadarAppState.updatePollingModeState(pollingState.copy(estimatedCallsSaved = saved))
                    delayInterruptible(30_000L)
                    continue
                }
                onPollSabreOnce(false)
                val postPollState = currentPollingStateProvider()
                val adaptiveSec = postPollState.sabreIntervalSec
                val fallbackSec = RadarAppState.settings.value.sabrePollingIntervalSec.coerceIn(10, 180)
                val intervalSec = if (RadarAppState.settings.value.adaptivePollingEnabled) {
                    if (postPollState.isSabrePaused || adaptiveSec <= 0) 30 else adaptiveSec
                } else {
                    fallbackSec
                }
                delayInterruptible(intervalSec.coerceIn(10, 180) * 1_000L)
            }
        }
    }

    private fun startAircraftPollingLoop() {
        aircraftPollingJob?.cancel()
        aircraftPollingJob = scope.launch {
            while (isActive) {
                if (RadarAppState.settings.value.showAircraftLayer) {
                    refreshAircraftOnce()
                } else if (RadarAppState.aircraftTargets.value.isNotEmpty()) {
                    RadarAppState.updateAircraftTargets(emptyList())
                }
                val delaySec = if (RadarAppState.settings.value.adaptivePollingEnabled) {
                    currentPollingStateProvider().aircraftIntervalSec.coerceIn(20, 120)
                } else {
                    35
                }
                delayInterruptible(delaySec * 1_000L)
            }
        }
    }

    private fun startTrafficIncidentsPollingLoop() {
        trafficIncidentsPollingJob?.cancel()
        trafficIncidentsPollingJob = scope.launch {
            while (isActive) {
                val currentPollingState = currentPollingStateProvider()
                val intervalSec = if (RadarAppState.settings.value.adaptivePollingEnabled) {
                    currentPollingState.trafficIntervalSec
                } else {
                    90
                }
                if (intervalSec <= 0) {
                    val saved = pollingPolicy.recordSkippedPoll()
                    RadarAppState.updatePollingModeState(currentPollingState.copy(estimatedCallsSaved = saved))
                    delayInterruptible(30_000L)
                    continue
                }
                if (MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.TRAFFIC) && RadarAppState.settings.value.showTrafficLayer) {
                    val loc = RadarAppState.currentLocation.value
                    if (loc != null) {
                        val incidents = MapProviderRegistry.trafficProvider.fetchTrafficIncidents(
                            location = loc,
                            routePoints = RadarAppState.routePoints.value
                        )
                        RadarAppState.updateTrafficIncidents(incidents)
                        onRefreshThreatSegments()
                    }
                } else if (RadarAppState.trafficIncidents.value.isNotEmpty()) {
                    RadarAppState.updateTrafficIncidents(emptyList())
                    onRefreshThreatSegments()
                }
                delayInterruptible(intervalSec.coerceIn(45, 180) * 1_000L)
            }
        }
    }

    private fun routePointsSignature(points: List<LatLngPoint>): Int {
        if (points.isEmpty()) return 0
        val first = points.first()
        val last = points.last()
        return 31 * (31 * points.size + (first.lat * 1000).toInt()) +
            (last.lat * 1000).toInt() + (last.lng * 1000).toInt()
    }
}
