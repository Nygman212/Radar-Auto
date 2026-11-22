package com.example.service

import android.util.Log
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/**
 * TomTom Extended Routing API v1 client providing real-time + historic traffic routing
 * (`computeTravelTimeFor=all`), traffic delay calculation (`trafficDelayInSeconds`),
 * Avoid Tolls / Avoid Highways preferences, and turn-by-turn guidance.
 */
object TomTomRoutingClient {

    private const val TAG = "TomTomRoutingClient"
    const val PROVIDER_LABEL = "TomTom Traffic"

    private val httpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 7L,
        readTimeoutSec = 10L
    )

    fun fetchRoutes(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = RadarAppState.settings.value.avoidTolls,
        avoidHighways: Boolean = RadarAppState.settings.value.avoidHighways
    ): List<OpenRoutePlan> {
        val apiKey = MapsConfig.tomTomApiKey() ?: return emptyList()
        val url = buildRoutingUrl(
            origin = origin,
            destination = destination,
            apiKey = apiKey,
            waypoint = waypoint,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways
        )

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "TomTom routing HTTP ${resp.code}")
                    return emptyList()
                }
                val body = resp.body?.string().orEmpty()
                parseTomTomRoutesJson(body, destination, origin)
            }
        }.onFailure { err ->
            Log.w(TAG, "TomTom routing request failed", err)
        }.getOrDefault(emptyList())
    }

    internal fun buildRoutingUrl(
        origin: LatLngPoint,
        destination: RouteDestination,
        apiKey: String,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false
    ): String {
        val locations = if (waypoint != null) {
            String.format(
                Locale.US,
                "%.6f,%.6f:%.6f,%.6f:%.6f,%.6f",
                origin.lat,
                origin.lng,
                waypoint.lat,
                waypoint.lng,
                destination.lat,
                destination.lng
            )
        } else {
            String.format(
                Locale.US,
                "%.6f,%.6f:%.6f,%.6f",
                origin.lat,
                origin.lng,
                destination.lat,
                destination.lng
            )
        }
        val alternativesParam = if (waypoint == null) "&maxAlternatives=2" else ""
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
            "&routeType=fastest" +
            "&travelMode=car" +
            avoidParam +
            alternativesParam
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
            buildList {
                for (i in 0 until routes.length()) {
                    val routeObj = routes.optJSONObject(i) ?: continue
                    val parsed = parseSingleRoute(routeObj, destination, origin)
                    if (parsed != null) add(parsed)
                }
            }.sortedBy { it.totalDurationSeconds }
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
                val direction = mapTomTomManeuver(maneuverRaw)
                val street = ins.optString("street", "").trim()
                val roadNumbersArr = ins.optJSONArray("roadNumbers")
                val roadNum = if (roadNumbersArr != null && roadNumbersArr.length() > 0) {
                    roadNumbersArr.optString(0, "").trim()
                } else {
                    ""
                }
                val roadLabel = when {
                    roadNum.isNotBlank() && street.isNotBlank() && !street.contains(roadNum, ignoreCase = true) ->
                        "$roadNum • $street"
                    street.isNotBlank() -> street
                    roadNum.isNotBlank() -> roadNum
                    else -> ""
                }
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

                val message = ins.optString("message", "").trim().ifBlank {
                    when (direction) {
                        ManeuverDirection.ARRIVE -> "Arrive at ${destination.name}"
                        ManeuverDirection.DEPART -> if (roadLabel.isNotBlank()) "Head on $roadLabel" else "Depart"
                        else -> if (roadLabel.isNotBlank()) "${direction.shortLabel} onto $roadLabel" else direction.shortLabel
                    }
                }

                steps.add(
                    OpenRouteStep(
                        instruction = message,
                        roadName = roadLabel,
                        maneuverLat = mLat,
                        maneuverLng = mLng,
                        distanceMeters = segDist,
                        durationSeconds = segDur,
                        maneuverDirection = direction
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
            routingProvider = PROVIDER_LABEL
        )
    }

    internal fun mapTomTomManeuver(maneuver: String): ManeuverDirection {
        val m = maneuver.trim().uppercase(Locale.US)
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
            m.contains("EXIT_LEFT") || m.contains("MOTORWAY_EXIT_LEFT") -> ManeuverDirection.RAMP_LEFT
            m.contains("EXIT_RIGHT") || m.contains("MOTORWAY_EXIT_RIGHT") -> ManeuverDirection.RAMP_RIGHT
            m.contains("ENTER_MOTORWAY") || m.contains("ENTER_HIGHWAY") -> ManeuverDirection.MERGE
            m.contains("LEFT") -> ManeuverDirection.LEFT
            m.contains("RIGHT") -> ManeuverDirection.RIGHT
            else -> ManeuverDirection.STRAIGHT
        }
    }
}
