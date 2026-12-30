package com.example.service

import android.os.SystemClock
import android.util.Log
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.RouteLaneSection
import com.example.state.RoutingFallbackNotice
import com.example.state.TwistyLevel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * TomTom Extended Routing API v1 client providing real-time + historic traffic routing
 * (`computeTravelTimeFor=all`), traffic delay calculation (`trafficDelayInSeconds`),
 * Avoid Tolls / Avoid Highways preferences, sanitized `vehicleHeading`, anti-detour alternative
 * ranking, and strict 10-second bounded turn-by-turn guidance requests.
 */
object TomTomRoutingClient {

    private const val TAG = "TomTomRoutingClient"
    const val PROVIDER_LABEL = "TomTom Traffic"
    const val OSRM_FALLBACK_PROVIDER_LABEL = "OSRM Fallback"
    const val ROUTE_REQUEST_TIMEOUT_MS: Long = 10_000L
    const val DEFAULT_MAX_ALTERNATIVES: Int = 2
    const val ANTI_DETOUR_MIN_DISTANCE_RATIO: Double = 1.25
    const val ANTI_DETOUR_MAX_ETA_PENALTY_SECONDS: Int = 120
    const val MAX_SAME_ROAD_SLIGHT_CONTINUATION_ANGLE_DEG: Double = 35.0

    data class RouteFetchOutcome(
        val routes: List<OpenRoutePlan>,
        val timedOut: Boolean = false,
        val networkError: Boolean = false,
        val usedOsrmFallback: Boolean = false,
        val fallbackReason: String? = null,
        val httpStatusCode: Int? = null
    )

    internal fun resolvePreFlightFallbackReason(): String? {
        if (MapsConfig.tomTomApiKey() == null) {
            return RoutingFallbackNotice.REASON_NO_TOMTOM_KEY
        }
        if (MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.ROUTING)) {
            return RoutingFallbackNotice.REASON_TOMTOM_QUOTA_OR_AUTH
        }
        return null
    }

    private val activeCalls: MutableSet<Call> = java.util.Collections.synchronizedSet(mutableSetOf())

    private val httpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 5L,
        readTimeoutSec = 8L
    ).newBuilder()
        .callTimeout(ROUTE_REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    /**
     * Immediately cancels all in-flight TomTom / OSRM routing OkHttp calls so manual reroutes
     * or timeouts never hang behind a stalled socket.
     */
    fun cancelInFlightCalls() {
        val snapshot = synchronized(activeCalls) { activeCalls.toList() }
        snapshot.forEach { call -> runCatching { call.cancel() } }
    }

    /**
     * Suspends until TomTom routing completes or the strict [timeoutMs] (`10,000 ms`) ceiling
     * expires. Cancelling the parent coroutine or hitting [timeoutMs] immediately cancels the
     * underlying OkHttp [Call] so cellular dead zones in garages/underpasses never wedge rerouting.
     */
    suspend fun fetchRoutesSuspend(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = RadarAppState.settings.value.avoidTolls,
        avoidHighways: Boolean = RadarAppState.settings.value.avoidHighways,
        vehicleHeadingDeg: Int? = null,
        maxAlternatives: Int = DEFAULT_MAX_ALTERNATIVES,
        timeoutMs: Long = ROUTE_REQUEST_TIMEOUT_MS,
        viaPoint: LatLngPoint? = null
    ): RouteFetchOutcome {
        val apiKey = MapsConfig.tomTomApiKey()
        val preFlightReason = resolvePreFlightFallbackReason()
        if (apiKey == null || preFlightReason != null) {
            return fetchOsrmFallbackRoutesSuspend(
                origin = origin,
                destination = destination,
                waypoint = waypoint,
                maxAlternatives = maxAlternatives,
                timeoutMs = timeoutMs,
                fallbackReason = preFlightReason ?: RoutingFallbackNotice.REASON_NO_TOMTOM_KEY,
                viaPoint = viaPoint
            )
        }
        val url = buildRoutingUrl(
            origin = origin,
            destination = destination,
            apiKey = apiKey,
            waypoint = waypoint,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            vehicleHeadingDeg = vehicleHeadingDeg,
            maxAlternatives = maxAlternatives,
            viaPoint = viaPoint
        )
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()

        val effectiveTimeoutMs = timeoutMs.coerceIn(1_000L, ROUTE_REQUEST_TIMEOUT_MS)
        val startMs = SystemClock.elapsedRealtime()
        var hitAuthOrQuota = false
        var activeCall: Call? = null
        val outcome = withTimeoutOrNull(effectiveTimeoutMs) {
            suspendCancellableCoroutine<RouteFetchOutcome> { cont ->
                val call = httpClient.newCall(req)
                activeCall = call
                activeCalls.add(call)
                cont.invokeOnCancellation {
                    activeCalls.remove(call)
                    runCatching { call.cancel() }
                }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        activeCalls.remove(call)
                        if (!cont.isActive) return
                        val elapsedMs = SystemClock.elapsedRealtime() - startMs
                        val isCallTimeout = e is java.io.InterruptedIOException ||
                            e.message?.contains("timeout", ignoreCase = true) == true
                        RadarAppState.recordTomTomApiResult(
                            latencyMs = elapsedMs,
                            networkError = true,
                            endpoint = "Routing"
                        )
                        Log.w(TAG, "TomTom routing request failed (timeout=$isCallTimeout)")
                        cont.resume(
                            RouteFetchOutcome(
                                routes = emptyList(),
                                timedOut = isCallTimeout,
                                networkError = true,
                                fallbackReason = RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE
                            )
                        )
                    }

                    override fun onResponse(call: Call, response: Response) {
                        activeCalls.remove(call)
                        val elapsedMs = SystemClock.elapsedRealtime() - startMs
                        val result = runCatching {
                            response.use { resp ->
                                if (!resp.isSuccessful) {
                                    val isAuthOrQuota = resp.code == 401 || resp.code == 403 || resp.code == 429
                                    if (isAuthOrQuota) {
                                        MapsConfig.recordUnauthorizedResponse(TomTomEndpointFamily.ROUTING)
                                        hitAuthOrQuota = true
                                    }
                                    RadarAppState.recordTomTomApiResult(
                                        httpCode = resp.code,
                                        latencyMs = elapsedMs,
                                        endpoint = "Routing"
                                    )
                                    Log.w(TAG, "TomTom routing HTTP ${resp.code}")
                                    RouteFetchOutcome(
                                        routes = emptyList(),
                                        timedOut = false,
                                        networkError = false,
                                        fallbackReason = if (isAuthOrQuota) {
                                            RoutingFallbackNotice.REASON_TOMTOM_QUOTA_OR_AUTH
                                        } else {
                                            RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE
                                        },
                                        httpStatusCode = resp.code
                                    )
                                } else {
                                    RadarAppState.recordTomTomApiResult(
                                        httpCode = resp.code,
                                        latencyMs = elapsedMs,
                                        endpoint = "Routing"
                                    )
                                    val body = resp.body?.string().orEmpty()
                                    val ranked = parseTomTomRoutesJson(body, destination, origin)
                                    RouteFetchOutcome(
                                        routes = ranked,
                                        timedOut = false,
                                        networkError = false,
                                        usedOsrmFallback = false,
                                        fallbackReason = if (ranked.isEmpty()) {
                                            RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE
                                        } else {
                                            null
                                        },
                                        httpStatusCode = resp.code
                                    )
                                }
                            }
                        }.getOrElse { err ->
                            val isCallTimeout = err is java.io.InterruptedIOException ||
                                err.message?.contains("timeout", ignoreCase = true) == true
                            RadarAppState.recordTomTomApiResult(
                                latencyMs = SystemClock.elapsedRealtime() - startMs,
                                networkError = true,
                                endpoint = "Routing"
                            )
                            Log.w(TAG, "TomTom routing response read failed")
                            RouteFetchOutcome(
                                routes = emptyList(),
                                timedOut = isCallTimeout,
                                networkError = true,
                                fallbackReason = RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE
                            )
                        }
                        if (cont.isActive) {
                            cont.resume(result)
                        }
                    }
                })
            }
        }
        if (outcome == null) {
            activeCall?.let { call ->
                activeCalls.remove(call)
                runCatching { call.cancel() }
            }
        }
        if (hitAuthOrQuota) {
            val remainingTimeoutMs = (effectiveTimeoutMs - (SystemClock.elapsedRealtime() - startMs)).coerceAtLeast(1_000L)
            return fetchOsrmFallbackRoutesSuspend(
                origin = origin,
                destination = destination,
                waypoint = waypoint,
                maxAlternatives = maxAlternatives,
                timeoutMs = remainingTimeoutMs,
                fallbackReason = RoutingFallbackNotice.REASON_TOMTOM_QUOTA_OR_AUTH,
                viaPoint = viaPoint
            )
        }
        if (outcome != null) return outcome

        val elapsedMs = SystemClock.elapsedRealtime() - startMs
        RadarAppState.recordTomTomApiResult(
            latencyMs = elapsedMs,
            networkError = true,
            endpoint = "Routing"
        )
        Log.w(TAG, "TomTom routing timed out after ${effectiveTimeoutMs}ms")
        return RouteFetchOutcome(
            routes = emptyList(),
            timedOut = true,
            networkError = true,
            fallbackReason = RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE
        )
    }

    /**
     * Fetches a single TomTom `routeType=thrilling` ("Driver's Route") alternative.
     * - Returns `null` immediately when TomTom is unavailable / OSRM fallback is active (zero OSRM calls).
     * - Attempts tuned `routeType=thrilling` with `hilliness` and `windingness` first; if the endpoint
     *   returns HTTP `400` or `422` (e.g., Orbis backend rejecting tuning params), automatically retries
     *   once with plain `routeType=thrilling` (`includeTuningParams = false`).
     * - Tags the returned [OpenRoutePlan] with `isDriversRoute = true`.
     */
    suspend fun fetchThrillingRouteSuspend(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = RadarAppState.settings.value.avoidTolls,
        avoidHighways: Boolean = RadarAppState.settings.value.avoidHighways,
        vehicleHeadingDeg: Int? = null,
        windingness: TwistyLevel = RadarAppState.settings.value.twistyWindingness,
        hilliness: TwistyLevel = RadarAppState.settings.value.twistyHilliness,
        timeoutMs: Long = ROUTE_REQUEST_TIMEOUT_MS,
        viaPoint: LatLngPoint? = null
    ): OpenRoutePlan? {
        val apiKey = MapsConfig.tomTomApiKey()
        if (apiKey == null || resolvePreFlightFallbackReason() != null) {
            return null
        }
        val effectiveTimeoutMs = timeoutMs.coerceIn(1_000L, ROUTE_REQUEST_TIMEOUT_MS)
        val startMs = SystemClock.elapsedRealtime()

        val tunedUrl = buildThrillingRoutingUrl(
            origin = origin,
            destination = destination,
            apiKey = apiKey,
            waypoint = waypoint,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            vehicleHeadingDeg = vehicleHeadingDeg,
            viaPoint = viaPoint,
            windingness = windingness,
            hilliness = hilliness,
            includeTuningParams = true
        )
        val (tunedPlan, tunedHttpCode) = executeThrillingRequestSuspend(
            url = tunedUrl,
            origin = origin,
            destination = destination,
            timeoutMs = effectiveTimeoutMs
        )
        if (tunedPlan != null) {
            return tunedPlan.copy(isDriversRoute = true)
        }
        if (shouldRetryThrillingWithoutTuningParams(tunedHttpCode, includeTuningParams = true)) {
            val remainingTimeoutMs = (effectiveTimeoutMs - (SystemClock.elapsedRealtime() - startMs))
                .coerceAtLeast(1_000L)
            Log.w(
                TAG,
                "TomTom thrilling HTTP $tunedHttpCode — retrying once with plain routeType=thrilling"
            )
            val plainUrl = buildThrillingRoutingUrl(
                origin = origin,
                destination = destination,
                apiKey = apiKey,
                waypoint = waypoint,
                avoidTolls = avoidTolls,
                avoidHighways = avoidHighways,
                vehicleHeadingDeg = vehicleHeadingDeg,
                viaPoint = viaPoint,
                windingness = null,
                hilliness = null,
                includeTuningParams = false
            )
            val (plainPlan, _) = executeThrillingRequestSuspend(
                url = plainUrl,
                origin = origin,
                destination = destination,
                timeoutMs = remainingTimeoutMs
            )
            return plainPlan?.copy(isDriversRoute = true)
        }
        return null
    }

    private suspend fun executeThrillingRequestSuspend(
        url: String,
        origin: LatLngPoint,
        destination: RouteDestination,
        timeoutMs: Long
    ): Pair<OpenRoutePlan?, Int?> {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()
        val effectiveTimeoutMs = timeoutMs.coerceIn(1_000L, ROUTE_REQUEST_TIMEOUT_MS)
        val startMs = SystemClock.elapsedRealtime()
        var activeCall: Call? = null
        val outcome = withTimeoutOrNull(effectiveTimeoutMs) {
            suspendCancellableCoroutine<Pair<OpenRoutePlan?, Int?>> { cont ->
                val call = httpClient.newCall(req)
                activeCall = call
                activeCalls.add(call)
                cont.invokeOnCancellation {
                    activeCalls.remove(call)
                    runCatching { call.cancel() }
                }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        activeCalls.remove(call)
                        if (!cont.isActive) return
                        RadarAppState.recordTomTomApiResult(
                            latencyMs = SystemClock.elapsedRealtime() - startMs,
                            networkError = true,
                            endpoint = "Routing"
                        )
                        Log.w(TAG, "TomTom thrilling routing request failed")
                        cont.resume(null to null)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        activeCalls.remove(call)
                        val elapsedMs = SystemClock.elapsedRealtime() - startMs
                        val result = runCatching {
                            response.use { resp ->
                                if (!resp.isSuccessful) {
                                    if (resp.code == 401 || resp.code == 403 || resp.code == 429) {
                                        MapsConfig.recordUnauthorizedResponse(TomTomEndpointFamily.ROUTING)
                                    }
                                    RadarAppState.recordTomTomApiResult(
                                        httpCode = resp.code,
                                        latencyMs = elapsedMs,
                                        endpoint = "Routing"
                                    )
                                    Log.w(TAG, "TomTom thrilling routing HTTP ${resp.code}")
                                    null to resp.code
                                } else {
                                    RadarAppState.recordTomTomApiResult(
                                        httpCode = resp.code,
                                        latencyMs = elapsedMs,
                                        endpoint = "Routing"
                                    )
                                    val body = resp.body?.string().orEmpty()
                                    val parsed = parseTomTomRoutesJson(body, destination, origin)
                                        .firstOrNull()
                                        ?.copy(isDriversRoute = true)
                                    parsed to resp.code
                                }
                            }
                        }.getOrElse {
                            RadarAppState.recordTomTomApiResult(
                                latencyMs = SystemClock.elapsedRealtime() - startMs,
                                networkError = true,
                                endpoint = "Routing"
                            )
                            Log.w(TAG, "TomTom thrilling routing response read failed")
                            null to null
                        }
                        if (cont.isActive) {
                            cont.resume(result)
                        }
                    }
                })
            }
        }
        if (outcome == null) {
            activeCall?.let { call ->
                activeCalls.remove(call)
                runCatching { call.cancel() }
            }
            RadarAppState.recordTomTomApiResult(
                latencyMs = SystemClock.elapsedRealtime() - startMs,
                networkError = true,
                endpoint = "Routing"
            )
            Log.w(TAG, "TomTom thrilling routing timed out after ${effectiveTimeoutMs}ms")
            return null to null
        }
        return outcome
    }

    fun fetchRoutes(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = RadarAppState.settings.value.avoidTolls,
        avoidHighways: Boolean = RadarAppState.settings.value.avoidHighways,
        vehicleHeadingDeg: Int? = null,
        maxAlternatives: Int = DEFAULT_MAX_ALTERNATIVES,
        viaPoint: LatLngPoint? = null
    ): List<OpenRoutePlan> {
        val apiKey = MapsConfig.tomTomApiKey()
        if (apiKey == null || MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.ROUTING)) {
            return fetchOsrmFallbackRoutes(
                origin = origin,
                destination = destination,
                waypoint = waypoint,
                maxAlternatives = maxAlternatives,
                viaPoint = viaPoint
            )
        }
        val url = buildRoutingUrl(
            origin = origin,
            destination = destination,
            apiKey = apiKey,
            waypoint = waypoint,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            vehicleHeadingDeg = vehicleHeadingDeg,
            maxAlternatives = maxAlternatives,
            viaPoint = viaPoint
        )

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()

        val startMs = SystemClock.elapsedRealtime()
        var hitUnauthorized = false
        val call = httpClient.newCall(req)
        activeCalls.add(call)
        val routes = try {
            runCatching {
                call.execute().use { resp ->
                    val elapsedMs = SystemClock.elapsedRealtime() - startMs
                    if (!resp.isSuccessful) {
                        if (resp.code == 401 || resp.code == 403 || resp.code == 429) {
                            MapsConfig.recordUnauthorizedResponse(TomTomEndpointFamily.ROUTING)
                            hitUnauthorized = true
                        }
                        RadarAppState.recordTomTomApiResult(
                            httpCode = resp.code,
                            latencyMs = elapsedMs,
                            endpoint = "Routing"
                        )
                        Log.w(TAG, "TomTom routing HTTP ${resp.code}")
                        return@runCatching emptyList()
                    }
                    RadarAppState.recordTomTomApiResult(
                        httpCode = resp.code,
                        latencyMs = elapsedMs,
                        endpoint = "Routing"
                    )
                    val body = resp.body?.string().orEmpty()
                    parseTomTomRoutesJson(body, destination, origin)
                }
            }.onFailure {
                RadarAppState.recordTomTomApiResult(
                    latencyMs = SystemClock.elapsedRealtime() - startMs,
                    networkError = true,
                    endpoint = "Routing"
                )
                Log.w(TAG, "TomTom routing request failed")
            }.getOrDefault(emptyList())
        } finally {
            activeCalls.remove(call)
        }

        if (hitUnauthorized) {
            return fetchOsrmFallbackRoutes(
                origin = origin,
                destination = destination,
                waypoint = waypoint,
                maxAlternatives = maxAlternatives,
                viaPoint = viaPoint
            )
        }
        return routes
    }

    internal fun buildOsrmFallbackUrl(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint? = null,
        maxAlternatives: Int = DEFAULT_MAX_ALTERNATIVES,
        viaPoint: LatLngPoint? = null
    ): String {
        val orderedPoints = buildList {
            add(origin)
            if (viaPoint != null) add(viaPoint)
            if (waypoint != null) add(waypoint)
            add(LatLngPoint(destination.lat, destination.lng))
        }
        val coords = orderedPoints.joinToString(";") { pt ->
            String.format(Locale.US, "%.6f,%.6f", pt.lng, pt.lat)
        }
        val alternatives = if (waypoint == null && viaPoint == null && maxAlternatives > 0) "true" else "false"
        return "${MapsConfig.OSRM_ROUTING_BASE_URL}/$coords?overview=full&geometries=geojson&steps=true&alternatives=$alternatives"
    }

    internal suspend fun fetchOsrmFallbackRoutesSuspend(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint?,
        maxAlternatives: Int,
        timeoutMs: Long,
        fallbackReason: String? = null,
        viaPoint: LatLngPoint? = null
    ): RouteFetchOutcome {
        val resolvedFallbackReason = fallbackReason
            ?: resolvePreFlightFallbackReason()
            ?: RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE
        val url = buildOsrmFallbackUrl(
            origin = origin,
            destination = destination,
            waypoint = waypoint,
            maxAlternatives = maxAlternatives,
            viaPoint = viaPoint
        )
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()
        val effectiveTimeoutMs = timeoutMs.coerceIn(1_000L, ROUTE_REQUEST_TIMEOUT_MS)
        var activeCall: Call? = null
        val outcome = withTimeoutOrNull(effectiveTimeoutMs) {
            suspendCancellableCoroutine<RouteFetchOutcome> { cont ->
                val call = httpClient.newCall(req)
                activeCall = call
                activeCalls.add(call)
                cont.invokeOnCancellation {
                    activeCalls.remove(call)
                    runCatching { call.cancel() }
                }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        activeCalls.remove(call)
                        if (!cont.isActive) return
                        val isCallTimeout = e is java.io.InterruptedIOException ||
                            e.message?.contains("timeout", ignoreCase = true) == true
                        cont.resume(
                            RouteFetchOutcome(
                                routes = emptyList(),
                                timedOut = isCallTimeout,
                                networkError = true,
                                usedOsrmFallback = false,
                                fallbackReason = resolvedFallbackReason
                            )
                        )
                    }

                    override fun onResponse(call: Call, response: Response) {
                        activeCalls.remove(call)
                        val result = runCatching {
                            response.use { resp ->
                                if (!resp.isSuccessful) {
                                    RouteFetchOutcome(
                                        routes = emptyList(),
                                        timedOut = false,
                                        networkError = true,
                                        usedOsrmFallback = false,
                                        fallbackReason = resolvedFallbackReason,
                                        httpStatusCode = resp.code
                                    )
                                } else {
                                    val body = resp.body?.string().orEmpty()
                                    val parsed = parseOsrmRoutesJson(body, destination, origin)
                                    RouteFetchOutcome(
                                        routes = parsed,
                                        timedOut = false,
                                        networkError = false,
                                        usedOsrmFallback = parsed.isNotEmpty(),
                                        fallbackReason = resolvedFallbackReason,
                                        httpStatusCode = resp.code
                                    )
                                }
                            }
                        }.getOrElse {
                            RouteFetchOutcome(
                                routes = emptyList(),
                                timedOut = false,
                                networkError = true,
                                usedOsrmFallback = false,
                                fallbackReason = resolvedFallbackReason
                            )
                        }
                        if (cont.isActive) cont.resume(result)
                    }
                })
            }
        }
        if (outcome == null) {
            activeCall?.let { call ->
                activeCalls.remove(call)
                runCatching { call.cancel() }
            }
        }
        return outcome ?: RouteFetchOutcome(
            routes = emptyList(),
            timedOut = true,
            networkError = true,
            usedOsrmFallback = false,
            fallbackReason = resolvedFallbackReason
        )
    }

    internal fun fetchOsrmFallbackRoutes(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint?,
        maxAlternatives: Int,
        viaPoint: LatLngPoint? = null
    ): List<OpenRoutePlan> {
        val url = buildOsrmFallbackUrl(
            origin = origin,
            destination = destination,
            waypoint = waypoint,
            maxAlternatives = maxAlternatives,
            viaPoint = viaPoint
        )
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()
        val call = httpClient.newCall(req)
        activeCalls.add(call)
        return try {
            runCatching {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching emptyList()
                    parseOsrmRoutesJson(resp.body?.string().orEmpty(), destination, origin)
                }
            }.getOrDefault(emptyList())
        } finally {
            activeCalls.remove(call)
        }
    }

    internal fun parseOsrmRoutesJson(
        rawJson: String,
        destination: RouteDestination,
        origin: LatLngPoint
    ): List<OpenRoutePlan> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val routes = root.optJSONArray("routes") ?: return emptyList()
            val parsedList = buildList {
                for (i in 0 until routes.length()) {
                    val routeObj = routes.optJSONObject(i) ?: continue
                    val distMeters = routeObj.optDouble("distance", 0.0).roundToInt().coerceAtLeast(0)
                    val durationSec = routeObj.optDouble("duration", 1.0).roundToInt().coerceAtLeast(1)
                    val coords = routeObj.optJSONObject("geometry")?.optJSONArray("coordinates")
                    val points = buildList {
                        if (coords != null) {
                            for (c in 0 until coords.length()) {
                                val pair = coords.optJSONArray(c) ?: continue
                                if (pair.length() < 2) continue
                                val lng = pair.optDouble(0, Double.NaN)
                                val lat = pair.optDouble(1, Double.NaN)
                                if (lat.isFinite() && lng.isFinite()) add(LatLngPoint(lat, lng))
                            }
                        }
                    }.ifEmpty { listOf(origin, LatLngPoint(destination.lat, destination.lng)) }

                    val steps = mutableListOf<OpenRouteStep>()
                    var primaryRoad = ""
                    var offsetMeters = 0
                    var cumulativeSec = 0
                    val legs = routeObj.optJSONArray("legs")
                    if (legs != null) {
                        for (l in 0 until legs.length()) {
                            val leg = legs.optJSONObject(l) ?: continue
                            val legSteps = leg.optJSONArray("steps") ?: continue
                            for (s in 0 until legSteps.length()) {
                                val stepObj = legSteps.optJSONObject(s) ?: continue
                                val maneuver = stepObj.optJSONObject("maneuver")
                                val type = maneuver?.optString("type", "").orEmpty()
                                val modifier = maneuver?.optString("modifier", "").orEmpty()
                                val direction = mapOsrmManeuver(type, modifier)
                                val destinationsRaw = stepObj.optString("destinations", "").trim()
                                val exitsRaw = stepObj.optString("exits", "").trim()
                                val exitNumber = exitsRaw.takeIf { it.isNotBlank() }?.let(::normalizeExitNumber)
                                    ?: if (type.equals("off ramp", ignoreCase = true) || type.equals("motorway_exit", ignoreCase = true)) {
                                        extractExitNumber(
                                            explicitExitNumber = null,
                                            signpostExitNumber = null,
                                            maneuverRaw = type,
                                            message = destinationsRaw
                                        )
                                    } else {
                                        null
                                    }
                                val rawName = sanitizeRoutingRoadLabel(stepObj.optString("name", "").trim())
                                val rawRef = sanitizeRoutingRoadLabel(stepObj.optString("ref", "").trim())
                                val cleanedDestinations = UniversalRoadFormatter.cleanLeakedParenthesizedSignageAndCoSignedRoutes(
                                    UniversalRoadFormatter.rewriteTappanZeeAliases(destinationsRaw)
                                ).ifBlank { UniversalRoadFormatter.rewriteTappanZeeAliases(destinationsRaw) }
                                val baseRoadName = rawName.ifBlank { rawRef }
                                val isOsrmInterchange = type.equals("fork", ignoreCase = true) ||
                                    type.equals("off ramp", ignoreCase = true) ||
                                    type.equals("on ramp", ignoreCase = true) ||
                                    type.equals("merge", ignoreCase = true) ||
                                    type.equals("new name", ignoreCase = true)
                                val destinationShield = if (cleanedDestinations.isNotBlank() && (isOsrmInterchange || baseRoadName.isBlank())) {
                                    extractPromotedDestinationShield(
                                        currentRoadLabel = baseRoadName,
                                        signpostText = cleanedDestinations,
                                        message = ""
                                    )
                                } else {
                                    null
                                }
                                val roadName = when {
                                    destinationShield != null && (baseRoadName.isBlank() || isOsrmInterchange) -> destinationShield
                                    baseRoadName.isNotBlank() -> baseRoadName
                                    cleanedDestinations.isNotBlank() -> cleanedDestinations
                                        .substringBefore(':')
                                        .substringBefore(',')
                                        .substringBefore('/')
                                        .trim()
                                        .let { sanitizeRoutingRoadLabel(AddressDisplayFormatter.normalizeTriStateRoadName(it).ifBlank { it }) }
                                    else -> ""
                                }
                                if (primaryRoad.isBlank() && roadName.isNotBlank() && direction != ManeuverDirection.DEPART) {
                                    primaryRoad = roadName
                                }
                                val locArr = maneuver?.optJSONArray("location")
                                val mLng = locArr?.optDouble(0, destination.lng) ?: destination.lng
                                val mLat = locArr?.optDouble(1, destination.lat) ?: destination.lat
                                val segDist = stepObj.optDouble("distance", 0.0).roundToInt().coerceAtLeast(0)
                                val segDur = stepObj.optDouble("duration", 0.0).roundToInt().coerceAtLeast(0)
                                val rawInstruction = when (direction) {
                                    ManeuverDirection.ARRIVE -> "Arrive at ${destination.name}"
                                    ManeuverDirection.DEPART -> if (roadName.isNotBlank()) "Head on $roadName" else "Depart"
                                    else -> when {
                                        exitNumber != null && roadName.isNotBlank() -> "Exit $exitNumber onto $roadName"
                                        exitNumber != null -> "Take Exit $exitNumber"
                                        roadName.isNotBlank() -> "${direction.shortLabel} onto $roadName"
                                        else -> direction.shortLabel
                                    }
                                }
                                val instruction = normalizeRoutingInstructionText(
                                    rawMessage = rawInstruction,
                                    direction = direction,
                                    roadLabel = roadName
                                )
                                val isHighwayApproach = exitNumber != null ||
                                    direction == ManeuverDirection.RAMP_LEFT ||
                                    direction == ManeuverDirection.RAMP_RIGHT ||
                                    rawRef.startsWith("I-", ignoreCase = true) ||
                                    rawRef.startsWith("US-", ignoreCase = true) ||
                                    roadName.startsWith("I-", ignoreCase = true) ||
                                    roadName.startsWith("US-", ignoreCase = true)
                                val prevOsrmStep = steps.lastOrNull()
                                val incomingOsrmRoad = steps.asReversed()
                                    .firstOrNull { it.roadName.isNotBlank() }
                                    ?.roadName
                                    .orEmpty()
                                val osrmSyntheticManeuver = when {
                                    type.equals("fork", ignoreCase = true) && modifier.equals("slight right", ignoreCase = true) -> "KEEP_RIGHT"
                                    (type.equals("continue", ignoreCase = true) || type.equals("new name", ignoreCase = true)) &&
                                        modifier.equals("slight right", ignoreCase = true) -> "SLIGHT_RIGHT"
                                    else -> ""
                                }
                                if (osrmSyntheticManeuver.isNotEmpty() &&
                                    prevOsrmStep != null &&
                                    prevOsrmStep.maneuverDirection != ManeuverDirection.ARRIVE &&
                                    isSameRoadSlightRightInterchangeContinuation(
                                        incomingRoadName = incomingOsrmRoad,
                                        candidateRoadName = roadName,
                                        maneuverRaw = osrmSyntheticManeuver,
                                        mappedDirection = direction,
                                        turnAngleDeg = null,
                                        exitNumber = exitNumber,
                                        signpostText = destinationsRaw,
                                        message = instruction
                                    )
                                ) {
                                    steps[steps.lastIndex] = prevOsrmStep.copy(
                                        distanceMeters = prevOsrmStep.distanceMeters + segDist,
                                        durationSeconds = prevOsrmStep.durationSeconds + segDur
                                    )
                                } else {
                                    steps.add(
                                        OpenRouteStep(
                                            instruction = instruction,
                                            roadName = roadName,
                                            maneuverLat = mLat,
                                            maneuverLng = mLng,
                                            distanceMeters = segDist,
                                            durationSeconds = segDur,
                                            maneuverDirection = direction,
                                            exitNumber = exitNumber,
                                            routeOffsetMeters = offsetMeters,
                                            cumulativeTravelTimeSeconds = cumulativeSec,
                                            isHighwayApproach = isHighwayApproach
                                        )
                                    )
                                }
                                offsetMeters += segDist
                                cumulativeSec += segDur
                            }
                        }
                    }

                    add(
                        OpenRoutePlan(
                            destination = destination,
                            points = points,
                            steps = steps,
                            totalDistanceMeters = distMeters,
                            totalDurationSeconds = durationSec,
                            routeSummary = primaryRoad.ifBlank { "OSRM route" },
                            routingProvider = OSRM_FALLBACK_PROVIDER_LABEL
                        )
                    )
                }
            }
            rankRoutesAntiDetour(parsedList)
        }.getOrDefault(emptyList())
    }

    private fun mapOsrmManeuver(type: String, modifier: String): ManeuverDirection {
        val t = type.trim().lowercase(Locale.US)
        val m = modifier.trim().lowercase(Locale.US)
        return when {
            t == "arrive" -> ManeuverDirection.ARRIVE
            t == "depart" -> ManeuverDirection.DEPART
            t.contains("roundabout") || t == "rotary" -> ManeuverDirection.ROUNDABOUT
            t == "merge" -> ManeuverDirection.MERGE
            t == "off ramp" -> if (m.contains("left")) ManeuverDirection.RAMP_LEFT else ManeuverDirection.RAMP_RIGHT
            t == "fork" -> if (m.contains("left")) ManeuverDirection.FORK_LEFT else ManeuverDirection.FORK_RIGHT
            m == "uturn" -> ManeuverDirection.U_TURN
            m == "sharp left" -> ManeuverDirection.SHARP_LEFT
            m == "sharp right" -> ManeuverDirection.SHARP_RIGHT
            m == "slight left" -> ManeuverDirection.SLIGHT_LEFT
            m == "slight right" -> ManeuverDirection.SLIGHT_RIGHT
            m == "left" -> ManeuverDirection.LEFT
            m == "right" -> ManeuverDirection.RIGHT
            else -> ManeuverDirection.STRAIGHT
        }
    }

    internal fun buildRoutingUrl(
        origin: LatLngPoint,
        destination: RouteDestination,
        apiKey: String,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        vehicleHeadingDeg: Int? = null,
        maxAlternatives: Int = DEFAULT_MAX_ALTERNATIVES,
        viaPoint: LatLngPoint? = null
    ): String {
        val orderedPoints = buildList {
            add(origin)
            if (viaPoint != null) add(viaPoint)
            if (waypoint != null) add(waypoint)
            add(LatLngPoint(destination.lat, destination.lng))
        }
        val locations = orderedPoints.joinToString(":") { pt ->
            String.format(Locale.US, "%.6f,%.6f", pt.lat, pt.lng)
        }
        val safeMaxAlternatives = maxAlternatives.coerceIn(0, 5)
        val alternativesParam = if (waypoint == null && viaPoint == null && safeMaxAlternatives > 0) {
            "&maxAlternatives=$safeMaxAlternatives"
        } else {
            ""
        }
        val normalizedHeading = vehicleHeadingDeg?.let { ((it % 360) + 360) % 360 }
        val headingParam = if (normalizedHeading != null) "&vehicleHeading=$normalizedHeading" else ""
        val avoidList = buildList {
            if (avoidTolls) add("tollRoads")
            if (avoidHighways) add("motorways")
        }
        val avoidParam = avoidList.joinToString("") { "&avoid=$it" }
        return "${MapsConfig.TOMTOM_ROUTING_BASE_URL}/$locations/json" +
            "?key=$apiKey" +
            "&traffic=true" +
            "&departAt=now" +
            "&computeTravelTimeFor=all" +
            "&instructionsType=text" +
            "&sectionType=lanes" +
            "&sectionType=motorway" +
            "&sectionType=traffic" +
            "&sectionType=tunnel" +
            "&routeType=fastest" +
            "&travelMode=car" +
            headingParam +
            avoidParam +
            alternativesParam
    }

    internal fun shouldRetryThrillingWithoutTuningParams(
        httpStatusCode: Int?,
        includeTuningParams: Boolean
    ): Boolean = includeTuningParams && (httpStatusCode == 400 || httpStatusCode == 422)

    internal fun buildThrillingRoutingUrl(
        origin: LatLngPoint,
        destination: RouteDestination,
        apiKey: String,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        vehicleHeadingDeg: Int? = null,
        viaPoint: LatLngPoint? = null,
        windingness: TwistyLevel? = TwistyLevel.NORMAL,
        hilliness: TwistyLevel? = TwistyLevel.NORMAL,
        includeTuningParams: Boolean = true
    ): String {
        val orderedPoints = buildList {
            add(origin)
            if (viaPoint != null) add(viaPoint)
            if (waypoint != null) add(waypoint)
            add(LatLngPoint(destination.lat, destination.lng))
        }
        val locations = orderedPoints.joinToString(":") { pt ->
            String.format(Locale.US, "%.6f,%.6f", pt.lat, pt.lng)
        }
        val normalizedHeading = vehicleHeadingDeg?.let { ((it % 360) + 360) % 360 }
        val headingParam = if (normalizedHeading != null) "&vehicleHeading=$normalizedHeading" else ""
        val avoidList = buildList {
            if (avoidTolls) add("tollRoads")
            if (avoidHighways) add("motorways")
        }
        val avoidParam = avoidList.joinToString("") { "&avoid=$it" }
        val tuningParams = if (includeTuningParams) {
            buildString {
                hilliness?.let { append("&hilliness=${it.apiParam}") }
                windingness?.let { append("&windingness=${it.apiParam}") }
            }
        } else {
            ""
        }
        return "${MapsConfig.TOMTOM_ROUTING_BASE_URL}/$locations/json" +
            "?key=$apiKey" +
            "&traffic=true" +
            "&departAt=now" +
            "&computeTravelTimeFor=all" +
            "&instructionsType=text" +
            "&sectionType=lanes" +
            "&sectionType=motorway" +
            "&sectionType=traffic" +
            "&sectionType=tunnel" +
            "&routeType=thrilling" +
            "&maxAlternatives=0" +
            "&travelMode=car" +
            tuningParams +
            headingParam +
            avoidParam
    }

    /**
     * Ranks returned TomTom routes while rejecting substantially longer detours (`>= 25%` longer
     * distance than a shorter alternative that is within `<= 120 seconds` of the fastest ETA).
     * Among qualifying non-detour routes, promotes the fastest ETA to index `0` while keeping all
     * remaining alternatives available for Route Overview selection.
     */
    internal fun rankRoutesAntiDetour(routes: List<OpenRoutePlan>): List<OpenRoutePlan> {
        if (routes.size <= 1) return routes
        val byFastest = routes.sortedWith(
            compareBy<OpenRoutePlan>({ it.totalDurationSeconds }, { it.totalDistanceMeters })
        )
        val fastestDurationSec = byFastest.first().totalDurationSeconds
        val qualifyingWithinEta = byFastest.filter {
            it.totalDurationSeconds <= fastestDurationSec + ANTI_DETOUR_MAX_ETA_PENALTY_SECONDS
        }
        val shortestQualifyingDist = qualifyingWithinEta
            .filter { it.totalDistanceMeters > 0 }
            .minOfOrNull { it.totalDistanceMeters }
            ?: return byFastest

        // A route is a longer detour if distance >= 1.25 * shortestQualifyingDist (exact: dist * 4 >= shortest * 5)
        val nonDetourQualifying = qualifyingWithinEta.filter {
            it.totalDistanceMeters <= 0 ||
                it.totalDistanceMeters.toLong() * 4L < shortestQualifyingDist.toLong() * 5L
        }
        val primary = nonDetourQualifying.firstOrNull() ?: byFastest.first()
        if (primary === byFastest.first()) return byFastest
        return buildList(byFastest.size) {
            add(primary)
            byFastest.forEach { candidate ->
                if (candidate !== primary) add(candidate)
            }
        }
    }

    private val EXIT_NUMBER_REGEX = Regex(
        pattern = """\bexit\s+([0-9]+[A-Za-z]?(?:-[0-9]+[A-Za-z]?)?)\b""",
        option = RegexOption.IGNORE_CASE
    )

    internal fun extractExitNumber(
        explicitExitNumber: String?,
        signpostExitNumber: String?,
        maneuverRaw: String,
        message: String
    ): String? {
        val direct = explicitExitNumber?.trim()?.takeIf { it.isNotBlank() }
            ?: signpostExitNumber?.trim()?.takeIf { it.isNotBlank() }
        if (direct != null) return normalizeExitNumber(direct)

        val upperManeuver = maneuverRaw.trim().uppercase(Locale.US)
        val looksLikeHighwayExit = upperManeuver.contains("EXIT") ||
            upperManeuver.contains("RAMP") ||
            upperManeuver.contains("MOTORWAY")
        if (!looksLikeHighwayExit) return null

        val match = EXIT_NUMBER_REGEX.find(message) ?: return null
        return normalizeExitNumber(match.groupValues[1])
    }

    private val DISPLAY_EXIT_NUMBER_REGEX = Regex(
        pattern = """\b(?:take\s+)?exit\s+(\d+[A-Za-z]?)\b""",
        option = RegexOption.IGNORE_CASE
    )

    internal fun resolveDisplayExitNumber(
        strictExitNumber: String?,
        maneuverRaw: String,
        message: String,
        instruction: String? = null,
        roadName: String? = null
    ): String? {
        if (!strictExitNumber.isNullOrBlank()) return strictExitNumber.trim()
        if (maneuverRaw.contains("ROUNDABOUT", ignoreCase = true)) return null
        val candidates = listOf(message, instruction, roadName)
        for (candidate in candidates) {
            if (candidate.isNullOrBlank()) continue
            val match = DISPLAY_EXIT_NUMBER_REGEX.find(candidate)
            if (match != null) {
                return normalizeExitNumber(match.groupValues[1])
            }
        }
        return null
    }

    private fun normalizeExitNumber(raw: String): String {
        val cleaned = raw.trim().removePrefix("Exit").removePrefix("EXIT").removePrefix("exit").trim()
        return cleaned.uppercase(Locale.US)
    }

    internal fun parseTomTomRoutesJson(
        rawJson: String,
        destination: RouteDestination,
        origin: LatLngPoint
    ): List<OpenRoutePlan> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val routes = root.optJSONArray("routes") ?: return emptyList()
            val parsedList = buildList {
                for (i in 0 until routes.length()) {
                    val routeObj = routes.optJSONObject(i) ?: continue
                    val parsed = parseSingleRoute(routeObj, destination, origin)
                    if (parsed != null) add(parsed)
                }
            }
            rankRoutesAntiDetour(parsedList)
        }.getOrDefault(emptyList())
    }

    private fun parseSingleRoute(
        routeObj: JSONObject,
        destination: RouteDestination,
        origin: LatLngPoint
    ): OpenRoutePlan? {
        val summary = routeObj.optJSONObject("summary") ?: return null
        val totalDistance = summary.optInt("lengthInMeters", 0).coerceAtLeast(0)
        val totalDuration = summary.optInt("travelTimeInSeconds", 0).coerceAtLeast(1)
        val trafficDelaySec = summary.optInt("trafficDelayInSeconds", 0).coerceAtLeast(0)
        val historicDurationSec = summary.optInt("historicTrafficTravelTimeInSeconds", 0).coerceAtLeast(0)
        val noTrafficDurationSec = summary.optInt("noTrafficTravelTimeInSeconds", 0).coerceAtLeast(0)
        val liveTrafficIncidentsSec = summary.optInt("liveTrafficIncidentsTravelTimeInSeconds", 0).coerceAtLeast(0)

        val points = buildList {
            val legs = routeObj.optJSONArray("legs")
            if (legs != null) {
                for (lIdx in 0 until legs.length()) {
                    val leg = legs.optJSONObject(lIdx) ?: continue
                    val legPoints = leg.optJSONArray("points") ?: continue
                    for (pIdx in 0 until legPoints.length()) {
                        val pt = legPoints.optJSONObject(pIdx) ?: continue
                        val lat = pt.optDouble("latitude", Double.NaN)
                        val lng = pt.optDouble("longitude", Double.NaN)
                        if (lat.isFinite() && lng.isFinite()) {
                            add(LatLngPoint(lat, lng))
                        }
                    }
                }
            }
        }.ifEmpty { listOf(origin, LatLngPoint(destination.lat, destination.lng)) }

        val guidance = routeObj.optJSONObject("guidance")
        val rawInstructions = guidance?.optJSONArray("instructions")
        val steps = mutableListOf<OpenRouteStep>()
        var primaryRoadSummary = ""

        if (rawInstructions != null && rawInstructions.length() > 0) {
            val count = rawInstructions.length()
            for (i in 0 until count) {
                val ins = rawInstructions.optJSONObject(i) ?: continue
                val maneuverRaw = ins.optString("maneuver", "")
                val rawMessage = ins.optString("message", "").trim()
                val turnAngleDeg = if (ins.has("turnAngleInDecimalDegrees") && !ins.isNull("turnAngleInDecimalDegrees")) {
                    ins.optDouble("turnAngleInDecimalDegrees", Double.NaN).takeIf { it.isFinite() }
                } else {
                    null
                }
                val direction = mapTomTomManeuver(
                    maneuver = maneuverRaw,
                    message = rawMessage,
                    turnAngleDeg = turnAngleDeg
                )
                val rawStreet = ins.optString("street", "").trim()
                val street = sanitizeRoutingRoadLabel(rawStreet)
                val roadNumbersArr = ins.optJSONArray("roadNumbers")
                val rawRoadNumbers = buildList {
                    if (roadNumbersArr != null) {
                        for (rIdx in 0 until roadNumbersArr.length()) {
                            val token = roadNumbersArr.optString(rIdx, "").trim()
                            if (token.isNotEmpty()) add(token)
                        }
                    }
                }
                val resolvedRoadNumbers = resolveCoSignedRoadNumbers(
                    rawRoadNumbers = rawRoadNumbers,
                    street = rawStreet
                )
                val roadNum = resolvedRoadNumbers.firstOrNull().orEmpty()
                val baseRoadLabel = buildCoSignedBaseRoadLabel(
                    roadNumbers = resolvedRoadNumbers,
                    street = street
                )
                val signpostObj = ins.optJSONObject("signpost")
                val rawSignpostText = ins.optString("signpostText", "").trim()
                    .ifBlank { signpostObj?.optString("signpostText", "")?.trim().orEmpty() }
                    .ifBlank { signpostObj?.optString("towardName", "")?.trim().orEmpty() }
                val signpostText = UniversalRoadFormatter.cleanLeakedParenthesizedSignageAndCoSignedRoutes(
                    UniversalRoadFormatter.rewriteTappanZeeAliases(rawSignpostText)
                ).ifBlank { UniversalRoadFormatter.rewriteTappanZeeAliases(rawSignpostText) }

                val upperManeuver = maneuverRaw.trim().uppercase(Locale.US)
                val isInterchangeManeuver = upperManeuver.contains("KEEP_LEFT") ||
                    upperManeuver.contains("KEEP_RIGHT") ||
                    upperManeuver.contains("SWITCH_MOTORWAY") ||
                    upperManeuver.contains("MOTORWAY_EXIT") ||
                    upperManeuver.contains("EXIT_LEFT") ||
                    upperManeuver.contains("EXIT_RIGHT") ||
                    upperManeuver.contains("ENTER_MOTORWAY") ||
                    upperManeuver.contains("ENTER_HIGHWAY") ||
                    upperManeuver.contains("BEAR_LEFT") ||
                    upperManeuver.contains("BEAR_RIGHT") ||
                    direction == ManeuverDirection.FORK_LEFT ||
                    direction == ManeuverDirection.FORK_RIGHT ||
                    direction == ManeuverDirection.RAMP_LEFT ||
                    direction == ManeuverDirection.RAMP_RIGHT ||
                    direction == ManeuverDirection.MERGE
                val promotedInterchangeShield = if (isInterchangeManeuver) {
                    extractPromotedDestinationShield(
                        currentRoadLabel = baseRoadLabel,
                        signpostText = signpostText,
                        message = rawMessage
                    )
                } else {
                    null
                }
                val fallbackOntoTarget = if (
                    promotedInterchangeShield == null &&
                    baseRoadLabel.isBlank() &&
                    direction != ManeuverDirection.ARRIVE
                ) {
                    extractOntoRoadFromRoutingMessage(rawMessage)
                } else {
                    ""
                }
                val roadLabel = sanitizeRoutingRoadLabel(
                    promotedInterchangeShield ?: baseRoadLabel.ifBlank { fallbackOntoTarget }
                )
                if (primaryRoadSummary.isBlank() && roadLabel.isNotBlank() && direction != ManeuverDirection.DEPART) {
                    primaryRoadSummary = roadLabel
                }

                val ptObj = ins.optJSONObject("point")
                val mLat = ptObj?.optDouble("latitude", destination.lat) ?: destination.lat
                val mLng = ptObj?.optDouble("longitude", destination.lng) ?: destination.lng

                val offsetMeters = ins.optInt("routeOffsetInMeters", 0).coerceAtLeast(0)
                val nextOffsetMeters = if (i + 1 < count) {
                    rawInstructions.optJSONObject(i + 1)
                        ?.optInt("routeOffsetInMeters", totalDistance)
                        ?.coerceAtLeast(offsetMeters)
                        ?: totalDistance
                } else {
                    totalDistance
                }
                val segDist = (nextOffsetMeters - offsetMeters).coerceAtLeast(0)

                val hasExplicitTime = ins.has("travelTimeInSeconds")
                val timeSec = ins.optInt("travelTimeInSeconds", 0).coerceAtLeast(0)
                val nextTimeSec = if (i + 1 < count) {
                    rawInstructions.optJSONObject(i + 1)
                        ?.optInt("travelTimeInSeconds", totalDuration)
                        ?.coerceAtLeast(timeSec)
                        ?: totalDuration
                } else {
                    totalDuration
                }
                val segDur = (nextTimeSec - timeSec).coerceAtLeast(0)

                val fallbackMessage = when (direction) {
                    ManeuverDirection.ARRIVE -> "Arrive at ${destination.name}"
                    ManeuverDirection.DEPART -> if (roadLabel.isNotBlank()) "Head on $roadLabel" else "Depart"
                    else -> if (roadLabel.isNotBlank()) "${direction.shortLabel} onto $roadLabel" else direction.shortLabel
                }
                val message = normalizeRoutingInstructionText(
                    rawMessage = rawMessage.ifBlank { fallbackMessage },
                    direction = direction,
                    roadLabel = roadLabel
                )

                val exitNumber = extractExitNumber(
                    explicitExitNumber = ins.optString("exitNumber", ""),
                    signpostExitNumber = signpostObj?.optString("exitNumber", ""),
                    maneuverRaw = maneuverRaw,
                    message = message
                )

                val isHighwayApproach = exitNumber != null ||
                    upperManeuver.contains("MOTORWAY") ||
                    upperManeuver.contains("HIGHWAY") ||
                    direction == ManeuverDirection.RAMP_LEFT ||
                    direction == ManeuverDirection.RAMP_RIGHT ||
                    resolvedRoadNumbers.any {
                        it.startsWith("I-", ignoreCase = true) || it.startsWith("US-", ignoreCase = true)
                    } ||
                    roadNum.startsWith("I-", ignoreCase = true) ||
                    roadNum.startsWith("US-", ignoreCase = true) ||
                    roadLabel.startsWith("I-", ignoreCase = true) ||
                    roadLabel.startsWith("US-", ignoreCase = true)

                val prevStep = steps.lastOrNull()
                val incomingRoadForContinuation = steps.asReversed()
                    .firstOrNull { it.roadName.isNotBlank() }
                    ?.roadName
                    .orEmpty()
                if (prevStep != null &&
                    prevStep.maneuverDirection != ManeuverDirection.ARRIVE &&
                    isSameRoadSlightRightInterchangeContinuation(
                        incomingRoadName = incomingRoadForContinuation,
                        candidateRoadName = roadLabel,
                        maneuverRaw = maneuverRaw,
                        mappedDirection = direction,
                        turnAngleDeg = turnAngleDeg,
                        exitNumber = exitNumber,
                        signpostText = signpostText,
                        message = rawMessage
                    )
                ) {
                    steps[steps.lastIndex] = prevStep.copy(
                        distanceMeters = prevStep.distanceMeters + segDist,
                        durationSeconds = prevStep.durationSeconds + segDur
                    )
                    continue
                }

                steps.add(
                    OpenRouteStep(
                        instruction = message,
                        roadName = roadLabel,
                        maneuverLat = mLat,
                        maneuverLng = mLng,
                        distanceMeters = segDist,
                        durationSeconds = segDur,
                        maneuverDirection = direction,
                        exitNumber = exitNumber,
                        routeOffsetMeters = offsetMeters,
                        cumulativeTravelTimeSeconds = if (hasExplicitTime) timeSec else null,
                        isHighwayApproach = isHighwayApproach
                    )
                )
            }
        }

        val summaryLabel = buildString {
            if (primaryRoadSummary.isNotBlank()) append(primaryRoadSummary)
            if (trafficDelaySec >= 60) {
                val delayMin = (trafficDelaySec / 60.0).roundToInt().coerceAtLeast(1)
                if (isNotEmpty()) append(" • ")
                append("+${delayMin}m traffic")
            }
        }

        val laneSections = parseLaneSections(routeObj)
        val motorwayPointRanges = parseMotorwaySections(routeObj)
        val trafficSections = parseTrafficSections(routeObj)
        val tunnelPointRanges = parseTunnelSections(routeObj)

        return OpenRoutePlan(
            destination = destination,
            points = points,
            steps = steps,
            totalDistanceMeters = totalDistance,
            totalDurationSeconds = totalDuration,
            routeSummary = summaryLabel,
            trafficDelaySeconds = trafficDelaySec,
            historicDurationSeconds = historicDurationSec,
            noTrafficDurationSeconds = noTrafficDurationSec,
            liveTrafficIncidentsDurationSeconds = liveTrafficIncidentsSec,
            routingProvider = PROVIDER_LABEL,
            laneSections = laneSections,
            motorwayPointRanges = motorwayPointRanges,
            trafficSections = trafficSections,
            tunnelPointRanges = tunnelPointRanges
        )
    }

    internal fun parseMotorwaySections(routeObj: JSONObject): List<IntRange> {
        val sections = routeObj.optJSONArray("sections") ?: return emptyList()
        return buildList {
            for (i in 0 until sections.length()) {
                val sec = sections.optJSONObject(i) ?: continue
                if (!sec.optString("sectionType", "").equals("MOTORWAY", ignoreCase = true)) continue
                val startIdx = sec.optInt("startPointIndex", -1)
                val endIdx = sec.optInt("endPointIndex", -1)
                if (startIdx >= 0 && endIdx >= startIdx) {
                    add(startIdx..endIdx)
                }
            }
        }
    }

    internal fun parseTunnelSections(routeObj: JSONObject): List<IntRange> {
        val sections = routeObj.optJSONArray("sections") ?: return emptyList()
        return buildList {
            for (i in 0 until sections.length()) {
                val sec = sections.optJSONObject(i) ?: continue
                if (!sec.optString("sectionType", "").equals("TUNNEL", ignoreCase = true)) continue
                val startIdx = sec.optInt("startPointIndex", -1)
                val endIdx = sec.optInt("endPointIndex", -1)
                if (startIdx >= 0 && endIdx >= startIdx) {
                    add(startIdx..endIdx)
                }
            }
        }
    }

    internal fun parseTrafficSections(routeObj: JSONObject): List<com.example.state.RouteTrafficSection> {
        val sections = routeObj.optJSONArray("sections") ?: return emptyList()
        return buildList {
            for (i in 0 until sections.length()) {
                val sec = sections.optJSONObject(i) ?: continue
                if (!sec.optString("sectionType", "").equals("TRAFFIC", ignoreCase = true)) continue
                val startIdx = sec.optInt("startPointIndex", -1)
                val endIdx = sec.optInt("endPointIndex", -1)
                val delaySec = sec.optInt("delayInSeconds", 0).coerceAtLeast(0)
                if (startIdx >= 0 && endIdx >= startIdx && delaySec > 0) {
                    add(
                        com.example.state.RouteTrafficSection(
                            startPointIndex = startIdx,
                            endPointIndex = endIdx,
                            delaySeconds = delaySec
                        )
                    )
                }
            }
        }
    }

    internal fun parseLaneSections(routeObj: JSONObject): List<RouteLaneSection> {
        val sections = routeObj.optJSONArray("sections") ?: return emptyList()
        return buildList {
            for (i in 0 until sections.length()) {
                val sec = sections.optJSONObject(i) ?: continue
                if (!sec.optString("sectionType", "").equals("LANES", ignoreCase = true)) continue
                val startIdx = sec.optInt("startPointIndex", -1)
                val endIdx = sec.optInt("endPointIndex", -1)
                val lanesArr = sec.optJSONArray("lanes") ?: continue
                val parsedLanes = buildList {
                    for (l in 0 until lanesArr.length()) {
                        val laneObj = lanesArr.optJSONObject(l) ?: continue
                        val dirsArr = laneObj.optJSONArray("directions")
                        val directions = buildList {
                            if (dirsArr != null) {
                                for (d in 0 until dirsArr.length()) {
                                    mapTomTomLaneDirection(dirsArr.optString(d, ""))?.let { add(it) }
                                }
                            }
                        }.ifEmpty { listOf(LaneDirection.STRAIGHT) }
                        val followRaw = laneObj.optString("follow", "").trim()
                        val isRecommended = followRaw.isNotEmpty() &&
                            !followRaw.equals("NONE", ignoreCase = true)
                        add(LaneGuidanceOption(directions = directions, isRecommended = isRecommended))
                    }
                }
                if (startIdx >= 0 && endIdx >= startIdx && parsedLanes.isNotEmpty()) {
                    add(
                        RouteLaneSection(
                            startPointIndex = startIdx,
                            endPointIndex = endIdx,
                            lanes = parsedLanes
                        )
                    )
                }
            }
        }
    }

    internal fun mapTomTomLaneDirection(raw: String): LaneDirection? {
        return when (raw.trim().uppercase(Locale.US)) {
            "LEFT" -> LaneDirection.LEFT
            "SLIGHT_LEFT", "BEAR_LEFT" -> LaneDirection.SLIGHT_LEFT
            "SHARP_LEFT" -> LaneDirection.SHARP_LEFT
            "STRAIGHT", "GO_STRAIGHT" -> LaneDirection.STRAIGHT
            "SLIGHT_RIGHT", "BEAR_RIGHT" -> LaneDirection.SLIGHT_RIGHT
            "RIGHT" -> LaneDirection.RIGHT
            "SHARP_RIGHT" -> LaneDirection.SHARP_RIGHT
            "LEFT_U_TURN", "LEFT_UTURN" -> LaneDirection.LEFT_U_TURN
            "RIGHT_U_TURN", "RIGHT_UTURN" -> LaneDirection.RIGHT_U_TURN
            else -> null
        }
    }

    private val INTERCHANGE_HIGHWAY_SHIELD_REGEX = Regex(
        """\b((?:I|US|NY|NJ|CT|PA|MA|VT|NH|ME|MD|DE|VA|SR|CR)-\d{1,4}[A-Za-z]?(?:\s+(?:North|South|East|West|N|S|E|W)\b)?|Interstate\s+\d{1,3}[A-Za-z]?(?:\s+(?:North|South|East|West|N|S|E|W)\b)?)""",
        RegexOption.IGNORE_CASE
    )

    private val SHIELD_CODE_AND_DIR_REGEX = Regex(
        """^([A-Z]+-\d{1,4}[A-Z]?)(?:\s+(NORTH|SOUTH|EAST|WEST|N|S|E|W))?$""",
        RegexOption.IGNORE_CASE
    )

    private val EXPLICIT_EXIT_CALLOUT_REGEX = Regex(
        """\b(?:take\s+exit|exit\s+\d+[A-Za-z]?|off[- ]ramp)\b""",
        RegexOption.IGNORE_CASE
    )

    private val MESSAGE_ONTO_ROAD_REGEX = Regex(
        """\bonto\s+([^,.;]+?)(?:\s+toward\b|$)""",
        RegexOption.IGNORE_CASE
    )

    private val MESSAGE_STAY_ON_ROAD_REGEX = Regex(
        """\b(?:stay|continue|keep)\s+on\s+(?!(?:the\s+)?(?:left|right|middle|center|fork)\b)([^,.;]+?)(?:\s+toward\b|$)""",
        RegexOption.IGNORE_CASE
    )

    private val LEAKED_BARE_ROAD_NUMBER_REGEX = Regex(
        """^(?:\(\s*[^()]+\s*\)|\#?(?:SH[\s-]+|REF[\s-]+)?(?:885|9\d{2}[A-Za-z]))$""",
        RegexOption.IGNORE_CASE
    )

    private val INSTRUCTION_FORK_VERB_FIX_REGEX = Regex(
        """^(?:(keep|bear|stay|take)\s+(?:(?:on|to|in)\s+)?the\s+(left|right|middle|center)|(keep|bear|stay)\s+(?:on|to)\s+(left|right)|(?:(?:on|to|in)\s+)?the\s+(left|right))\b(?:\s+(onto|into|toward|towards|on)\b(?:\s*(.*))?)?$""",
        RegexOption.IGNORE_CASE
    )

    private val DANGLING_FORK_PREPOSITION_ONLY_REGEX = Regex(
        """^(keep|bear|stay)\s+(left|right|straight)\s+(?:onto|into|toward|towards|on)[.,:;]*$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Pure-JVM sanitizer for TomTom / OSRM step `roadName` and `routeSummary` strings:
     * - Permanently rewrites Mario Cuomo Bridge / `MCB` variants to `"Tappan Zee Bridge"`.
     * - Strips fork/maneuver verb prefixes (including pre-clipped `"the right onto..."`) cleanly
     *   to the target road/shield token or renders a properly capitalized phrase (`"Keep Right"`).
     * - Cleans leaked parenthesized signage and resolves Tri-State co-signed state routes
     *   (e.g., `"(885) Tarrytown Rd"` -> `"Tarrytown Rd • NY-119"`).
     */
    fun sanitizeRoutingRoadLabel(rawRoadLabel: String?): String {
        val trimmed = AddressDisplayFormatter.normalizeWhitespace(rawRoadLabel)
        if (trimmed.isEmpty()) return ""
        if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(trimmed)) return trimmed
        val tzbRewritten = UniversalRoadFormatter.rewriteTappanZeeAliases(trimmed)
        val forkCleaned = UniversalRoadFormatter.sanitizeForkAndManeuverPhrase(tzbRewritten)
        val signageCleaned = UniversalRoadFormatter.cleanLeakedParenthesizedSignageAndCoSignedRoutes(
            forkCleaned.ifBlank { tzbRewritten }
        )
        return AddressDisplayFormatter.normalizeWhitespace(signageCleaned.ifBlank { forkCleaned })
    }

    /**
     * Pure-JVM normalizer for TomTom / OSRM human-readable turn instructions:
     * - Fixes malformed or clipped fork phrasing (`"Keep the right onto X"`,
     *   `"Keep on the right onto X"`, `"the right onto X"` -> `"Keep right onto X"`, and dangling
     *   `"Keep the right onto"` / `"the right onto"` -> `"Keep right onto <roadLabel>"` or `"Keep right"`).
     * - Rewrites Mario Cuomo Bridge / `MCB` to `"Tappan Zee Bridge"` and cleans leaked
     *   `"(885) Tarrytown Rd"` parenthesized signage inside the instruction body.
     * - Guarantees leading uppercase capitalization so lowercase fragments never leak to HUD/TTS.
     */
    fun normalizeRoutingInstructionText(
        rawMessage: String?,
        direction: ManeuverDirection? = null,
        roadLabel: String = ""
    ): String {
        var working = AddressDisplayFormatter.normalizeWhitespace(rawMessage)
        if (working.isEmpty()) {
            val cleanRoad = sanitizeRoutingRoadLabel(roadLabel)
            val fallbackVerb = direction?.shortLabel.orEmpty()
            return when {
                fallbackVerb.isNotEmpty() && cleanRoad.isNotEmpty() -> "$fallbackVerb onto $cleanRoad"
                fallbackVerb.isNotEmpty() -> fallbackVerb
                else -> cleanRoad
            }
        }
        working = UniversalRoadFormatter.rewriteTappanZeeAliases(working)

        INSTRUCTION_FORK_VERB_FIX_REGEX.matchEntire(working)?.let { m ->
            val rawVerb = m.groupValues[1].ifBlank { m.groupValues[3] }.lowercase(Locale.US)
            val side = (m.groupValues[2].ifBlank { m.groupValues[4] }.ifBlank { m.groupValues[5] })
                .lowercase(Locale.US)
                .let { if (it == "middle" || it == "center") "straight" else it }
            val prep = m.groupValues[6].lowercase(Locale.US)
            val rawRest = AddressDisplayFormatter.normalizeWhitespace(m.groupValues[7])
                .trimEnd('.', ',', ';', ':')
            val canonicalVerb = when (rawVerb) {
                "bear" -> "Bear"
                else -> "Keep"
            }
            val cleanedRest = if (rawRest.isNotEmpty()) {
                UniversalRoadFormatter.cleanLeakedParenthesizedSignageAndCoSignedRoutes(rawRest)
                    .ifBlank { rawRest }
            } else {
                sanitizeRoutingRoadLabel(roadLabel)
            }
            working = when {
                prep.isNotEmpty() && cleanedRest.isNotEmpty() ->
                    "$canonicalVerb $side ${if (prep == "on") "onto" else prep} $cleanedRest"
                cleanedRest.isNotEmpty() && prep.isNotEmpty() ->
                    "$canonicalVerb $side onto $cleanedRest"
                else ->
                    "$canonicalVerb $side"
            }
        }

        DANGLING_FORK_PREPOSITION_ONLY_REGEX.matchEntire(working)?.let { m ->
            val verb = m.groupValues[1].lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
            val side = m.groupValues[2].lowercase(Locale.US)
            val cleanRoad = sanitizeRoutingRoadLabel(roadLabel)
            working = if (cleanRoad.isNotEmpty()) "$verb $side onto $cleanRoad" else "$verb $side"
        }

        if (working.contains("(885)") && working.contains("Tarrytown", ignoreCase = true)) {
            working = working.replace(Regex("""\(\s*885\s*\)\s*Tarrytown\s+(?:Road|Rd\.?)""", RegexOption.IGNORE_CASE), "Tarrytown Rd • NY-119")
        }

        working = AddressDisplayFormatter.normalizeWhitespace(working)
        return working.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
        }
    }

    /**
     * Pure-JVM filter/normalizer for TomTom's multi-entry `roadNumbers` array so co-signed state
     * routes (e.g., `["(885)", "NY-119"]` or `["US-9", "NY-119"]`) drop leaked parenthesized
     * codes while preserving up to [UniversalRoadFormatter.MAX_CONCURRENT_SHIELDS] real shields.
     */
    fun resolveCoSignedRoadNumbers(
        rawRoadNumbers: List<String>,
        street: String = ""
    ): List<String> {
        if (rawRoadNumbers.isEmpty()) return emptyList()
        val hasTarrytown = street.contains("Tarrytown", ignoreCase = true)
        val cleanedList = ArrayList<String>(rawRoadNumbers.size)
        val seenKeys = LinkedHashSet<String>(rawRoadNumbers.size)
        var sawLeaked885OnTarrytown = false

        for (rawToken in rawRoadNumbers) {
            val trimmed = AddressDisplayFormatter.normalizeWhitespace(rawToken)
            if (trimmed.isEmpty()) continue
            if (hasTarrytown && (trimmed == "(885)" || trimmed == "885")) {
                sawLeaked885OnTarrytown = true
                continue
            }
            if (LEAKED_BARE_ROAD_NUMBER_REGEX.matches(trimmed)) {
                val unwrapped = trimmed.trim().removePrefix("(").removeSuffix(")").trim()
                val formattedCheck = UniversalRoadFormatter.formatRoad(
                    raw = unwrapped,
                    supportsRouteShields = true,
                    preserveHouseNumber = false
                )
                if (formattedCheck.badges.isEmpty()) {
                    continue
                }
                val cleanShield = formattedCheck.plainText
                val key = com.example.state.ActiveNavigationState.roadNameComparisonKey(cleanShield)
                if (key.isNotEmpty() && seenKeys.add(key)) {
                    cleanedList.add(cleanShield)
                }
                continue
            }
            val normalized = sanitizeRoutingRoadLabel(AddressDisplayFormatter.normalizeTriStateRoadName(trimmed).ifBlank { trimmed })
            if (normalized.isEmpty()) continue
            val key = com.example.state.ActiveNavigationState.roadNameComparisonKey(normalized)
            if (key.isNotEmpty() && seenKeys.add(key)) {
                cleanedList.add(normalized)
            }
        }

        if (sawLeaked885OnTarrytown) {
            val ny119Key = com.example.state.ActiveNavigationState.roadNameComparisonKey("NY-119")
            if (seenKeys.add(ny119Key)) {
                cleanedList.add("NY-119")
            }
        }

        return cleanedList.take(UniversalRoadFormatter.MAX_CONCURRENT_SHIELDS)
    }

    private fun buildCoSignedBaseRoadLabel(
        roadNumbers: List<String>,
        street: String
    ): String {
        val cleanStreet = AddressDisplayFormatter.normalizeWhitespace(street)
        val distinctNums = roadNumbers.filter { num ->
            num.isNotBlank() && !cleanStreet.contains(num, ignoreCase = true)
        }
        return when {
            distinctNums.isNotEmpty() && cleanStreet.isNotBlank() ->
                "${distinctNums.joinToString(" • ")} • $cleanStreet"
            cleanStreet.isNotBlank() -> cleanStreet
            roadNumbers.isNotEmpty() -> roadNumbers.joinToString(" • ")
            else -> ""
        }
    }

    private fun extractOntoRoadFromRoutingMessage(rawMessage: String): String {
        if (rawMessage.isBlank()) return ""
        val rewritten = UniversalRoadFormatter.rewriteTappanZeeAliases(rawMessage)
        val match = MESSAGE_ONTO_ROAD_REGEX.find(rewritten) ?: return ""
        val candidate = AddressDisplayFormatter.normalizeWhitespace(match.groupValues[1])
        if (candidate.isEmpty()) return ""
        val sanitized = UniversalRoadFormatter.extractForkOrManeuverTargetRoad("Keep right onto $candidate")
        return if (sanitized.isNotEmpty()) sanitizeRoutingRoadLabel(sanitized) else ""
    }

    private val TRAILING_CARDINAL_TOKEN_REGEX = Regex(
        """\b(north|south|east|west|northbound|southbound|eastbound|westbound|nb|sb|eb|wb|n|s|e|w)\s*$""",
        RegexOption.IGNORE_CASE
    )

    internal data class CanonicalShieldToken(
        val baseCode: String,
        val cardinal: Char?
    )

    private fun parseCardinalChar(raw: String?): Char? {
        val upper = raw?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        return when (upper) {
            "N", "NB", "NORTH", "NORTHBOUND" -> 'N'
            "S", "SB", "SOUTH", "SOUTHBOUND" -> 'S'
            "E", "EB", "EAST", "EASTBOUND" -> 'E'
            "W", "WB", "WEST", "WESTBOUND" -> 'W'
            else -> null
        }
    }

    internal fun extractCanonicalShieldTokens(source: String): List<CanonicalShieldToken> {
        if (source.isBlank()) return emptyList()
        return buildList {
            for (match in INTERCHANGE_HIGHWAY_SHIELD_REGEX.findAll(source)) {
                val normalized = AddressDisplayFormatter.normalizeTriStateRoadName(match.groupValues[1]).trim()
                if (normalized.isBlank()) continue
                val parsed = SHIELD_CODE_AND_DIR_REGEX.matchEntire(normalized)
                if (parsed != null) {
                    add(
                        CanonicalShieldToken(
                            baseCode = parsed.groupValues[1].uppercase(Locale.US),
                            cardinal = parseCardinalChar(parsed.groupValues.getOrNull(2))
                        )
                    )
                }
            }
        }
    }

    private fun areShieldTokensCompatible(a: CanonicalShieldToken, b: CanonicalShieldToken): Boolean =
        a.baseCode == b.baseCode && (a.cardinal == null || b.cardinal == null || a.cardinal == b.cardinal)

    private fun extractTrailingCardinalFromLabel(label: String): Char? {
        val normalized = AddressDisplayFormatter.normalizeTriStateRoadName(label).trim()
        val match = TRAILING_CARDINAL_TOKEN_REGEX.find(normalized) ?: return null
        return parseCardinalChar(match.groupValues[1])
    }

    private fun normalizeRoadComponentKeyWithoutCardinal(component: String): String {
        val normalized = AddressDisplayFormatter.normalizeTriStateRoadName(component).trim()
        val stripped = TRAILING_CARDINAL_TOKEN_REGEX.replace(normalized, "").trim()
        return com.example.state.ActiveNavigationState.roadNameComparisonKey(stripped.ifBlank { normalized })
    }

    /**
     * Pure-JVM road identity comparator determining whether [candidateRoad] continues along the
     * same highway shield or bridge/corridor name as [incomingRoad] without a cardinal reversal.
     */
    fun isSameRoadContinuationTarget(
        incomingRoad: String,
        candidateRoad: String
    ): Boolean {
        if (incomingRoad.isBlank() || candidateRoad.isBlank()) return false
        val incomingShields = extractCanonicalShieldTokens(incomingRoad)
        val candidateShields = extractCanonicalShieldTokens(candidateRoad)
        if (incomingShields.isNotEmpty() && candidateShields.isNotEmpty()) {
            return incomingShields.any { inc ->
                candidateShields.any { cand -> areShieldTokensCompatible(inc, cand) }
            }
        }
        val incomingComponents = incomingRoad.split('•', '/')
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val candidateComponents = candidateRoad.split('•', '/')
            .map { it.trim() }
            .filter { it.isNotBlank() }
        for (incComp in incomingComponents) {
            val incKey = normalizeRoadComponentKeyWithoutCardinal(incComp)
            if (incKey.isBlank()) continue
            val incCard = extractTrailingCardinalFromLabel(incComp)
            for (candComp in candidateComponents) {
                val candKey = normalizeRoadComponentKeyWithoutCardinal(candComp)
                if (candKey.isBlank() || incKey != candKey) continue
                val candCard = extractTrailingCardinalFromLabel(candComp)
                if (incCard == null || candCard == null || incCard == candCard) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Pure-JVM guard identifying same-road slight-angle (`SLIGHT_RIGHT` / `KEEP_RIGHT` /
     * `BEAR_RIGHT`) non-exit interchange and bridge continuations so shallow mainline bends do
     * not emit redundant extra turn stages, while preserving genuine exits, `SWITCH_MOTORWAY`
     * splits, steep connectors (`> [maxSlightAngleDeg]`), and forks onto distinct roads/shields.
     */
    fun isSameRoadSlightRightInterchangeContinuation(
        incomingRoadName: String,
        candidateRoadName: String,
        maneuverRaw: String,
        mappedDirection: ManeuverDirection,
        turnAngleDeg: Double? = null,
        exitNumber: String? = null,
        signpostText: String = "",
        message: String = "",
        maxSlightAngleDeg: Double = MAX_SAME_ROAD_SLIGHT_CONTINUATION_ANGLE_DEG
    ): Boolean {
        if (incomingRoadName.isBlank()) return false
        if (!exitNumber.isNullOrBlank()) return false

        val upperManeuver = maneuverRaw.trim().uppercase(Locale.US)
        if (upperManeuver.contains("EXIT") ||
            upperManeuver.contains("SWITCH_MOTORWAY") ||
            upperManeuver.contains("ENTER_MOTORWAY") ||
            upperManeuver.contains("ENTER_HIGHWAY") ||
            upperManeuver.contains("RAMP") ||
            upperManeuver.contains("SHARP") ||
            upperManeuver.contains("ROUNDABOUT") ||
            upperManeuver.contains("UTURN") ||
            upperManeuver.contains("LEFT") ||
            upperManeuver.startsWith("ARRIVE") ||
            upperManeuver == "DEPART"
        ) {
            return false
        }

        val isSlightOrKeepRightDirection =
            mappedDirection == ManeuverDirection.SLIGHT_RIGHT ||
                mappedDirection == ManeuverDirection.FORK_RIGHT
        val isSlightOrKeepRightRaw =
            upperManeuver.contains("SLIGHT_RIGHT") ||
                upperManeuver.contains("BEAR_RIGHT") ||
                upperManeuver.contains("KEEP_RIGHT") ||
                (upperManeuver.isBlank() && isSlightOrKeepRightDirection)
        if (!isSlightOrKeepRightDirection || !isSlightOrKeepRightRaw) {
            return false
        }

        val safeMaxAngle = if (maxSlightAngleDeg.isFinite() && maxSlightAngleDeg > 0.0) {
            maxSlightAngleDeg
        } else {
            MAX_SAME_ROAD_SLIGHT_CONTINUATION_ANGLE_DEG
        }
        if (turnAngleDeg != null && turnAngleDeg.isFinite()) {
            if (abs(turnAngleDeg) > safeMaxAngle || turnAngleDeg < -5.0) {
                return false
            }
        }

        if (EXPLICIT_EXIT_CALLOUT_REGEX.containsMatchIn(message) ||
            EXPLICIT_EXIT_CALLOUT_REGEX.containsMatchIn(signpostText)
        ) {
            return false
        }

        val ontoRoad = MESSAGE_ONTO_ROAD_REGEX.find(message)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (ontoRoad.isNotBlank() && !isSameRoadContinuationTarget(incomingRoadName, ontoRoad)) {
            return false
        }

        val signpostShields = extractCanonicalShieldTokens(signpostText)
        val incomingShields = extractCanonicalShieldTokens(incomingRoadName)
        if (signpostShields.isNotEmpty()) {
            if (incomingShields.isEmpty()) return false
            val sharesIncomingShield = signpostShields.any { sp ->
                incomingShields.any { inc -> areShieldTokensCompatible(inc, sp) }
            }
            if (!sharesIncomingShield) return false
        }

        if (candidateRoadName.isNotBlank()) {
            return isSameRoadContinuationTarget(incomingRoadName, candidateRoadName)
        }

        val stayOnRoad = MESSAGE_STAY_ON_ROAD_REGEX.find(message)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        return when {
            ontoRoad.isNotBlank() -> isSameRoadContinuationTarget(incomingRoadName, ontoRoad)
            stayOnRoad.isNotBlank() -> isSameRoadContinuationTarget(incomingRoadName, stayOnRoad)
            signpostText.isNotBlank() -> isSameRoadContinuationTarget(incomingRoadName, signpostText)
            else -> false
        }
    }

    internal fun extractPromotedDestinationShield(
        currentRoadLabel: String,
        signpostText: String,
        message: String
    ): String? {
        val currentKey = com.example.state.ActiveNavigationState.roadNameComparisonKey(currentRoadLabel)
        val currentShields = extractCanonicalShieldTokens(currentRoadLabel)
        fun findDistinctShield(source: String): String? {
            if (source.isBlank()) return null
            val preparedSource = AddressDisplayFormatter.normalizeTriStateRoadName(
                UniversalRoadFormatter.cleanLeakedParenthesizedSignageAndCoSignedRoutes(
                    UniversalRoadFormatter.rewriteTappanZeeAliases(source)
                ).ifBlank { UniversalRoadFormatter.rewriteTappanZeeAliases(source) }
            ).ifBlank { source }
            var checkedFirstShield = false
            for (match in INTERCHANGE_HIGHWAY_SHIELD_REGEX.findAll(preparedSource)) {
                val normalized = AddressDisplayFormatter.normalizeTriStateRoadName(match.groupValues[1])
                if (normalized.isBlank()) continue
                val candidateTokens = extractCanonicalShieldTokens(normalized)
                if (!checkedFirstShield && candidateTokens.isNotEmpty()) {
                    checkedFirstShield = true
                    if (currentShields.isNotEmpty() &&
                        candidateTokens.any { cand ->
                            currentShields.any { curr -> areShieldTokensCompatible(curr, cand) }
                        }
                    ) {
                        // Primary signpost shield continues on the current highway; do not promote secondary co-signed shields.
                        return null
                    }
                }
                val key = com.example.state.ActiveNavigationState.roadNameComparisonKey(normalized)
                if (key.isNotEmpty() && key != currentKey) {
                    return normalized
                }
            }
            return null
        }
        return findDistinctShield(signpostText) ?: findDistinctShield(message)
    }

    internal fun mapTomTomManeuver(
        maneuver: String,
        message: String = "",
        turnAngleDeg: Double? = null
    ): ManeuverDirection {
        val m = maneuver.trim().uppercase(Locale.US)
        val msg = message.trim().lowercase(Locale.US)
        return when {
            m.startsWith("ARRIVE") -> ManeuverDirection.ARRIVE
            m == "DEPART" -> ManeuverDirection.DEPART
            m.contains("ROUNDABOUT") -> ManeuverDirection.ROUNDABOUT
            m.contains("MAKE_UTURN") || m.contains("UTURN") -> ManeuverDirection.U_TURN
            m.contains("SHARP_LEFT") -> ManeuverDirection.SHARP_LEFT
            m.contains("SHARP_RIGHT") -> ManeuverDirection.SHARP_RIGHT
            m.contains("BEAR_LEFT") || m.contains("SLIGHT_LEFT") -> ManeuverDirection.SLIGHT_LEFT
            m.contains("BEAR_RIGHT") || m.contains("SLIGHT_RIGHT") -> ManeuverDirection.SLIGHT_RIGHT
            m.contains("KEEP_LEFT") -> ManeuverDirection.FORK_LEFT
            m.contains("KEEP_RIGHT") -> ManeuverDirection.FORK_RIGHT
            m.contains("SWITCH_MOTORWAY") -> when {
                m.contains("LEFT") -> ManeuverDirection.FORK_LEFT
                m.contains("RIGHT") -> ManeuverDirection.FORK_RIGHT
                msg.contains("left") -> ManeuverDirection.FORK_LEFT
                msg.contains("right") -> ManeuverDirection.FORK_RIGHT
                turnAngleDeg != null && turnAngleDeg.isFinite() && turnAngleDeg < 0.0 -> ManeuverDirection.FORK_LEFT
                turnAngleDeg != null && turnAngleDeg.isFinite() && turnAngleDeg > 0.0 -> ManeuverDirection.FORK_RIGHT
                else -> ManeuverDirection.MERGE
            }
            m.contains("EXIT_LEFT") || m.contains("MOTORWAY_EXIT_LEFT") -> ManeuverDirection.RAMP_LEFT
            m.contains("EXIT_RIGHT") || m.contains("MOTORWAY_EXIT_RIGHT") -> ManeuverDirection.RAMP_RIGHT
            m.contains("ENTER_MOTORWAY") || m.contains("ENTER_HIGHWAY") -> ManeuverDirection.MERGE
            m.contains("LEFT") -> ManeuverDirection.LEFT
            m.contains("RIGHT") -> ManeuverDirection.RIGHT
            else -> ManeuverDirection.STRAIGHT
        }
    }
}
