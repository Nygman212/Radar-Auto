package com.example.service

import android.app.Activity
import android.app.Application
import android.content.Context
import android.location.Location
import android.util.Log
import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import com.example.state.NavSdkStatus
import com.example.state.NavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Zero-API-key OpenMaps Turn-by-Turn Routing & Simulation engine powered by
 * OSRM (router.project-osrm.org) with instant great-circle fallback and live
 * progress tracking across phone HUD and Android Auto.
 */
object NavigatorHolder {

    private const val STEP_ADVANCE_RADIUS_METERS = 48.0
    private const val ARRIVAL_RADIUS_METERS = 65.0
    private const val DEFAULT_SIM_SPEED_MPS = 24.5 // ~55 mph

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var activePlan: OpenRoutePlan? = null

    @Volatile
    private var activeStepIndex: Int = 0

    @Volatile
    private var routeFetchJob: Job? = null

    @Volatile
    private var simulationJob: Job? = null

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    var onSimulatedLocationListener: ((Location) -> Unit)? = null

    fun isOpenMapsReady(context: Context? = null): Boolean = MapsConfig.isOpenMapsReady(context)

    fun initializeWithActivity(activity: Activity, onReady: (() -> Unit)? = null) {
        initializeInBackground(activity.application)
        onReady?.invoke()
    }

    fun initializeInBackground(@Suppress("UNUSED_PARAMETER") application: Application) {
        if (!initialized) {
            initialized = true
            RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "OpenMaps (OSM + OSRM) Ready")
            RadarAppState.appendLog("OPENMAPS", "OpenStreetMap + OSRM routing engine ready (no API key needed)")
        } else if (RadarAppState.activeDestination.value == null &&
            RadarAppState.navSdkStatus.value != NavSdkStatus.READY
        ) {
            RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "OpenMaps (OSM + OSRM) Ready")
        }
    }

    fun startRoute(destination: RouteDestination, autoSimulate: Boolean = false) {
        routeFetchJob?.cancel()
        simulationJob?.cancel()

        val origin = RadarAppState.currentLocation.value?.let { LatLngPoint(it.latitude, it.longitude) }
            ?: LatLngPoint(destination.lat - 0.04, destination.lng - 0.04)

        // Immediately set a straight corridor preview so AheadFilter & map ribbon respond right away
        val fallbackPlan = buildFallbackPlan(origin, destination)
        applyPlan(fallbackPlan)
        RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Routing to ${destination.name}...")
        RadarAppState.appendLog("OPENMAPS", "Computing OSRM route -> ${destination.name}")

        routeFetchJob = scope.launch {
            val osrmPlan = fetchOsrmRoute(origin, destination)
                ?: fetchOpenRouteServiceFallback(origin, destination)
                ?: fallbackPlan
            if (RadarAppState.activeDestination.value?.placeId == destination.placeId) {
                applyPlan(osrmPlan)
                RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Guiding to ${destination.name}")
                if (autoSimulate) {
                    enableAutoDriveSimulation()
                }
            }
        }
    }

    private fun applyPlan(plan: OpenRoutePlan) {
        activePlan = plan
        activeStepIndex = 0
        RadarAppState.updateRoutePoints(plan.points)
        val firstStep = plan.steps.firstOrNull()
        RadarAppState.updateNavStepPreview(
            NavStepPreview(
                instruction = firstStep?.instruction ?: "Proceed toward ${plan.destination.name}",
                roadName = firstStep?.roadName.orEmpty(),
                distanceMeters = firstStep?.distanceMeters ?: plan.totalDistanceMeters,
                remainingMeters = plan.totalDistanceMeters,
                remainingSeconds = plan.totalDurationSeconds
            )
        )
    }

    fun onLocationUpdated(location: Location) {
        val plan = activePlan ?: return
        if (RadarAppState.activeDestination.value == null) return

        val carPt = LatLngPoint(location.latitude, location.longitude)
        val destPt = LatLngPoint(plan.destination.lat, plan.destination.lng)
        val distToDestMeters = AheadFilter.haversineMeters(carPt, destPt)

        if (distToDestMeters <= ARRIVAL_RADIUS_METERS) {
            clearActivePlanState()
            RadarAppState.markTripCompleted("Arrived at ${plan.destination.name}")
            RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Arrived at destination")
            return
        }

        val steps = plan.steps
        if (steps.isEmpty()) {
            val etaSec = (distToDestMeters / DEFAULT_SIM_SPEED_MPS).roundToInt()
            RadarAppState.updateNavStepPreview(
                NavStepPreview(
                    instruction = "Continue toward ${plan.destination.name}",
                    roadName = "",
                    distanceMeters = distToDestMeters.roundToInt(),
                    remainingMeters = distToDestMeters.roundToInt(),
                    remainingSeconds = etaSec
                )
            )
            return
        }

        var idx = activeStepIndex.coerceIn(0, steps.lastIndex)
        while (idx < steps.lastIndex) {
            val stepTarget = LatLngPoint(steps[idx].maneuverLat, steps[idx].maneuverLng)
            val dStep = AheadFilter.haversineMeters(carPt, stepTarget)
            if (dStep <= STEP_ADVANCE_RADIUS_METERS) {
                idx++
            } else {
                break
            }
        }
        activeStepIndex = idx

        val currentStep = steps[idx]
        val stepDist = AheadFilter.haversineMeters(
            carPt,
            LatLngPoint(currentStep.maneuverLat, currentStep.maneuverLng)
        ).roundToInt()
        val remainingTailMeters = steps.drop(idx + 1).sumOf { it.distanceMeters }
        val totalRemainingMeters = (stepDist + remainingTailMeters).coerceAtLeast(distToDestMeters.roundToInt())
        val currentSpeedMps = if (location.hasSpeed() && location.speed > 4f) {
            location.speed.toDouble()
        } else {
            DEFAULT_SIM_SPEED_MPS
        }
        val etaSec = (totalRemainingMeters / currentSpeedMps).roundToInt().coerceAtLeast(1)

        RadarAppState.updateNavStepPreview(
            NavStepPreview(
                instruction = currentStep.instruction,
                roadName = currentStep.roadName,
                distanceMeters = stepDist,
                remainingMeters = totalRemainingMeters,
                remainingSeconds = etaSec
            )
        )
    }

    fun stopGuidance() {
        routeFetchJob?.cancel()
        simulationJob?.cancel()
        clearActivePlanState()
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Cruise Mode (No active route)")
        RadarAppState.appendLog("OPENMAPS", "Guidance stopped; returned to Cruise Mode")
    }

    fun enableAutoDriveSimulation(onSimulatedLocation: ((Location) -> Unit)? = null) {
        val plan = activePlan ?: return
        if (plan.points.size < 2) return
        simulationJob?.cancel()

        val sampledPoints = downsamplePoints(plan.points, maxPoints = 60)
        RadarAppState.appendLog("OPENMAPS", "Auto-drive route simulation active along OSM corridor")

        simulationJob = scope.launch {
            for (i in 0 until sampledPoints.size) {
                if (!isActive || activePlan == null) break
                val pt = sampledPoints[i]
                val next = sampledPoints.getOrNull(i + 1) ?: pt
                val bearing = if (i < sampledPoints.lastIndex) {
                    AheadFilter.bearingDegrees(pt, next).toFloat()
                } else {
                    0f
                }
                val simLoc = Location("openmaps_sim").apply {
                    latitude = pt.lat
                    longitude = pt.lng
                    speed = DEFAULT_SIM_SPEED_MPS.toFloat()
                    this.bearing = bearing
                    accuracy = 5f
                    time = System.currentTimeMillis()
                }
                RadarAppState.updateLocation(simLoc)
                onLocationUpdated(simLoc)
                onSimulatedLocationListener?.invoke(simLoc)
                onSimulatedLocation?.invoke(simLoc)
                delay(750L)
            }
        }
    }

    fun cleanup() {
        routeFetchJob?.cancel()
        simulationJob?.cancel()
        activePlan = null
    }

    private fun clearActivePlanState() {
        activePlan = null
        activeStepIndex = 0
        RadarAppState.updateRoutePoints(emptyList())
        RadarAppState.updateNavStepPreview(null)
    }

    private fun fetchOsrmRoute(origin: LatLngPoint, destination: RouteDestination): OpenRoutePlan? {
        val url = String.format(
            Locale.US,
            "%s/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true",
            MapsConfig.OSRM_ROUTE_BASE_URL,
            origin.lng,
            origin.lat,
            destination.lng,
            destination.lat
        )
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w("NavigatorHolder", "OSRM route HTTP ${resp.code}")
                    return null
                }
                val body = resp.body?.string().orEmpty()
                parseOsrmRouteJson(body, destination, origin)
            }
        }.onFailure { err ->
            Log.w("NavigatorHolder", "OSRM fetch failed; trying fallback", err)
        }.getOrNull()
    }

    private fun fetchOpenRouteServiceFallback(
        origin: LatLngPoint,
        destination: RouteDestination
    ): OpenRoutePlan? {
        val key = MapsConfig.openMapsApiKey() ?: return null
        val payload = JSONObject().apply {
            put(
                "coordinates",
                JSONArray().apply {
                    put(JSONArray().apply { put(origin.lng); put(origin.lat) })
                    put(JSONArray().apply { put(destination.lng); put(destination.lat) })
                }
            )
        }.toString()
        val req = Request.Builder()
            .url(MapsConfig.ORS_ROUTE_URL)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Authorization", key)
            .header("Accept", "application/geo+json, application/json")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w("NavigatorHolder", "ORS route HTTP ${resp.code}")
                    return null
                }
                val body = resp.body?.string().orEmpty()
                parseOpenRouteServiceGeoJson(body, destination, origin)
            }
        }.getOrNull()
    }

    internal fun parseOpenRouteServiceGeoJson(
        rawJson: String,
        destination: RouteDestination,
        origin: LatLngPoint
    ): OpenRoutePlan? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val root = JSONObject(rawJson)
            val feature = root.optJSONArray("features")?.optJSONObject(0) ?: return null
            val coords = feature.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return null
            val points = buildList {
                for (i in 0 until coords.length()) {
                    val pair = coords.optJSONArray(i) ?: continue
                    if (pair.length() < 2) continue
                    val lng = pair.optDouble(0, Double.NaN)
                    val lat = pair.optDouble(1, Double.NaN)
                    if (lat.isFinite() && lng.isFinite()) add(LatLngPoint(lat, lng))
                }
            }.ifEmpty { listOf(origin, LatLngPoint(destination.lat, destination.lng)) }

            val props = feature.optJSONObject("properties")
            val summary = props?.optJSONObject("summary")
            val totalDistance = summary?.optDouble("distance", 0.0)?.roundToInt()?.coerceAtLeast(0)
                ?: AheadFilter.haversineMeters(origin, LatLngPoint(destination.lat, destination.lng)).roundToInt()
            val totalDuration = summary?.optDouble("duration", 0.0)?.roundToInt()?.coerceAtLeast(1)
                ?: (totalDistance / DEFAULT_SIM_SPEED_MPS).roundToInt().coerceAtLeast(1)

            val segSteps = props?.optJSONArray("segments")?.optJSONObject(0)?.optJSONArray("steps")
            val steps = buildList {
                if (segSteps != null) {
                    for (i in 0 until segSteps.length()) {
                        val s = segSteps.optJSONObject(i) ?: continue
                        val wpIdx = s.optJSONArray("way_points")?.optInt(0, 0) ?: 0
                        val pt = points.getOrElse(wpIdx.coerceIn(0, points.lastIndex)) {
                            LatLngPoint(destination.lat, destination.lng)
                        }
                        add(
                            OpenRouteStep(
                                instruction = s.optString("instruction", "").ifBlank { "Proceed along route" },
                                roadName = s.optString("name", "").takeUnless { it == "-" }.orEmpty(),
                                maneuverLat = pt.lat,
                                maneuverLng = pt.lng,
                                distanceMeters = s.optDouble("distance", 0.0).roundToInt().coerceAtLeast(0),
                                durationSeconds = s.optDouble("duration", 0.0).roundToInt().coerceAtLeast(0)
                            )
                        )
                    }
                }
            }

            OpenRoutePlan(
                destination = destination,
                points = points,
                steps = steps,
                totalDistanceMeters = totalDistance,
                totalDurationSeconds = totalDuration
            )
        }.getOrNull()
    }

    internal fun buildFallbackPlan(origin: LatLngPoint, destination: RouteDestination): OpenRoutePlan {
        val destPt = LatLngPoint(destination.lat, destination.lng)
        val totalMeters = AheadFilter.haversineMeters(origin, destPt).roundToInt().coerceAtLeast(100)
        val midPt = LatLngPoint(
            (origin.lat + destPt.lat) * 0.5,
            (origin.lng + destPt.lng) * 0.5
        )
        val etaSec = (totalMeters / DEFAULT_SIM_SPEED_MPS).roundToInt().coerceAtLeast(30)
        return OpenRoutePlan(
            destination = destination,
            points = listOf(origin, midPt, destPt),
            steps = listOf(
                OpenRouteStep(
                    instruction = "Head toward ${destination.name}",
                    roadName = destination.address.substringBefore(","),
                    maneuverLat = destination.lat,
                    maneuverLng = destination.lng,
                    distanceMeters = totalMeters,
                    durationSeconds = etaSec
                )
            ),
            totalDistanceMeters = totalMeters,
            totalDurationSeconds = etaSec
        )
    }

    internal fun parseOsrmRouteJson(
        rawJson: String,
        destination: RouteDestination,
        origin: LatLngPoint
    ): OpenRoutePlan? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val root = JSONObject(rawJson)
            if (root.optString("code") != "Ok") return null
            val routes = root.optJSONArray("routes") ?: return null
            if (routes.length() == 0) return null
            val route0 = routes.optJSONObject(0) ?: return null

            val totalDistance = route0.optDouble("distance", 0.0).roundToInt().coerceAtLeast(0)
            val totalDuration = route0.optDouble("duration", 0.0).roundToInt().coerceAtLeast(0)

            val geomCoords = route0.optJSONObject("geometry")?.optJSONArray("coordinates")
            val points = buildList {
                if (geomCoords != null) {
                    for (i in 0 until geomCoords.length()) {
                        val pair = geomCoords.optJSONArray(i) ?: continue
                        if (pair.length() < 2) continue
                        val lng = pair.optDouble(0, Double.NaN)
                        val lat = pair.optDouble(1, Double.NaN)
                        if (lat.isFinite() && lng.isFinite()) {
                            add(LatLngPoint(lat, lng))
                        }
                    }
                }
            }.ifEmpty { listOf(origin, LatLngPoint(destination.lat, destination.lng)) }

            val steps = buildList {
                val legs = route0.optJSONArray("legs")
                val leg0 = legs?.optJSONObject(0)
                val stepArray = leg0?.optJSONArray("steps")
                if (stepArray != null) {
                    for (i in 0 until stepArray.length()) {
                        val s = stepArray.optJSONObject(i) ?: continue
                        val road = s.optString("name", "").trim()
                        val maneuver = s.optJSONObject("maneuver")
                        val mType = maneuver?.optString("type", "").orEmpty()
                        val mMod = maneuver?.optString("modifier", "").orEmpty()
                        val locArr = maneuver?.optJSONArray("location")
                        val mLng = locArr?.optDouble(0, destination.lng) ?: destination.lng
                        val mLat = locArr?.optDouble(1, destination.lat) ?: destination.lat
                        val instruction = formatOsrmInstruction(mType, mMod, road, destination.name)
                        add(
                            OpenRouteStep(
                                instruction = instruction,
                                roadName = road,
                                maneuverLat = mLat,
                                maneuverLng = mLng,
                                distanceMeters = s.optDouble("distance", 0.0).roundToInt().coerceAtLeast(0),
                                durationSeconds = s.optDouble("duration", 0.0).roundToInt().coerceAtLeast(0)
                            )
                        )
                    }
                }
            }

            OpenRoutePlan(
                destination = destination,
                points = points,
                steps = steps,
                totalDistanceMeters = totalDistance,
                totalDurationSeconds = totalDuration
            )
        }.getOrNull()
    }

    internal fun formatOsrmInstruction(
        type: String,
        modifier: String,
        roadName: String,
        destinationName: String
    ): String {
        val roadSuffix = if (roadName.isNotBlank()) " onto $roadName" else ""
        val modClean = modifier.replace('_', ' ').trim()
        return when (type.lowercase(Locale.US)) {
            "depart" -> if (roadName.isNotBlank()) "Head on $roadName" else "Depart along route"
            "arrive" -> "Arrive at $destinationName"
            "turn" -> "Turn ${modClean.ifBlank { "ahead" }}$roadSuffix"
            "new name", "continue" -> "Continue${if (roadName.isNotBlank()) " on $roadName" else ""}"
            "merge" -> "Merge ${modClean.ifBlank { "" }}$roadSuffix".trim()
            "on ramp", "off ramp", "ramp" -> "Take ramp${if (modClean.isNotBlank()) " $modClean" else ""}$roadSuffix"
            "fork" -> "Keep ${modClean.ifBlank { "straight" }}$roadSuffix"
            "roundabout", "rotary" -> "Enter roundabout$roadSuffix"
            else -> if (roadName.isNotBlank()) "Proceed on $roadName" else "Proceed along route"
        }
    }

    private fun downsamplePoints(points: List<LatLngPoint>, maxPoints: Int): List<LatLngPoint> {
        if (points.size <= maxPoints) return points
        val step = (points.size - 1).toDouble() / (maxPoints - 1).toDouble()
        return List(maxPoints) { idx ->
            val targetIdx = (idx * step).roundToInt().coerceIn(0, points.lastIndex)
            points[targetIdx]
        }
    }
}
