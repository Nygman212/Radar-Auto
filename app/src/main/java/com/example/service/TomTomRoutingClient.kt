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
        val apiKey = MapsConfig.tomTomApiKey()
        if (apiKey == null) {
            RadarAppState.recordTomTomApiResult(missingKey = true, endpoint = "Routing")
            return emptyList()
        }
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

        val startMs = SystemClock.elapsedRealtime()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                if (!resp.isSuccessful) {
                    RadarAppState.recordTomTomApiResult(
                        httpCode = resp.code,
                        latencyMs = elapsedMs,
                        endpoint = "Routing"
                    )
                    Log.w(TAG, "TomTom routing HTTP ${resp.code}")
                    return emptyList()
                }
                RadarAppState.recordTomTomApiResult(
                    httpCode = resp.code,
                    latencyMs = elapsedMs,
                    endpoint = "Routing"
                )
                val body = resp.body?.string().orEmpty()
                parseTomTomRoutesJson(body, destination, origin)
            }
        }.onFailure { err ->
            RadarAppState.recordTomTomApiResult(
                latencyMs = SystemClock.elapsedRealtime() - startMs,
                networkError = true,
                endpoint = "Routing"
            )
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
        val alternativesParam = if (waypoint == null) "&maxAlternatives=3" else ""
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
            avoidParam +
            alternativesParam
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

                val message = ins.optString("message", "").trim().ifBlank {
                    when (direction) {
                        ManeuverDirection.ARRIVE -> "Arrive at ${destination.name}"
                        ManeuverDirection.DEPART -> if (roadLabel.isNotBlank()) "Head on $roadLabel" else "Depart"
                        else -> if (roadLabel.isNotBlank()) "${direction.shortLabel} onto $roadLabel" else direction.shortLabel
                    }
                }

                val exitNumber = extractExitNumber(
                    explicitExitNumber = ins.optString("exitNumber", ""),
                    signpostExitNumber = ins.optJSONObject("signpost")?.optString("exitNumber", ""),
                    maneuverRaw = maneuverRaw,
                    message = message
                )

                val upperManeuver = maneuverRaw.trim().uppercase(Locale.US)
                val isHighwayApproach = exitNumber != null ||
                    upperManeuver.contains("MOTORWAY") ||
                    upperManeuver.contains("HIGHWAY") ||
                    direction == ManeuverDirection.RAMP_LEFT ||
                    direction == ManeuverDirection.RAMP_RIGHT ||
                    roadNum.startsWith("I-", ignoreCase = true) ||
                    roadNum.startsWith("US-", ignoreCase = true)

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
