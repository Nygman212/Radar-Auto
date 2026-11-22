package com.example.wear

import org.json.JSONObject
import java.util.Locale

object WearContractPaths {
    const val PATH_HUD_STATE = "/radarhud/hud_state"
    const val PATH_ALERT_PULSE = "/radarhud/alert_pulse"
    const val PATH_CMD_MUTE_30S = "/radarhud/cmd_mute_30s"
    const val PATH_WATCH_PRESENCE = "/radarhud/watch_presence"

    const val CAPABILITY_WATCH = "radarhud_watch"
    const val CAPABILITY_PHONE = "radarhud_phone"

    const val DATA_KEY_JSON = "hud_json"
    const val DATA_KEY_TIMESTAMP = "ts"
    const val MUTE_DURATION_SECONDS = 30
    const val STALE_THRESHOLD_MS = 60_000L
}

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

enum class WearTurnDirection {
    STRAIGHT,
    SLIGHT_LEFT,
    LEFT,
    SHARP_LEFT,
    SLIGHT_RIGHT,
    RIGHT,
    SHARP_RIGHT,
    U_TURN,
    MERGE,
    MERGE_LEFT,
    MERGE_RIGHT,
    RAMP_LEFT,
    RAMP_RIGHT,
    FORK_LEFT,
    FORK_RIGHT,
    ROUNDABOUT,
    ARRIVE;

    companion object {
        fun fromName(name: String?): WearTurnDirection =
            entries.firstOrNull { it.name == name } ?: STRAIGHT
    }
}

/**
 * Watch-side mirror of the phone's `WearHudSnapshot` JSON telemetry payload.
 */
data class WearHudUiState(
    val speedMph: Int = 0,
    val speedLimitMph: Int? = null,
    val isNavigating: Boolean = false,
    val maneuverDirection: WearTurnDirection = WearTurnDirection.STRAIGHT,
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
    val timestampMs: Long = 0L,
    val phoneConnected: Boolean = false
) {
    val isOverSpeedLimit: Boolean
        get() = speedLimitMph != null && speedLimitMph > 0 && speedMph > speedLimitMph

    val hasUnmutedActiveAlert: Boolean
        get() = alertActive && alertSeverity != WearAlertSeverity.NONE && !isMuted

    fun isStale(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (timestampMs <= 0L) return true
        return (nowMs - timestampMs) > WearContractPaths.STALE_THRESHOLD_MS
    }

    companion object {
        fun fromJsonString(raw: String, phoneConnected: Boolean = true): WearHudUiState? = runCatching {
            val obj = JSONObject(raw)
            WearHudUiState(
                speedMph = obj.optInt("speedMph", 0).coerceAtLeast(0),
                speedLimitMph = if (obj.isNull("speedLimitMph")) null else obj.optInt("speedLimitMph", 0).takeIf { it > 0 },
                isNavigating = obj.optBoolean("isNavigating", false),
                maneuverDirection = WearTurnDirection.fromName(obj.optString("maneuverDirection", WearTurnDirection.STRAIGHT.name)),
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
                timestampMs = obj.optLong("timestampMs", 0L),
                phoneConnected = phoneConnected
            )
        }.getOrNull()

        fun buildMuteCommandPayload(alertId: String?, isRadar: Boolean): ByteArray {
            val obj = JSONObject()
            if (alertId != null) obj.put("alertId", alertId) else obj.put("alertId", JSONObject.NULL)
            obj.put("isRadar", isRadar)
            return obj.toString().toByteArray(Charsets.UTF_8)
        }

        fun buildWatchPresencePayload(isForeground: Boolean): ByteArray {
            return JSONObject().put("foreground", isForeground).toString().toByteArray(Charsets.UTF_8)
        }

        fun formatCountdownDistance(meters: Int): String {
            if (meters <= 0) return "Now"
            val feet = (meters * 3.28084).toInt()
            return if (feet < 1000) {
                val rounded = ((feet + 25) / 50) * 50
                "${rounded.coerceAtLeast(50)} ft"
            } else {
                String.format(Locale.US, "%.1f mi", meters / 1609.344)
            }
        }
    }
}
