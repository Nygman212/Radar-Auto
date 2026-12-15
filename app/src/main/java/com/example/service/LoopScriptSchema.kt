package com.example.service

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Supported beat action types for RadarHUD's JSON-scripted AA Test Loop (`schemaVersion = 1`).
 *
 * Safety invariant (one-way disarm only): There is strictly NO outbound in-app Laser Jammer Re-Arm
 * action type. Physical detector `3=1` re-arm prior to cycle reset is modeled exclusively as the
 * inbound hardware RX telemetry event [LASER_JAMMER_HARDWARE_REARM_RX].
 */
enum class LoopActionType(
    val wireName: String,
    val defaultCategory: String
) {
    NAV_CORRIDOR_START("NAV_CORRIDOR_START", "Navigation"),
    WAZE_HAZARD("WAZE_HAZARD", "Hazard"),
    OVERSPEED_RISK_SPIKE("OVERSPEED_RISK_SPIKE", "Risk"),
    ROAD_CONTROL_CAMERA("ROAD_CONTROL_CAMERA", "RoadControls"),
    MULTI_BOGEY_STACK("MULTI_BOGEY_STACK", "Radar"),
    IO_KA_GHOST_TAIL("IO_KA_GHOST_TAIL", "Radar"),
    LASER_JAMMER_SEQUENCE("LASER_JAMMER_SEQUENCE", "LaserJammer"),
    LASER_JAMMER_HARDWARE_REARM_RX("LASER_JAMMER_HARDWARE_REARM_RX", "LaserJammer"),
    LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE("LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE", "Radar"),
    ROUTE_OFF_COURSE_REROUTE("ROUTE_OFF_COURSE_REROUTE", "Navigation"),
    GPS_LOSS_RECOVERY("GPS_LOSS_RECOVERY", "GNSS"),
    GATED_ARRIVAL_DEBRIEF("GATED_ARRIVAL_DEBRIEF", "Navigation"),
    MOVING_FREE_DRIVE("MOVING_FREE_DRIVE", "FreeDrive");

    companion object {
        fun fromWireName(raw: String?): LoopActionType? {
            val cleaned = raw?.trim()?.uppercase(Locale.US)
                ?.replace('-', '_')
                ?.replace(' ', '_')
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            return entries.firstOrNull { it.wireName == cleaned || it.name == cleaned }
        }
    }
}

/**
 * Activation rule for a [LoopBeatAction], supporting time-based triggers ([elapsedSec] /
 * [segmentSec]) and/or geofenced waypoint triggers ([lat], [lon], [radiusMeters]).
 */
data class LoopTrigger(
    val elapsedSec: Double? = null,
    val segmentSec: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val radiusMeters: Double = LoopScriptSchema.DEFAULT_TRIGGER_RADIUS_METERS
) {
    val isTimeTriggered: Boolean
        get() = elapsedSec != null || segmentSec != null

    val isLocationTriggered: Boolean
        get() = lat != null && lon != null
}

/**
 * Single toggleable beat action inside a [LoopScriptDefinition].
 *
 * Field names align with RadarHUD's telemetry/export conventions (`band`, `frequencyMhz`,
 * `signalStrength`, `direction`, `speedMph`, `lat`, `lon`, `hardwareMuteCode`,
 * `laserJammerConnected`, `laserJammerState`, `laserGunId`).
 */
data class LoopBeatAction(
    val id: String,
    val label: String,
    val category: String,
    val enabled: Boolean = true,
    val trigger: LoopTrigger,
    val actionType: LoopActionType,
    val band: String? = null,
    val frequencyMhz: Double? = null,
    val signalStrength: Int? = null,
    val direction: String? = null,
    val speedMph: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val hardwareMuteCode: Int? = null,
    val laserJammerConnected: Boolean? = null,
    val laserJammerState: String? = null,
    val laserGunId: String? = null,
    val durationSec: Double? = null,
    val notes: String? = null
)

/**
 * Top-level schema model for a RadarHUD AA Test Loop JSON script (`schemaVersion = 1`).
 */
data class LoopScriptDefinition(
    val schemaVersion: Int = LoopScriptSchema.CURRENT_SCHEMA_VERSION,
    val scriptId: String,
    val title: String,
    val description: String,
    val defaultDetectorProfile: String? = null,
    val loopDurationSec: Int,
    val actions: List<LoopBeatAction>
) {
    val enabledActions: List<LoopBeatAction>
        get() = actions.filter { it.enabled }
}

/**
 * Non-throwing validation outcome returned by [LoopScriptCodec.parseAndValidate].
 */
data class LoopParseOutcome(
    val script: LoopScriptDefinition,
    val usedFallback: Boolean,
    val skippedActionCount: Int = 0,
    val warnings: List<String> = emptyList(),
    val fatalError: String? = null
) {
    val isSuccess: Boolean
        get() = !usedFallback && fatalError == null
}

/**
 * Canonical constants, field normalizers, and the built-in 12-beat full-coverage default script
 * (`195s` active drive: `150s` Nav -> gated `ARRIVED` hold -> `45s` Free-Drive, `"R8W"` baseline).
 */
object LoopScriptSchema {

    const val CURRENT_SCHEMA_VERSION: Int = 1
    const val MAX_SCRIPT_BYTES: Int = 256 * 1024 // 262,144 bytes

    const val DEFAULT_NAV_DURATION_SEC: Int = 150
    const val DEFAULT_ARRIVAL_MAX_HOLD_SEC: Int = 20
    const val DEFAULT_FREE_DRIVE_DURATION_SEC: Int = 45
    const val DEFAULT_LOOP_DURATION_SEC: Int = DEFAULT_NAV_DURATION_SEC + DEFAULT_FREE_DRIVE_DURATION_SEC

    const val MIN_LOOP_DURATION_SEC: Int = 30
    const val MAX_LOOP_DURATION_SEC: Int = 3_600

    const val DEFAULT_TRIGGER_RADIUS_METERS: Double = 35.0
    const val MIN_TRIGGER_RADIUS_METERS: Double = 5.0
    const val MAX_TRIGGER_RADIUS_METERS: Double = 500.0

    const val DEFAULT_DETECTOR_PROFILE: String = "R8W"

    val SUPPORTED_DETECTOR_PROFILES: Set<String> = setOf(
        "R4W",
        "R8W",
        "R9W",
        "V1_GEN2",
        "STANDALONE_GPS"
    )

    val SUPPORTED_BANDS: Set<String> = setOf(
        "KA",
        "K",
        "X",
        "LASER",
        "MRCD",
        "GATSO",
        "POP"
    )

    /** Bands permanently protected from lockouts (`BTreqMMEM` / hardware mute code `3`). */
    val LOCKOUT_PROTECTED_BANDS: Set<String> = setOf("KA", "LASER", "POP")

    val SUPPORTED_DIRECTIONS: Set<String> = setOf("FRONT", "SIDE", "REAR", "UNKNOWN")

    val SUPPORTED_LASER_JAMMER_STATES: Set<String> = setOf(
        "NONE",
        "JAMMING",
        "DISARMED",
        "RECEIVE_ONLY"
    )

    fun normalizeDetectorProfile(raw: String?): String? {
        val cleaned = raw?.trim()?.uppercase(Locale.US)
            ?.replace('-', '_')
            ?.replace(' ', '_')
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        return when (cleaned) {
            "R8", "R8W", "UNIDEN_R8", "UNIDEN_R8W" -> "R8W"
            "R4", "R4W", "UNIDEN_R4", "UNIDEN_R4W" -> "R4W"
            "R9", "R9W", "UNIDEN_R9", "UNIDEN_R9W" -> "R9W"
            "V1", "V1_GEN2", "V1GEN2", "VALENTINE_V1_GEN2" -> "V1_GEN2"
            "STANDALONE", "STANDALONE_GPS", "GPS_ONLY" -> "STANDALONE_GPS"
            else -> null
        }
    }

    fun normalizeBand(raw: String?): String? {
        val cleaned = raw?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        return when (cleaned) {
            "KA" -> "KA"
            "K" -> "K"
            "X" -> "X"
            "LASER", "LA", "LSR", "LIDAR" -> "LASER"
            "MRCD", "MRCT" -> "MRCD"
            "GATSO" -> "GATSO"
            "POP" -> "POP"
            else -> null
        }
    }

    fun normalizeDirection(raw: String?): String? {
        val cleaned = raw?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        return when (cleaned) {
            "FRONT", "FWD", "AHEAD" -> "FRONT"
            "SIDE" -> "SIDE"
            "REAR", "BACK", "BEHIND" -> "REAR"
            "UNKNOWN", "OMNI", "NONE" -> "UNKNOWN"
            else -> null
        }
    }

    fun normalizeLaserJammerState(raw: String?): String? {
        val cleaned = raw?.trim()?.uppercase(Locale.US)
            ?.replace('-', '_')
            ?.replace(' ', '_')
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        return when (cleaned) {
            "NONE", "0", "00", "CLEAR" -> "NONE"
            "JAMMING", "2", "02", "ACTIVE" -> "JAMMING"
            "DISARMED", "1", "01" -> "DISARMED"
            "RECEIVE_ONLY", "RX_ONLY", "RECEIVEONLY" -> "RECEIVE_ONLY"
            else -> null
        }
    }

    /**
     * Built-in full-coverage AA Test Loop script covering all 12 core scenarios across the
     * `195s` active-drive cadence (`150s` Nav -> gated `ARRIVED` hold -> `45s` Free-Drive),
     * with every beat enabled (`enabled = true`) and `"R8W"` as the default detector baseline.
     */
    fun defaultFullCoverageScript(): LoopScriptDefinition = LoopScriptDefinition(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        scriptId = "radarhud_builtin_full_coverage_v1",
        title = "Full-Coverage AA Test Loop",
        description = "Built-in 195s active-drive loop (150s Nav, gated Arrival up to 20s, 45s Free-Drive) exercising corridor nav, Waze heatmap, overspeed, Road Controls + MRCD/RLC, multi-bogey stacking, IO Ka ghost tail, R9W laser jammer disarm + hardware 3=1 RX re-arm, returning lockout + Quiet-Ride mute guard, reroute, and GNSS loss recovery.",
        defaultDetectorProfile = DEFAULT_DETECTOR_PROFILE,
        loopDurationSec = DEFAULT_LOOP_DURATION_SEC,
        actions = listOf(
            // 1. Nav corridor start + compound turn sequence
            LoopBeatAction(
                id = "nav_corridor_start",
                label = "Nav Corridor Start + Compound Turns",
                category = "Navigation",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 0.0, segmentSec = 0.0),
                actionType = LoopActionType.NAV_CORRIDOR_START,
                speedMph = 24.0,
                lat = 40.7642,
                lon = -73.9964,
                durationSec = 150.0,
                notes = "NY-9A N -> Exit 10 -> W 79th St Transverse -> Columbus Ave -> E 84th St with rapid compound turns (<350 ft)."
            ),
            // 2. Waze hazard alert over active heatmap
            LoopBeatAction(
                id = "waze_hazard_over_heatmap",
                label = "Waze Hazard Over Active Heatmap",
                category = "Hazard",
                enabled = true,
                trigger = LoopTrigger(
                    elapsedSec = 20.0,
                    segmentSec = 20.0,
                    lat = 40.7821,
                    lon = -73.9766,
                    radiusMeters = 40.0
                ),
                actionType = LoopActionType.WAZE_HAZARD,
                lat = 40.7821,
                lon = -73.9766,
                durationSec = 14.0,
                notes = "Stationary Waze Police/Hazard marker pinned directly over the W 79th St Transverse heatmap cluster."
            ),
            // 3. Overspeed / high-risk corridor spike
            LoopBeatAction(
                id = "overspeed_risk_spike",
                label = "Overspeed / High-Risk Corridor Spike",
                category = "Risk",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 35.0, segmentSec = 35.0),
                actionType = LoopActionType.OVERSPEED_RISK_SPIKE,
                speedMph = 62.0,
                lat = 40.7720,
                lon = -73.9917,
                durationSec = 12.0,
                notes = "62 mph overspeed in 50 mph NY-9A zone driving Enforcement Risk score >= 70."
            ),
            // 4. Road Controls (🚦 / 🛑) + co-located MRCD / RLC camera
            LoopBeatAction(
                id = "road_controls_mrcd_rlc",
                label = "Road Controls + Co-Located MRCD / RLC",
                category = "RoadControls",
                enabled = true,
                trigger = LoopTrigger(
                    elapsedSec = 48.0,
                    segmentSec = 48.0,
                    lat = 40.7819,
                    lon = -73.9762,
                    radiusMeters = 35.0
                ),
                actionType = LoopActionType.ROAD_CONTROL_CAMERA,
                band = "MRCD",
                frequencyMhz = 24100.0,
                signalStrength = 5,
                direction = "FRONT",
                speedMph = 24.0,
                lat = 40.7819,
                lon = -73.9762,
                durationSec = 12.0,
                notes = "Traffic light + stop sign Road Controls co-located with MRCD / Red-Light Camera at W 79th St & Columbus Ave."
            ),
            // 5. Single-to-multi-bogey stacking
            LoopBeatAction(
                id = "multi_bogey_stack",
                label = "Single-to-Multi-Bogey Stacking",
                category = "Radar",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 62.0, segmentSec = 62.0),
                actionType = LoopActionType.MULTI_BOGEY_STACK,
                band = "KA",
                frequencyMhz = 34712.0,
                signalStrength = 7,
                direction = "FRONT",
                speedMph = 26.0,
                lat = 40.7838,
                lon = -73.9749,
                durationSec = 14.0,
                notes = "Ramps single Ka 34.712 GHz Front into 3-bogey stack (Ka 34.712 Front, Ka 35.504 Side, K 24.150 Rear)."
            ),
            // 6. IO Ka Ghost Tail (< 2.5s 34.712 GHz burst -> RF drop -> 0-10s IO HIT • Xs persistence)
            LoopBeatAction(
                id = "io_ka_ghost_tail",
                label = "IO Ka 34.712 GHz Ghost Tail (<2.5s)",
                category = "Radar",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 78.0, segmentSec = 78.0),
                actionType = LoopActionType.IO_KA_GHOST_TAIL,
                band = "KA",
                frequencyMhz = 34712.0,
                signalStrength = 8,
                direction = "FRONT",
                speedMph = 25.0,
                lat = 40.7852,
                lon = -73.9739,
                durationSec = 2.0,
                notes = "2.0s (<2.5s) Instant-On 34.712 GHz Ka burst followed by RF drop verifying 0-10s IO HIT • Xs ghost tail persistence."
            ),
            // 7a. Laser Jammer Sequence: JAMMING (02) -> DISARMED / RECEIVE_ONLY (01) with DragonEye collapse
            LoopBeatAction(
                id = "laser_jammer_dragoneye",
                label = "Laser Jammer (DragonEye Collapse -> Disarmed)",
                category = "LaserJammer",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 91.0, segmentSec = 91.0),
                actionType = LoopActionType.LASER_JAMMER_SEQUENCE,
                band = "LASER",
                signalStrength = 8,
                direction = "FRONT",
                speedMph = 23.0,
                lat = 40.7836,
                lon = -73.9704,
                laserJammerConnected = true,
                laserJammerState = "JAMMING",
                laserGunId = "DragonEye Compact",
                durationSec = 6.0,
                notes = "JAMMING (02) -> one-way DISARMED / RECEIVE_ONLY (01); verifies DragonEye variant collapse to 'DragonEye'."
            ),
            // 7b. Laser Jammer Sequence: Numbered LIDAR Gun ID in RECEIVE_ONLY (01)
            LoopBeatAction(
                id = "laser_jammer_numbered_lidar",
                label = "Laser Jammer (Numbered LIDAR #14 RX-Only)",
                category = "LaserJammer",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 98.0, segmentSec = 98.0),
                actionType = LoopActionType.LASER_JAMMER_SEQUENCE,
                band = "LASER",
                signalStrength = 7,
                direction = "REAR",
                speedMph = 23.0,
                lat = 40.7824,
                lon = -73.9678,
                laserJammerConnected = true,
                laserJammerState = "RECEIVE_ONLY",
                laserGunId = "14",
                durationSec = 6.0,
                notes = "Verifies numbered LIDAR Gun ID resolution ('14' -> 'LIDAR #14') while latched in DISARMED / RECEIVE_ONLY (01)."
            ),
            // 8a. Returning-Lockout (1 -> 3) Anti-Flash
            LoopBeatAction(
                id = "returning_lockout_antiflash",
                label = "Returning Lockout (1 -> 3) Anti-Flash",
                category = "Radar",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 105.0, segmentSec = 105.0),
                actionType = LoopActionType.LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE,
                band = "K",
                frequencyMhz = 24150.0,
                signalStrength = 3,
                direction = "SIDE",
                speedMph = 22.0,
                lat = 40.7818,
                lon = -73.9665,
                hardwareMuteCode = 3,
                durationSec = 5.0,
                notes = "Simulates K-band returning-lockout (field[7] 1 -> 3) anti-flash suppression; Ka/Laser/POP stay lockout-protected."
            ),
            // 8b. Quiet-Ride (field[7] == 6) Mute Guard
            LoopBeatAction(
                id = "quiet_ride_mute_guard",
                label = "Quiet-Ride (field[7] == 6) Mute Guard",
                category = "Radar",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 110.0, segmentSec = 110.0),
                actionType = LoopActionType.LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE,
                band = "K",
                frequencyMhz = 24125.0,
                signalStrength = 2,
                direction = "FRONT",
                speedMph = 20.0,
                lat = 40.7812,
                lon = -73.9652,
                hardwareMuteCode = 6,
                durationSec = 5.0,
                notes = "Simulates Quiet-Ride (field[7] == 6) hardware mute guard so muted alerts stay suppressed without state flip."
            ),
            // 9. Route off-course & reroute recovery
            LoopBeatAction(
                id = "route_off_course_reroute",
                label = "Route Off-Course & Reroute Recovery",
                category = "Navigation",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 116.0, segmentSec = 116.0),
                actionType = LoopActionType.ROUTE_OFF_COURSE_REROUTE,
                speedMph = 22.0,
                lat = 40.7807,
                lon = -73.9639,
                durationSec = 6.0,
                notes = "Triggers brief off-course recalculation burst and clean guidance restoration along E 84th St."
            ),
            // 10. Brief GPS loss & GNSS recovery
            LoopBeatAction(
                id = "gps_loss_gnss_recovery",
                label = "Brief GPS Loss & GNSS Recovery",
                category = "GNSS",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 125.0, segmentSec = 125.0),
                actionType = LoopActionType.GPS_LOSS_RECOVERY,
                speedMph = 22.0,
                lat = 40.7802,
                lon = -73.9626,
                durationSec = 5.0,
                notes = "5s GNSS signal dropout with dead-reckoning and GPS-loss mute followed by <15m lock recovery."
            ),
            // 7c. Simulated hardware RX-only 3=1 laser jammer re-arm prior to cycle reset (zero in-app Re-Arm)
            LoopBeatAction(
                id = "laser_jammer_hw_rearm_rx",
                label = "Hardware RX 3=1 Jammer Re-Arm (Pre-Reset)",
                category = "LaserJammer",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 145.0, segmentSec = 145.0),
                actionType = LoopActionType.LASER_JAMMER_HARDWARE_REARM_RX,
                band = "LASER",
                lat = 40.7796,
                lon = -73.9606,
                laserJammerConnected = true,
                laserJammerState = "NONE",
                durationSec = 2.0,
                notes = "Simulated physical detector RX-only 3=1 state event clearing RECEIVE_ONLY latch before next cycle."
            ),
            // 11. Gated arrival debrief (Segment 2 hold up to 20s or early tap-dismiss)
            LoopBeatAction(
                id = "gated_arrival_debrief",
                label = "Gated Arrival Debrief",
                category = "Navigation",
                enabled = true,
                trigger = LoopTrigger(
                    elapsedSec = 150.0,
                    segmentSec = 0.0,
                    lat = 40.7794,
                    lon = -73.9602,
                    radiusMeters = 25.0
                ),
                actionType = LoopActionType.GATED_ARRIVAL_DEBRIEF,
                speedMph = 0.0,
                lat = 40.7794,
                lon = -73.9602,
                durationSec = DEFAULT_ARRIVAL_MAX_HOLD_SEC.toDouble(),
                notes = "Enters ARRIVED state at E 84th St & Madison Ave and holds debrief card up to 20s or early tap-dismiss."
            ),
            // 12. Moving free-drive segment (Segment 3: 45s before cycle reset)
            LoopBeatAction(
                id = "moving_free_drive_segment",
                label = "Moving Free-Drive Segment (45s)",
                category = "FreeDrive",
                enabled = true,
                trigger = LoopTrigger(elapsedSec = 150.0, segmentSec = 0.0),
                actionType = LoopActionType.MOVING_FREE_DRIVE,
                speedMph = 24.0,
                lat = 40.7794,
                lon = -73.9602,
                durationSec = DEFAULT_FREE_DRIVE_DURATION_SEC.toDouble(),
                notes = "45s moving Free-Drive along E 84th St -> Madison Ave -> E 86th St -> Park Ave prior to seamless cycle reset."
            )
        )
    )
}

/**
 * Self-contained `org.json` codec and defensive validator for RadarHUD's AA Test Loop JSON scripts.
 *
 * Validation guarantees:
 * - Enforces the `<= 256 KB` (`262,144` UTF-8 bytes) payload cap.
 * - Requires `schemaVersion == 1`.
 * - Never throws uncaught exceptions on malformed input.
 * - Skips individual malformed/unknown beats with non-fatal warnings while preserving valid beats.
 * - Falls back cleanly to [LoopScriptSchema.defaultFullCoverageScript] only when the root payload
 *   is empty, oversized, malformed, unsupported `schemaVersion`, or yields zero valid actions.
 */
object LoopScriptCodec {

    private const val MAX_LASER_GUN_ID_LENGTH = 64
    private const val MAX_NOTES_LENGTH = 256

    fun parseAndValidate(rawJson: String): LoopParseOutcome {
        val warnings = mutableListOf<String>()
        if (rawJson.isBlank()) {
            return fallbackOutcome(
                reason = "Script JSON is empty; using built-in full-coverage script.",
                warnings = warnings
            )
        }

        val byteLength = rawJson.toByteArray(StandardCharsets.UTF_8).size
        if (byteLength > LoopScriptSchema.MAX_SCRIPT_BYTES) {
            return fallbackOutcome(
                reason = "Script size ($byteLength bytes) exceeds 256 KB (${LoopScriptSchema.MAX_SCRIPT_BYTES} bytes) limit.",
                warnings = warnings
            )
        }

        val root = try {
            JSONObject(rawJson)
        } catch (err: JSONException) {
            return fallbackOutcome(
                reason = "Malformed root JSON: ${err.message ?: "parse error"}.",
                warnings = warnings
            )
        }

        val versionRaw = root.opt("schemaVersion")
        val schemaVersion = when (versionRaw) {
            is Int -> versionRaw
            is Long -> versionRaw.toInt()
            is Double -> if (versionRaw.isFinite() && versionRaw % 1.0 == 0.0) versionRaw.toInt() else -1
            else -> -1
        }
        if (schemaVersion != LoopScriptSchema.CURRENT_SCHEMA_VERSION) {
            return fallbackOutcome(
                reason = "Unsupported or missing schemaVersion (expected ${LoopScriptSchema.CURRENT_SCHEMA_VERSION}).",
                warnings = warnings
            )
        }

        val scriptId = readOptionalString(root, "scriptId") ?: run {
            warnings += "Missing 'scriptId'; defaulted to 'custom_loop_script'."
            "custom_loop_script"
        }
        val title = readOptionalString(root, "title") ?: run {
            warnings += "Missing 'title'; defaulted to 'Custom AA Test Loop'."
            "Custom AA Test Loop"
        }
        val description = readOptionalString(root, "description").orEmpty()

        val defaultDetectorProfile: String? = if (!root.has("defaultDetectorProfile") || root.isNull("defaultDetectorProfile")) {
            null
        } else {
            val rawProfile = readOptionalString(root, "defaultDetectorProfile")
            val normalized = LoopScriptSchema.normalizeDetectorProfile(rawProfile)
            if (normalized == null && rawProfile != null) {
                warnings += "Unknown defaultDetectorProfile '$rawProfile'; defaulted to '${LoopScriptSchema.DEFAULT_DETECTOR_PROFILE}'."
                LoopScriptSchema.DEFAULT_DETECTOR_PROFILE
            } else {
                normalized
            }
        }

        val loopDurationSec = parseClampedInt(
            obj = root,
            key = "loopDurationSec",
            defaultValue = LoopScriptSchema.DEFAULT_LOOP_DURATION_SEC,
            minValue = LoopScriptSchema.MIN_LOOP_DURATION_SEC,
            maxValue = LoopScriptSchema.MAX_LOOP_DURATION_SEC,
            warnings = warnings,
            contextLabel = "root"
        )

        val actionsArray = root.optJSONArray("actions")
            ?: return fallbackOutcome(
                reason = "Missing or non-array 'actions' field.",
                warnings = warnings
            )

        val validActions = ArrayList<LoopBeatAction>(actionsArray.length())
        val seenIds = HashSet<String>()
        var skippedCount = 0

        for (index in 0 until actionsArray.length()) {
            val item = actionsArray.optJSONObject(index)
            if (item == null) {
                skippedCount++
                warnings += "Skipped actions[$index]: entry is not a JSON object."
                continue
            }

            val parsedAction = parseSingleAction(
                obj = item,
                index = index,
                seenIds = seenIds,
                warnings = warnings
            )
            if (parsedAction == null) {
                skippedCount++
            } else {
                validActions += parsedAction
            }
        }

        if (validActions.isEmpty()) {
            return fallbackOutcome(
                reason = "Script contained zero valid actions after validation.",
                warnings = warnings,
                skippedCount = skippedCount
            )
        }

        return LoopParseOutcome(
            script = LoopScriptDefinition(
                schemaVersion = LoopScriptSchema.CURRENT_SCHEMA_VERSION,
                scriptId = scriptId,
                title = title,
                description = description,
                defaultDetectorProfile = defaultDetectorProfile,
                loopDurationSec = loopDurationSec,
                actions = validActions
            ),
            usedFallback = false,
            skippedActionCount = skippedCount,
            warnings = warnings,
            fatalError = null
        )
    }

    fun toJson(script: LoopScriptDefinition, indentSpaces: Int = 2): String {
        val actionsArray = JSONArray()
        for (action in script.actions) {
            actionsArray.put(encodeAction(action))
        }
        val root = JSONObject().apply {
            put("schemaVersion", script.schemaVersion)
            put("scriptId", script.scriptId)
            put("title", script.title)
            put("description", script.description)
            if (script.defaultDetectorProfile != null) {
                put("defaultDetectorProfile", script.defaultDetectorProfile)
            }
            put("loopDurationSec", script.loopDurationSec)
            put("actions", actionsArray)
        }
        return if (indentSpaces > 0) root.toString(indentSpaces) else root.toString()
    }

    private fun encodeAction(action: LoopBeatAction): JSONObject {
        val triggerObj = JSONObject().apply {
            action.trigger.elapsedSec?.let { put("elapsedSec", it) }
            action.trigger.segmentSec?.let { put("segmentSec", it) }
            if (action.trigger.lat != null && action.trigger.lon != null) {
                put("lat", action.trigger.lat)
                put("lon", action.trigger.lon)
                put("radiusMeters", action.trigger.radiusMeters)
            }
        }
        return JSONObject().apply {
            put("id", action.id)
            put("label", action.label)
            put("category", action.category)
            put("enabled", action.enabled)
            put("trigger", triggerObj)
            put("actionType", action.actionType.wireName)
            action.band?.let { put("band", it) }
            action.frequencyMhz?.let { put("frequencyMhz", it) }
            action.signalStrength?.let { put("signalStrength", it) }
            action.direction?.let { put("direction", it) }
            action.speedMph?.let { put("speedMph", it) }
            if (action.lat != null && action.lon != null) {
                put("lat", action.lat)
                put("lon", action.lon)
            }
            action.hardwareMuteCode?.let { put("hardwareMuteCode", it) }
            action.laserJammerConnected?.let { put("laserJammerConnected", it) }
            action.laserJammerState?.let { put("laserJammerState", it) }
            action.laserGunId?.let { put("laserGunId", it) }
            action.durationSec?.let { put("durationSec", it) }
            action.notes?.let { put("notes", it) }
        }
    }

    private fun parseSingleAction(
        obj: JSONObject,
        index: Int,
        seenIds: MutableSet<String>,
        warnings: MutableList<String>
    ): LoopBeatAction? {
        val ctx = "actions[$index]"
        val rawActionType = readOptionalString(obj, "actionType")
        val actionType = LoopActionType.fromWireName(rawActionType)
        if (actionType == null) {
            warnings += "Skipped $ctx: missing or unknown actionType '${rawActionType ?: "null"}'."
            return null
        }

        val triggerObj = obj.optJSONObject("trigger")
        if (triggerObj == null) {
            warnings += "Skipped $ctx (${actionType.wireName}): missing or invalid 'trigger' object."
            return null
        }
        val trigger = parseTrigger(triggerObj, ctx, warnings) ?: return null

        val rawId = readOptionalString(obj, "id") ?: "action_$index"
        val resolvedId = if (seenIds.add(rawId)) {
            rawId
        } else {
            val unique = "${rawId}_$index"
            seenIds.add(unique)
            warnings += "$ctx: duplicate action id '$rawId' renamed to '$unique'."
            unique
        }

        val label = readOptionalString(obj, "label") ?: actionType.wireName
        val category = readOptionalString(obj, "category") ?: actionType.defaultCategory

        val enabled = when {
            !obj.has("enabled") || obj.isNull("enabled") -> true
            obj.opt("enabled") is Boolean -> obj.optBoolean("enabled", true)
            else -> {
                warnings += "$ctx: non-boolean 'enabled'; defaulted to true."
                true
            }
        }

        val rawBand = readOptionalString(obj, "band")
        val band = if (rawBand != null) {
            LoopScriptSchema.normalizeBand(rawBand).also {
                if (it == null) warnings += "$ctx: unrecognized band '$rawBand' ignored."
            }
        } else {
            null
        }

        val frequencyMhz = readOptionalFiniteDouble(obj, "frequencyMhz", ctx, warnings)?.let { freq ->
            if (freq in 100.0..100_000.0) {
                freq
            } else {
                warnings += "$ctx: frequencyMhz $freq out of range (100..100000); ignored."
                null
            }
        }

        val signalStrength = readOptionalInt(obj, "signalStrength", ctx, warnings)?.let { bars ->
            if (bars in 0..8) {
                bars
            } else {
                val clamped = bars.coerceIn(0, 8)
                warnings += "$ctx: signalStrength $bars clamped to $clamped."
                clamped
            }
        }

        val rawDirection = readOptionalString(obj, "direction")
        val direction = if (rawDirection != null) {
            LoopScriptSchema.normalizeDirection(rawDirection).also {
                if (it == null) warnings += "$ctx: unrecognized direction '$rawDirection' ignored."
            }
        } else {
            null
        }

        val speedMph = readOptionalFiniteDouble(obj, "speedMph", ctx, warnings)?.let { spd ->
            val clamped = spd.coerceIn(0.0, 200.0)
            if (clamped != spd) warnings += "$ctx: speedMph $spd clamped to $clamped."
            clamped
        }

        val (payloadLat, payloadLon) = parseOptionalCoordinatePair(obj, ctx, warnings)

        var hardwareMuteCode = readOptionalInt(obj, "hardwareMuteCode", ctx, warnings)?.let { code ->
            if (code in 1..6) {
                code
            } else {
                warnings += "$ctx: hardwareMuteCode $code out of range (1..6); ignored."
                null
            }
        }
        if (hardwareMuteCode == 3 && band != null && band in LoopScriptSchema.LOCKOUT_PROTECTED_BANDS) {
            warnings += "$ctx: hardwareMuteCode 3 (lockout) blocked for protected band '$band'; cleared."
            hardwareMuteCode = null
        }

        val laserJammerConnected = when {
            !obj.has("laserJammerConnected") || obj.isNull("laserJammerConnected") -> null
            obj.opt("laserJammerConnected") is Boolean -> obj.optBoolean("laserJammerConnected")
            else -> {
                warnings += "$ctx: non-boolean 'laserJammerConnected' ignored."
                null
            }
        }

        val rawJammerState = readOptionalString(obj, "laserJammerState")
        val laserJammerState = if (rawJammerState != null) {
            LoopScriptSchema.normalizeLaserJammerState(rawJammerState).also {
                if (it == null) warnings += "$ctx: unrecognized laserJammerState '$rawJammerState' ignored."
            }
        } else {
            null
        }

        val laserGunId = readOptionalString(obj, "laserGunId")?.let { raw ->
            if (raw.length > MAX_LASER_GUN_ID_LENGTH) {
                warnings += "$ctx: laserGunId truncated to $MAX_LASER_GUN_ID_LENGTH chars."
                raw.take(MAX_LASER_GUN_ID_LENGTH)
            } else {
                raw
            }
        }

        val durationSec = readOptionalFiniteDouble(obj, "durationSec", ctx, warnings)?.let { dur ->
            val clamped = dur.coerceIn(0.1, 600.0)
            if (clamped != dur) warnings += "$ctx: durationSec $dur clamped to $clamped."
            clamped
        }

        val notes = readOptionalString(obj, "notes")?.take(MAX_NOTES_LENGTH)

        return LoopBeatAction(
            id = resolvedId,
            label = label,
            category = category,
            enabled = enabled,
            trigger = trigger,
            actionType = actionType,
            band = band,
            frequencyMhz = frequencyMhz,
            signalStrength = signalStrength,
            direction = direction,
            speedMph = speedMph,
            lat = payloadLat,
            lon = payloadLon,
            hardwareMuteCode = hardwareMuteCode,
            laserJammerConnected = laserJammerConnected,
            laserJammerState = laserJammerState,
            laserGunId = laserGunId,
            durationSec = durationSec,
            notes = notes
        )
    }

    private fun parseTrigger(
        triggerObj: JSONObject,
        ctx: String,
        warnings: MutableList<String>
    ): LoopTrigger? {
        val elapsedSec = readOptionalFiniteDouble(triggerObj, "elapsedSec", "$ctx.trigger", warnings)?.let { sec ->
            if (sec < 0.0) {
                warnings += "$ctx.trigger: negative elapsedSec $sec clamped to 0.0."
                0.0
            } else {
                sec
            }
        }
        val segmentSec = readOptionalFiniteDouble(triggerObj, "segmentSec", "$ctx.trigger", warnings)?.let { sec ->
            if (sec < 0.0) {
                warnings += "$ctx.trigger: negative segmentSec $sec clamped to 0.0."
                0.0
            } else {
                sec
            }
        }
        val (lat, lon) = parseOptionalCoordinatePair(triggerObj, "$ctx.trigger", warnings)

        val rawRadius = readOptionalFiniteDouble(triggerObj, "radiusMeters", "$ctx.trigger", warnings)
        val radiusMeters = if (rawRadius == null) {
            LoopScriptSchema.DEFAULT_TRIGGER_RADIUS_METERS
        } else {
            val clamped = rawRadius.coerceIn(
                LoopScriptSchema.MIN_TRIGGER_RADIUS_METERS,
                LoopScriptSchema.MAX_TRIGGER_RADIUS_METERS
            )
            if (clamped != rawRadius) {
                warnings += "$ctx.trigger: radiusMeters $rawRadius clamped to $clamped."
            }
            clamped
        }

        val candidate = LoopTrigger(
            elapsedSec = elapsedSec,
            segmentSec = segmentSec,
            lat = lat,
            lon = lon,
            radiusMeters = radiusMeters
        )
        if (!candidate.isTimeTriggered && !candidate.isLocationTriggered) {
            warnings += "Skipped $ctx: trigger requires elapsedSec/segmentSec or a valid lat/lon waypoint."
            return null
        }
        return candidate
    }

    private fun parseOptionalCoordinatePair(
        obj: JSONObject,
        ctx: String,
        warnings: MutableList<String>
    ): Pair<Double?, Double?> {
        val hasLat = obj.has("lat") && !obj.isNull("lat")
        val hasLon = obj.has("lon") && !obj.isNull("lon")
        if (!hasLat && !hasLon) return null to null

        val lat = readOptionalFiniteDouble(obj, "lat", ctx, warnings)
        val lon = readOptionalFiniteDouble(obj, "lon", ctx, warnings)
        if (lat == null || lon == null) {
            warnings += "$ctx: incomplete lat/lon coordinate pair ignored."
            return null to null
        }
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            warnings += "$ctx: out-of-range coordinates ($lat, $lon) ignored."
            return null to null
        }
        return lat to lon
    }

    private fun readOptionalString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.opt(key)
        return when (value) {
            is String -> value.trim().takeIf { it.isNotEmpty() }
            is Number -> value.toString().trim().takeIf { it.isNotEmpty() }
            else -> null
        }
    }

    private fun readOptionalFiniteDouble(
        obj: JSONObject,
        key: String,
        ctx: String,
        warnings: MutableList<String>
    ): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key)
        val parsed = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }
        if (parsed == null || !parsed.isFinite()) {
            warnings += "$ctx: invalid numeric value for '$key' ignored."
            return null
        }
        return parsed
    }

    private fun readOptionalInt(
        obj: JSONObject,
        key: String,
        ctx: String,
        warnings: MutableList<String>
    ): Int? {
        val d = readOptionalFiniteDouble(obj, key, ctx, warnings) ?: return null
        return d.toInt()
    }

    private fun parseClampedInt(
        obj: JSONObject,
        key: String,
        defaultValue: Int,
        minValue: Int,
        maxValue: Int,
        warnings: MutableList<String>,
        contextLabel: String
    ): Int {
        if (!obj.has(key) || obj.isNull(key)) {
            warnings += "$contextLabel: missing '$key'; defaulted to $defaultValue."
            return defaultValue
        }
        val parsed = readOptionalInt(obj, key, contextLabel, warnings) ?: return defaultValue
        val clamped = parsed.coerceIn(minValue, maxValue)
        if (clamped != parsed) {
            warnings += "$contextLabel: '$key' $parsed clamped to $clamped."
        }
        return clamped
    }

    private fun fallbackOutcome(
        reason: String,
        warnings: List<String>,
        skippedCount: Int = 0
    ): LoopParseOutcome = LoopParseOutcome(
        script = LoopScriptSchema.defaultFullCoverageScript(),
        usedFallback = true,
        skippedActionCount = skippedCount,
        warnings = warnings,
        fatalError = reason
    )
}
