package com.example.wear

import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.UnidenAlert
import org.json.JSONObject
import kotlin.math.roundToInt

enum class WearAlertSeverity(val rank: Int) {
    NONE(0),
    INFO_CAMERA_HAZARD(1),
    WARNING_K_POLICE(2),
    CRITICAL_KA_LASER(3);

    companion object {
        fun fromName(name: String?): WearAlertSeverity =
            entries.firstOrNull { it.name == name } ?: NONE
    }
}

data class WearNodeStatus(
    val connectedNodeCount: Int = 0,
    val primaryWatchName: String? = null,
    val watchAppInstalled: Boolean = false,
    val watchAppForeground: Boolean = false,
    val lastSyncedAtMs: Long = 0L,
    val lastSyncSummary: String = "Ready for paired Google Watch"
) {
    val isConnected: Boolean get() = connectedNodeCount > 0
}

/**
 * Compact telemetry payload synced from the phone's [com.example.service.RadarForegroundService]
 * to the Wear OS companion app over Google Play Services Wearable Data Layer.
 */
data class WearHudSnapshot(
    val speedMph: Int = 0,
    val speedLimitMph: Int? = null,
    val isNavigating: Boolean = false,
    val maneuverDirection: String = ManeuverDirection.STRAIGHT.name,
    val turnDistanceMeters: Int = 0,
    val turnRoadName: String = "",
    val alertActive: Boolean = false,
    val alertId: String? = null,
    val alertIsRadar: Boolean = false,
    val alertSeverity: WearAlertSeverity = WearAlertSeverity.NONE,
    val alertTitle: String = "",
    val alertSubtitle: String = "",
    val alertBand: String? = null,
    val signalBars: Int = 0,
    val maxBars: Int = 8,
    val directionShort: String? = null,
    val isMuted: Boolean = false,
    val muteRemainingSec: Int = 0,
    val serviceRunning: Boolean = false,
    val timestampMs: Long = 0L
) {
    val isOverSpeedLimit: Boolean
        get() = speedLimitMph != null && speedLimitMph > 0 && speedMph > speedLimitMph

    val hasUnmutedActiveAlert: Boolean
        get() = alertActive && alertSeverity != WearAlertSeverity.NONE && !isMuted

    fun toJsonString(): String {
        val obj = JSONObject()
        obj.put("speedMph", speedMph)
        if (speedLimitMph != null) obj.put("speedLimitMph", speedLimitMph) else obj.put("speedLimitMph", JSONObject.NULL)
        obj.put("isNavigating", isNavigating)
        obj.put("maneuverDirection", maneuverDirection)
        obj.put("turnDistanceMeters", turnDistanceMeters)
        obj.put("turnRoadName", turnRoadName)
        obj.put("alertActive", alertActive)
        if (alertId != null) obj.put("alertId", alertId) else obj.put("alertId", JSONObject.NULL)
        obj.put("alertIsRadar", alertIsRadar)
        obj.put("alertSeverity", alertSeverity.name)
        obj.put("alertTitle", alertTitle)
        obj.put("alertSubtitle", alertSubtitle)
        if (alertBand != null) obj.put("alertBand", alertBand) else obj.put("alertBand", JSONObject.NULL)
        obj.put("signalBars", signalBars)
        obj.put("maxBars", maxBars)
        if (directionShort != null) obj.put("directionShort", directionShort) else obj.put("directionShort", JSONObject.NULL)
        obj.put("isMuted", isMuted)
        obj.put("muteRemainingSec", muteRemainingSec)
        obj.put("serviceRunning", serviceRunning)
        obj.put("timestampMs", timestampMs)
        return obj.toString()
    }

    fun toByteArray(): ByteArray = toJsonString().toByteArray(Charsets.UTF_8)

    companion object {
        fun fromJsonString(raw: String): WearHudSnapshot? = runCatching {
            val obj = JSONObject(raw)
            WearHudSnapshot(
                speedMph = obj.optInt("speedMph", 0).coerceAtLeast(0),
                speedLimitMph = if (obj.isNull("speedLimitMph")) null else obj.optInt("speedLimitMph", 0).takeIf { it > 0 },
                isNavigating = obj.optBoolean("isNavigating", false),
                maneuverDirection = obj.optString("maneuverDirection", ManeuverDirection.STRAIGHT.name),
                turnDistanceMeters = obj.optInt("turnDistanceMeters", 0).coerceAtLeast(0),
                turnRoadName = obj.optString("turnRoadName", ""),
                alertActive = obj.optBoolean("alertActive", false),
                alertId = if (obj.isNull("alertId")) null else obj.optString("alertId", "").ifBlank { null },
                alertIsRadar = obj.optBoolean("alertIsRadar", false),
                alertSeverity = WearAlertSeverity.fromName(obj.optString("alertSeverity", WearAlertSeverity.NONE.name)),
                alertTitle = obj.optString("alertTitle", ""),
                alertSubtitle = obj.optString("alertSubtitle", ""),
                alertBand = if (obj.isNull("alertBand")) null else obj.optString("alertBand", "").ifBlank { null },
                signalBars = obj.optInt("signalBars", 0).coerceAtLeast(0),
                maxBars = obj.optInt("maxBars", 8).coerceAtLeast(1),
                directionShort = if (obj.isNull("directionShort")) null else obj.optString("directionShort", "").ifBlank { null },
                isMuted = obj.optBoolean("isMuted", false),
                muteRemainingSec = obj.optInt("muteRemainingSec", 0).coerceAtLeast(0),
                serviceRunning = obj.optBoolean("serviceRunning", false),
                timestampMs = obj.optLong("timestampMs", 0L)
            )
        }.getOrNull()
    }
}

object WearHudContract {
    const val PATH_HUD_STATE = "/radarhud/hud_state"
    const val PATH_ALERT_PULSE = "/radarhud/alert_pulse"
    const val PATH_CMD_MUTE_30S = "/radarhud/cmd_mute_30s"
    const val PATH_WATCH_PRESENCE = "/radarhud/watch_presence"

    const val CAPABILITY_WATCH = "radarhud_watch"
    const val CAPABILITY_PHONE = "radarhud_phone"

    const val DATA_KEY_JSON = "hud_json"
    const val DATA_KEY_TIMESTAMP = "ts"

    fun severityForRadarBand(band: RadarBand): WearAlertSeverity = when (band) {
        RadarBand.KA, RadarBand.LASER, RadarBand.POP -> WearAlertSeverity.CRITICAL_KA_LASER
        RadarBand.K, RadarBand.MRCD, RadarBand.X, RadarBand.UNKNOWN -> WearAlertSeverity.WARNING_K_POLICE
    }

    fun severityForSabreType(type: SabreAlertType): WearAlertSeverity = when (type) {
        SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> WearAlertSeverity.WARNING_K_POLICE
        SabreAlertType.CAMERA,
        SabreAlertType.HAZARD,
        SabreAlertType.ACCIDENT,
        SabreAlertType.CONSTRUCTION,
        SabreAlertType.WEATHER,
        SabreAlertType.OTHER -> WearAlertSeverity.INFO_CAMERA_HAZARD
    }

    fun buildMuteCommandPayload(alertId: String?, isRadar: Boolean): ByteArray {
        val obj = JSONObject()
        if (alertId != null) obj.put("alertId", alertId) else obj.put("alertId", JSONObject.NULL)
        obj.put("isRadar", isRadar)
        return obj.toString().toByteArray(Charsets.UTF_8)
    }

    fun parseMuteCommandPayload(bytes: ByteArray): Pair<String?, Boolean> {
        return runCatching {
            val obj = JSONObject(String(bytes, Charsets.UTF_8))
            val id = if (obj.isNull("alertId")) null else obj.optString("alertId", "").ifBlank { null }
            val isRadar = obj.optBoolean("isRadar", false)
            id to isRadar
        }.getOrDefault(null to false)
    }

    fun buildWatchPresencePayload(isForeground: Boolean): ByteArray {
        val obj = JSONObject().put("foreground", isForeground)
        return obj.toString().toByteArray(Charsets.UTF_8)
    }

    fun parseWatchPresencePayload(bytes: ByteArray): Boolean {
        return runCatching {
            JSONObject(String(bytes, Charsets.UTF_8)).optBoolean("foreground", false)
        }.getOrDefault(false)
    }

    fun buildSnapshot(
        speedMph: Double,
        speedLimitMph: Int?,
        navStep: NavStepPreview?,
        activeRadar: UnidenAlert?,
        activeBanner: ThreatBanner?,
        imminentSabre: RoadAlert?,
        isMuted: Boolean,
        muteRemainingSec: Int,
        serviceRunning: Boolean,
        nowMs: Long
    ): WearHudSnapshot {
        val roundedSpeed = speedMph.roundToInt().coerceAtLeast(0)
        val isNav = navStep != null
        val maneuver = navStep?.maneuverDirection?.name ?: ManeuverDirection.STRAIGHT.name
        val turnDist = navStep?.distanceMeters?.coerceAtLeast(0) ?: 0
        val turnRoad = navStep?.roadName?.ifBlank { navStep.instruction }.orEmpty().take(36)

        return when {
            activeRadar != null -> {
                WearHudSnapshot(
                    speedMph = roundedSpeed,
                    speedLimitMph = speedLimitMph,
                    isNavigating = isNav,
                    maneuverDirection = maneuver,
                    turnDistanceMeters = turnDist,
                    turnRoadName = turnRoad,
                    alertActive = true,
                    alertId = activeRadar.id,
                    alertIsRadar = true,
                    alertSeverity = severityForRadarBand(activeRadar.band),
                    alertTitle = "${activeRadar.band.displayName.uppercase()} ${activeRadar.direction.shortLabel}",
                    alertSubtitle = activeRadar.formattedFrequency(),
                    alertBand = activeRadar.band.name,
                    signalBars = activeRadar.signalBars,
                    maxBars = activeRadar.maxBars.coerceAtLeast(1),
                    directionShort = activeRadar.direction.shortLabel,
                    isMuted = isMuted || activeRadar.isMuted,
                    muteRemainingSec = muteRemainingSec,
                    serviceRunning = serviceRunning,
                    timestampMs = nowMs
                )
            }
            activeBanner != null && !activeBanner.isSilent -> {
                val severity = when {
                    activeBanner.radarBand != null -> severityForRadarBand(activeBanner.radarBand)
                    activeBanner.isCritical -> WearAlertSeverity.CRITICAL_KA_LASER
                    else -> WearAlertSeverity.WARNING_K_POLICE
                }
                WearHudSnapshot(
                    speedMph = roundedSpeed,
                    speedLimitMph = speedLimitMph,
                    isNavigating = isNav,
                    maneuverDirection = maneuver,
                    turnDistanceMeters = turnDist,
                    turnRoadName = turnRoad,
                    alertActive = true,
                    alertId = activeBanner.id,
                    alertIsRadar = activeBanner.isRadar,
                    alertSeverity = severity,
                    alertTitle = activeBanner.title.take(28),
                    alertSubtitle = activeBanner.subtitle.take(36),
                    alertBand = activeBanner.radarBand?.name,
                    signalBars = activeBanner.radarSignalBars,
                    maxBars = activeBanner.radarMaxBars.coerceAtLeast(1),
                    directionShort = activeBanner.radarDirection?.shortLabel,
                    isMuted = isMuted,
                    muteRemainingSec = muteRemainingSec,
                    serviceRunning = serviceRunning,
                    timestampMs = nowMs
                )
            }
            imminentSabre != null -> {
                val distLabel = String.format(java.util.Locale.US, "%.1f mi ahead", imminentSabre.distanceMiles)
                WearHudSnapshot(
                    speedMph = roundedSpeed,
                    speedLimitMph = speedLimitMph,
                    isNavigating = isNav,
                    maneuverDirection = maneuver,
                    turnDistanceMeters = turnDist,
                    turnRoadName = turnRoad,
                    alertActive = true,
                    alertId = imminentSabre.id,
                    alertIsRadar = false,
                    alertSeverity = severityForSabreType(imminentSabre.type),
                    alertTitle = imminentSabre.label.uppercase(),
                    alertSubtitle = if (imminentSabre.roadName.isNotBlank()) "$distLabel • ${imminentSabre.roadName}" else distLabel,
                    alertBand = null,
                    signalBars = 0,
                    maxBars = 8,
                    directionShort = null,
                    isMuted = isMuted,
                    muteRemainingSec = muteRemainingSec,
                    serviceRunning = serviceRunning,
                    timestampMs = nowMs
                )
            }
            else -> {
                WearHudSnapshot(
                    speedMph = roundedSpeed,
                    speedLimitMph = speedLimitMph,
                    isNavigating = isNav,
                    maneuverDirection = maneuver,
                    turnDistanceMeters = turnDist,
                    turnRoadName = turnRoad,
                    alertActive = false,
                    alertId = null,
                    alertIsRadar = false,
                    alertSeverity = WearAlertSeverity.NONE,
                    alertTitle = "",
                    alertSubtitle = "",
                    isMuted = isMuted,
                    muteRemainingSec = muteRemainingSec,
                    serviceRunning = serviceRunning,
                    timestampMs = nowMs
                )
            }
        }
    }
}
