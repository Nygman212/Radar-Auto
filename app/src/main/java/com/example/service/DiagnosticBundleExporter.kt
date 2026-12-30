package com.example.service

import android.content.Context
import com.example.BuildConfig
import com.example.auto.CarHardwareSnoopLogger
import com.example.state.AaVehicleDisplayConfig
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.ActivityLogEntry
import com.example.state.DriverMode
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import com.example.state.UnidenConnectionState
import com.example.state.VehicleProfile
import com.example.state.ViewportBoundsPx
import com.example.state.buildAaActiveVehicleKey
import com.example.uniden.BlePacketLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Privacy mode for one-button diagnostic `.zip` bundle exports.
 *
 * - [SANITIZED]: Redacts secrets/keys AND personal/location identifiers (lat/lon, BT MACs,
 *   VINs, exact CarHardware odometers, voice transcripts, and saved/private place/device names).
 * - [FULL_RAW]: Preserves coordinates, MACs, VINs, odometers, and private names for private
 *   developer debugging while STILL redacting API keys, tokens, and URL credentials.
 */
enum class DiagnosticExportMode(val fileTag: String, val label: String) {
    SANITIZED("sanitized", "Sanitized"),
    FULL_RAW("raw", "Full / Raw");

    val isSanitized: Boolean
        get() = this == SANITIZED

    companion object {
        fun fromSanitizedFlag(sanitized: Boolean): DiagnosticExportMode =
            if (sanitized) SANITIZED else FULL_RAW
    }
}

/**
 * Result metadata returned after writing a diagnostic `.zip` bundle.
 */
data class DiagnosticExportSummary(
    val mode: DiagnosticExportMode,
    val entryByteCounts: Map<String, Long>,
    val totalUncompressedBytes: Long,
    val exportedAtIso: String,
    val carHardwareHasPersistedData: Boolean = false
) {
    val entryCount: Int
        get() = entryByteCounts.size
}

/**
 * One-button diagnostic `.zip` bundle exporter with pure-JVM testable filename formatting,
 * secret/PII scrubbing, deterministic archive assembly, and O(line-length) streaming support
 * for large `CarHardwareSnoopLogger` telemetry rings (up to 10 MB on disk).
 *
 * Bandit CH 19 UI quips and Easter-egg banners are strictly excluded from all bundle entries.
 */
object DiagnosticBundleExporter {

    const val ENTRY_MANIFEST_JSON = "manifest.json"
    const val ENTRY_SYSTEM_SNAPSHOT = "system_snapshot.txt"
    const val ENTRY_SETTINGS_SNAPSHOT = "settings_snapshot.json"
    const val ENTRY_APP_ACTIVITY_LOG = "app_activity_log.txt"
    const val ENTRY_BLE_PACKET_LOG = "ble_packet_rolling.log"
    const val ENTRY_BLE_CURRENT_SESSION_LOG = "ble_current_session.log"
    const val ENTRY_CAR_HARDWARE_SNOOP_LOG = "car_hardware_snoop.log"
    const val ENTRY_OSM_CAMERA_SYNC_LOG = "osm_camera_sync.log"
    const val ENTRY_CRASH_RING_BUFFER = "crash_ring_buffer.txt"

    const val REDACTED_SECRET = "[REDACTED]"
    const val REDACTED_LAT_LON = "<REDACTED_LAT_LON>"
    const val REDACTED_MAC = "XX:XX:XX:XX:XX:XX"
    const val REDACTED_VIN = "<REDACTED_VIN>"
    const val REDACTED_ODOMETER = "odoM=<REDACTED>"
    const val REDACTED_PRIVATE = "<REDACTED_PRIVATE>"
    const val REDACTED_VOICE = "Heard: <REDACTED_VOICE>"

    const val MIN_SENSITIVE_LITERAL_LENGTH = 4

    const val CAR_HARDWARE_NO_DATA_PLACEHOLDER =
        "# No CarHardware telemetry records persisted on disk.\n"

    private const val ACTIVITY_LOG_HEADER_PREFIX = "=== RadarHUD App Activity Log ("
    private const val ACTIVITY_LOG_EMPTY_PLACEHOLDER = "No app activity log entries recorded."

    private const val MAX_STREAM_LINE_BYTES = 64 * 1024

    // Always-applied defensive secret patterns (in addition to ApiKeyVault & OsmCameraSyncLogger)
    private val URL_TOKEN_REGEX = Regex("""https?://[^\s"'<>\]\)]+""", RegexOption.IGNORE_CASE)
    private val URL_USERINFO_REGEX = Regex("""(https?://)([^/\s:@]+(?::[^/\s@]*)?)@""", RegexOption.IGNORE_CASE)
    private val QUERY_SECRET_REGEX = Regex(
        """([?&](?:key|api_key|apikey|token|access_token|auth|secret|signature|sig)=)([^&\s"'<>\]\)]+)""",
        RegexOption.IGNORE_CASE
    )
    private val BARE_KV_SECRET_REGEX = Regex(
        """(\b(?:key|api_key|apikey|token|access_token|secret|signature|sig)=)([^&\s"'<>\]\),;]+)""",
        RegexOption.IGNORE_CASE
    )
    private val HEADER_SECRET_REGEX = Regex(
        """((?:x-goog-api-key|x-api-key|api-key)\s*[:=]\s*)([^\s,;'"}\]]+)""",
        RegexOption.IGNORE_CASE
    )
    private val AUTH_BEARER_REGEX = Regex(
        """(Authorization\s*[:=]\s*Bearer\s+)([^\s,;'"}\]]+)""",
        RegexOption.IGNORE_CASE
    )
    private val STANDALONE_BEARER_REGEX = Regex(
        """(\bBearer\s+)([A-Za-z0-9\-._~+/]+=*)""",
        RegexOption.IGNORE_CASE
    )

    // SANITIZED-only patterns
    private val VOICE_HEARD_REGEX = Regex("""(?i)\bHeard:\s*[^\r\n]*""")
    private val BT_PROFILE_ID_REGEX = Regex("""(?i)\bbt:(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b""")
    private val BTNAME_PROFILE_ID_REGEX = Regex("""(?i)\bbtname:[A-Za-z0-9_.-]+""")
    private val BT_MAC_REGEX = Regex("""\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b""")
    private val VIN_17_REGEX = Regex("""\b[A-HJ-NPR-Z0-9]{17}\b""")
    private val CAR_HARDWARE_ODOMETER_REGEX = Regex("""\bodoM=-?\d+(?:\.\d+)?""")
    private val LOC_PAIR_REGEX = Regex(
        """(?i)\bloc\s*[:=]\s*\(?\s*-?\d{1,2}\.\d{3,}\s*[,/\s]\s*-?\d{1,3}\.\d{3,}\s*\)?"""
    )
    private val LABELED_COORD_REGEX = Regex(
        """(?i)(\b(?:lat|latitude|lon|lng|longitude)\s*[:=]\s*)(-?\d{1,3}\.\d{3,})"""
    )
    private val BARE_LAT_LON_PAIR_REGEX = Regex(
        """(?<![\d.])(-?\d{1,2}\.\d{3,})\s*,\s*(-?\d{1,3}\.\d{3,})(?![\d.])"""
    )

    // Hashed Android Auto diagnostic vehicle key (`MODEL#hex6` or `UNBOUND`)
    private val AA_MODEL_TOKEN_REGEX = Regex("""^[A-Z][A-Z0-9_]*$""")
    private val CANONICAL_AA_VEHICLE_KEY_REGEX = Regex("""^[A-Z][A-Z0-9_]*#[0-9a-fA-F]{6}$""")
    private val AA_SAFE_VEHICLE_KEY_VALUE_REGEX = Regex("""^(?:[A-Z][A-Z0-9_]*#[0-9a-fA-F]{6}|UNBOUND)$""")

    private val REDACTION_TOKENS = setOf(
        REDACTED_SECRET,
        REDACTED_LAT_LON,
        REDACTED_MAC,
        REDACTED_VIN,
        REDACTED_ODOMETER,
        REDACTED_PRIVATE,
        REDACTED_VOICE
    )

    /**
     * Pure-JVM deterministic filename builder formatted in UTC:
     * `radarhud_diagnostics_<sanitized|raw>_<yyyyMMdd_HHmmss>.zip`
     */
    fun buildExportFilename(
        mode: DiagnosticExportMode,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(nowMs))
        return "radarhud_diagnostics_${mode.fileTag}_$stamp.zip"
    }

    /**
     * Formats [nowMs] as a deterministic UTC ISO-8601 timestamp (`yyyy-MM-dd'T'HH:mm:ss'Z'`).
     */
    fun formatIsoUtc(nowMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(nowMs))

    /**
     * Pure-JVM text scrubber.
     *
     * Always applies secret/URL redaction (`ApiKeyVault.redactSecrets`, `OsmCameraSyncLogger.redactUrl`,
     * query/header/Bearer key scrubbing) in BOTH [DiagnosticExportMode.SANITIZED] and
     * [DiagnosticExportMode.FULL_RAW].
     *
     * In [DiagnosticExportMode.SANITIZED], additionally scrubs voice `"Heard: ..."` lines,
     * Bluetooth MAC addresses, 17-character VINs, CarHardware `odoM=...` values, decimal
     * lat/lon coordinates (`loc=`, `lat=`, `lon=`, `lng=`, bare pairs), and any non-blank
     * [extraSensitiveLiterals] of length >= 4 (matched longest-first, case-insensitively).
     */
    fun scrubDiagnosticText(
        rawText: String,
        mode: DiagnosticExportMode,
        extraSensitiveLiterals: Collection<String> = emptyList()
    ): String {
        if (rawText.isEmpty()) return ""
        val preparedLiterals = if (mode == DiagnosticExportMode.SANITIZED) {
            prepareSensitiveLiterals(extraSensitiveLiterals)
        } else {
            emptyList()
        }
        return scrubWithPreparedLiterals(rawText, mode, preparedLiterals)
    }

    private fun prepareSensitiveLiterals(extraSensitiveLiterals: Collection<String>): List<String> {
        if (extraSensitiveLiterals.isEmpty()) return emptyList()
        val seenLower = LinkedHashSet<String>()
        val cleaned = ArrayList<String>()
        for (raw in extraSensitiveLiterals) {
            val trimmed = raw.trim()
            if (trimmed.length < MIN_SENSITIVE_LITERAL_LENGTH) continue
            if (trimmed in REDACTION_TOKENS) continue
            if (BT_MAC_REGEX.matches(trimmed)) continue
            val key = trimmed.lowercase(Locale.US)
            if (seenLower.add(key)) {
                cleaned.add(trimmed)
            }
        }
        cleaned.sortByDescending { it.length }
        return cleaned
    }

    private fun scrubWithPreparedLiterals(
        rawText: String,
        mode: DiagnosticExportMode,
        preparedLiterals: List<String>
    ): String {
        if (rawText.isEmpty()) return ""

        // 1) ALWAYS applied in BOTH SANITIZED and FULL_RAW
        var out = runCatching { ApiKeyVault.redactSecrets(rawText) }.getOrDefault(rawText)
        out = URL_TOKEN_REGEX.replace(out) { match ->
            val candidate = match.value
            runCatching { OsmCameraSyncLogger.redactUrl(candidate) }
                .getOrElse { URL_USERINFO_REGEX.replace(candidate, "$1$REDACTED_SECRET@") }
        }
        out = URL_USERINFO_REGEX.replace(out, "$1$REDACTED_SECRET@")
        out = QUERY_SECRET_REGEX.replace(out, "$1$REDACTED_SECRET")
        out = BARE_KV_SECRET_REGEX.replace(out) { match ->
            val keyPrefix = match.groupValues[1]
            val value = match.groupValues[2]
            if (keyPrefix.equals("key=", ignoreCase = true) &&
                AA_SAFE_VEHICLE_KEY_VALUE_REGEX.matches(value)
            ) {
                match.value
            } else {
                "$keyPrefix$REDACTED_SECRET"
            }
        }
        out = HEADER_SECRET_REGEX.replace(out, "$1$REDACTED_SECRET")
        out = AUTH_BEARER_REGEX.replace(out, "$1$REDACTED_SECRET")
        out = STANDALONE_BEARER_REGEX.replace(out, "$1$REDACTED_SECRET")

        if (mode == DiagnosticExportMode.FULL_RAW) {
            return out
        }

        // 2) SANITIZED-only personal/location/hardware scrubs
        out = VOICE_HEARD_REGEX.replace(out, REDACTED_VOICE)
        out = BT_PROFILE_ID_REGEX.replace(out, REDACTED_PRIVATE)
        out = BTNAME_PROFILE_ID_REGEX.replace(out, REDACTED_PRIVATE)
        out = BT_MAC_REGEX.replace(out, REDACTED_MAC)
        out = VIN_17_REGEX.replace(out, REDACTED_VIN)
        out = CAR_HARDWARE_ODOMETER_REGEX.replace(out, REDACTED_ODOMETER)
        out = LOC_PAIR_REGEX.replace(out, "loc=$REDACTED_LAT_LON")
        out = LABELED_COORD_REGEX.replace(out, "$1$REDACTED_LAT_LON")
        out = BARE_LAT_LON_PAIR_REGEX.replace(out, REDACTED_LAT_LON)

        for (literal in preparedLiterals) {
            if (out.contains(literal, ignoreCase = true)) {
                out = Regex(Regex.escape(literal), RegexOption.IGNORE_CASE)
                    .replace(out, REDACTED_PRIVATE)
            }
        }

        return out
    }

    /**
     * Pure-JVM JSON builder for `manifest.json` without Android `org.json` dependencies.
     */
    fun buildManifestJson(
        versionName: String,
        versionCode: Int,
        mode: DiagnosticExportMode,
        exportedAtIso: String,
        entryByteCounts: Map<String, Long>
    ): String = buildString {
        appendLine("{")
        appendLine("  \"schemaVersion\": 1,")
        appendLine("  \"versionName\": ${jsonString(versionName)},")
        appendLine("  \"versionCode\": $versionCode,")
        appendLine("  \"mode\": ${jsonString(mode.name)},")
        appendLine("  \"modeTag\": ${jsonString(mode.fileTag)},")
        appendLine("  \"modeLabel\": ${jsonString(mode.label)},")
        appendLine("  \"exportedAtIso\": ${jsonString(exportedAtIso)},")
        appendLine("  \"banditCh19Excluded\": true,")
        appendLine(
            "  \"note\": ${
                jsonString(
                    "Bandit CH 19 UI quips and Easter-egg banners are strictly excluded from every diagnostic bundle entry."
                )
            },"
        )
        appendLine("  \"entryByteCounts\": {")
        val entries = entryByteCounts.entries.toList()
        entries.forEachIndexed { index, (name, bytes) ->
            val comma = if (index < entries.lastIndex) "," else ""
            appendLine("    ${jsonString(name)}: $bytes$comma")
        }
        appendLine("  }")
        append("}")
    }

    /**
     * Ensures an Android Auto diagnostic vehicle key is strictly formatted as privacy-safe
     * `MODEL#hex6` (or `"UNBOUND"` when blank with no [fallbackProfile]), never emitting raw
     * Bluetooth MAC IDs (`"bt:AA:BB:..."`) or user-authored custom vehicle names in either mode.
     */
    fun sanitizeAaVehicleKey(
        rawKey: String?,
        fallbackProfile: VehicleProfile? = null
    ): String {
        val trimmed = rawKey?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return fallbackProfile?.let {
                buildAaActiveVehicleKey(it.avatarModel.name, it.id)
            } ?: "UNBOUND"
        }
        if (CANONICAL_AA_VEHICLE_KEY_REGEX.matches(trimmed)) {
            val hashIdx = trimmed.indexOf('#')
            return trimmed.substring(0, hashIdx + 1) +
                trimmed.substring(hashIdx + 1).lowercase(Locale.US)
        }
        val hashIdx = trimmed.indexOf('#')
        if (hashIdx > 0) {
            val candidateModel = trimmed.substring(0, hashIdx)
            val remainder = trimmed.substring(hashIdx + 1)
            if (AA_MODEL_TOKEN_REGEX.matches(candidateModel) && remainder.isNotEmpty()) {
                return buildAaActiveVehicleKey(candidateModel, remainder)
            }
        }
        val modelToken = fallbackProfile?.avatarModel?.name ?: "VEHICLE"
        return buildAaActiveVehicleKey(modelToken, trimmed)
    }

    /**
     * Pure-JVM JSON builder for an [AaViewportDiagnosticsSnapshot] block without Android `org.json`
     * dependencies. Emits `"null"` when [snapshot] is `null` or `!snapshot.hasValidSurface`.
     *
     * Never emits raw Bluetooth MAC profile IDs or custom vehicle names in either [mode].
     */
    fun buildAaViewportJsonBlock(
        snapshot: AaViewportDiagnosticsSnapshot?,
        mode: DiagnosticExportMode,
        indent: String = "  "
    ): String {
        if (snapshot == null || !snapshot.hasValidSurface) return "null"
        val fieldIndent = "$indent  "
        val sourceLabel = if (snapshot.isLiveSession) "LIVE" else "LAST_SEEN"
        val safeVehicleKey = sanitizeAaVehicleKey(snapshot.activeVehicleKey)
        val displayConfigBlock = buildAaDisplayConfigJsonBlock(
            config = snapshot.activeDisplayConfig,
            indent = fieldIndent
        )
        return buildString(768) {
            appendLine("{")
            appendLine("$fieldIndent\"source\": ${jsonString(sourceLabel)},")
            appendLine("$fieldIndent\"capturedAtMs\": ${snapshot.capturedAtMs},")
            appendLine("$fieldIndent\"surfaceWidthPx\": ${snapshot.surfaceWidthPx},")
            appendLine("$fieldIndent\"surfaceHeightPx\": ${snapshot.surfaceHeightPx},")
            appendLine("$fieldIndent\"surfaceDpi\": ${snapshot.surfaceDpi},")
            appendLine("$fieldIndent\"visibleBounds\": ${buildViewportBoundsJson(snapshot.visibleBounds)},")
            appendLine("$fieldIndent\"stableBounds\": ${buildViewportBoundsJson(snapshot.stableBounds)},")
            appendLine("$fieldIndent\"leftOverhangRatio\": ${jsonFiniteFloat(snapshot.leftOverhangRatio)},")
            appendLine("$fieldIndent\"topOverhangRatio\": ${jsonFiniteFloat(snapshot.topOverhangRatio)},")
            appendLine("$fieldIndent\"rightOverhangRatio\": ${jsonFiniteFloat(snapshot.rightOverhangRatio)},")
            appendLine("$fieldIndent\"bottomOverhangRatio\": ${jsonFiniteFloat(snapshot.bottomOverhangRatio)},")
            appendLine("$fieldIndent\"detectedShape\": ${jsonString(snapshot.detectedShape.name)},")
            appendLine("$fieldIndent\"effectiveShape\": ${jsonString(snapshot.effectiveShape.name)},")
            appendLine("$fieldIndent\"effectiveSessionBarMode\": ${jsonString(snapshot.effectiveSessionBarMode.name)},")
            appendLine("$fieldIndent\"effectiveRightControlsLayout\": ${jsonString(snapshot.effectiveRightControlsLayout.name)},")
            appendLine("$fieldIndent\"useRightWingOverhang\": ${snapshot.useRightWingOverhang},")
            appendLine("$fieldIndent\"playCompliantModeActive\": ${snapshot.playCompliantModeActive},")
            appendLine("$fieldIndent\"activeVehicleKey\": ${jsonString(safeVehicleKey)},")
            appendLine("$fieldIndent\"activeDisplayConfig\": $displayConfigBlock")
            append("$indent}")
        }
    }

    private fun buildViewportBoundsJson(bounds: ViewportBoundsPx): String =
        "{\"left\": ${bounds.left}, \"top\": ${bounds.top}, \"right\": ${bounds.right}, " +
            "\"bottom\": ${bounds.bottom}, \"width\": ${bounds.width}, \"height\": ${bounds.height}}"

    private fun buildAaDisplayConfigJsonBlock(
        config: AaVehicleDisplayConfig,
        indent: String
    ): String {
        val norm = config.normalized()
        val fieldIndent = "$indent  "
        return buildString(320) {
            appendLine("{")
            appendLine("$fieldIndent\"shapeOverride\": ${jsonString(norm.shapeOverride.name)},")
            appendLine("$fieldIndent\"sessionBarMode\": ${jsonString(norm.sessionBarMode.name)},")
            appendLine("$fieldIndent\"rightControlsLayout\": ${jsonString(norm.rightControlsLayout.name)},")
            appendLine("$fieldIndent\"topTrimDp\": ${norm.topTrimDp},")
            appendLine("$fieldIndent\"leftTrimDp\": ${norm.leftTrimDp},")
            appendLine("$fieldIndent\"rightTrimDp\": ${norm.rightTrimDp},")
            appendLine("$fieldIndent\"bottomTrimDp\": ${norm.bottomTrimDp},")
            appendLine("$fieldIndent\"dialogOffsetXDp\": ${norm.dialogOffsetXDp},")
            appendLine("$fieldIndent\"dialogOffsetYDp\": ${norm.dialogOffsetYDp},")
            appendLine("$fieldIndent\"autoWingConfirmed\": ${norm.autoWingConfirmed}")
            append("$indent}")
        }
    }

    private fun jsonFiniteFloat(value: Float, fallback: Float = 0f): String {
        val clean = if (value.isFinite()) {
            if (value == -0.0f) 0f else value
        } else {
            fallback
        }
        return clean.toString()
    }

    /**
     * Pure-JVM JSON builder for `settings_snapshot.json`.
     *
     * Never emits API keys, `PARKED_VEHICLE_PINS_JSON`, or saved place coordinates/labels.
     * In [DiagnosticExportMode.SANITIZED], also omits last-known GPS coordinates, Bluetooth MACs,
     * paired BLE UUIDs, custom vehicle names, and custom Overpass URLs.
     */
    fun buildSettingsSnapshotJson(
        settings: RadarHudSettings,
        activeVehicleProfile: VehicleProfile,
        driverMode: DriverMode,
        mode: DiagnosticExportMode,
        aaViewportSnapshot: AaViewportDiagnosticsSnapshot? = RadarAppState.aaViewportDiagnostics.value
    ): String {
        val vehicleDisplayLabel = when {
            mode == DiagnosticExportMode.FULL_RAW -> activeVehicleProfile.displayName
            activeVehicleProfile.isBuiltInPreset && !activeVehicleProfile.hasCustomName ->
                activeVehicleProfile.displayName
            else -> REDACTED_PRIVATE
        }
        val redactedOverpass = if (mode == DiagnosticExportMode.FULL_RAW && settings.overpassEndpointUrl.isNotBlank()) {
            runCatching { OsmCameraSyncLogger.redactUrl(settings.overpassEndpointUrl) }
                .getOrDefault(REDACTED_SECRET)
        } else {
            ""
        }

        return buildString {
            appendLine("{")
            appendLine("  \"exportMode\": ${jsonString(mode.name)},")
            appendLine("  \"driverMode\": ${jsonString(driverMode.name)},")
            appendLine("  \"appThemeMode\": ${jsonString(settings.appThemeMode.name)},")
            appendLine("  \"mapStyleMode\": ${jsonString(settings.mapStyleMode.name)},")
            appendLine("  \"mapViewTheme\": ${jsonString(settings.mapViewTheme.name)},")
            appendLine("  \"mapHeadingUp\": ${settings.mapHeadingUp},")
            appendLine("  \"useMetricUnits\": ${settings.useMetricUnits},")
            appendLine("  \"use24HourTime\": ${settings.use24HourTime},")
            appendLine("  \"topHudFontScale\": ${settings.clampedTopHudFontScale},")
            appendLine("  \"phoneAlertCardSize\": ${jsonString(settings.phoneAlertCardSize.name)},")
            appendLine("  \"playCompliantAaLayoutEnabled\": ${settings.playCompliantAaLayoutEnabled},")
            appendLine("  \"diagnosticsUnlocked\": ${settings.diagnosticsUnlocked},")
            appendLine("  \"carHardwareSnoopEnabled\": ${CarHardwareSnoopLogger.isEnabled()},")
            appendLine("  \"adapterType\": ${jsonString(settings.adapterType.name)},")
            appendLine("  \"unidenDetectorModel\": ${jsonString(settings.unidenDetectorModel.name)},")
            appendLine("  \"autoR8ModeEnabled\": ${settings.autoR8ModeEnabled},")
            appendLine("  \"alertThresholdMiles\": ${settings.alertThresholdMiles},")
            appendLine("  \"corridorWidthMeters\": ${settings.corridorWidthMeters},")
            appendLine("  \"lookaheadMiles\": ${settings.lookaheadMiles},")
            appendLine("  \"sabrePollingIntervalSec\": ${settings.sabrePollingIntervalSec},")
            appendLine("  \"adaptivePollingEnabled\": ${settings.adaptivePollingEnabled},")
            appendLine("  \"ttsEnabled\": ${settings.ttsEnabled},")
            appendLine("  \"audioDuckingEnabled\": ${settings.audioDuckingEnabled},")
            appendLine("  \"alertTonesEnabled\": ${settings.alertTonesEnabled},")
            appendLine("  \"geigerTicksEnabled\": ${settings.geigerTicksEnabled},")
            appendLine("  \"volumeKeyQuickMuteEnabled\": ${settings.volumeKeyQuickMuteEnabled},")
            appendLine("  \"bsmFilterEnabled\": ${settings.bsmFilterEnabled},")
            appendLine("  \"bsmSuppressionThreshold\": ${settings.bsmSuppressionThreshold},")
            appendLine("  \"autoLockoutsEnabled\": ${settings.autoLockoutsEnabled},")
            appendLine("  \"autoLockoutPassCount\": ${settings.autoLockoutPassCount},")
            appendLine("  \"defaultLockoutRadiusMeters\": ${settings.defaultLockoutRadiusMeters},")
            appendLine("  \"defaultLockoutHeadingConeDeg\": ${settings.defaultLockoutHeadingConeDeg},")
            appendLine("  \"speedCameraAlertsEnabled\": ${settings.speedCameraAlertsEnabled},")
            appendLine("  \"redLightCameraAlertsEnabled\": ${settings.redLightCameraAlertsEnabled},")
            appendLine("  \"cameraDownloadRadiusMi\": ${settings.clampedCameraDownloadRadiusMi},")
            appendLine("  \"cameraWeeklyWifiAutoRefreshEnabled\": ${settings.cameraWeeklyWifiAutoRefreshEnabled},")
            appendLine("  \"overpassCustomEndpointConfigured\": ${settings.overpassEndpointUrl.isNotBlank()},")
            if (mode == DiagnosticExportMode.FULL_RAW && redactedOverpass.isNotBlank()) {
                appendLine("  \"overpassEndpointUrl\": ${jsonString(redactedOverpass)},")
            }
            appendLine("  \"showRoadControlsEnabled\": ${settings.showRoadControlsEnabled},")
            appendLine("  \"roadControlDownloadRadiusMi\": ${settings.clampedRoadControlDownloadRadiusMi},")
            appendLine("  \"roadControlWeeklyWifiAutoRefreshEnabled\": ${settings.roadControlWeeklyWifiAutoRefreshEnabled},")
            appendLine("  \"showWazeHeatmapEnabled\": ${settings.showWazeHeatmapEnabled},")
            appendLine("  \"showHeatmapLayer\": ${settings.showHeatmapLayer},")
            appendLine("  \"showSabreHeatmapLayer\": ${settings.showSabreHeatmapLayer},")
            appendLine("  \"showWeatherRadarLayer\": ${settings.showWeatherRadarLayer},")
            appendLine("  \"showAircraftLayer\": ${settings.showAircraftLayer},")
            appendLine("  \"showTrafficLayer\": ${settings.showTrafficLayer},")
            appendLine("  \"showBreadcrumbs7Day\": ${settings.showBreadcrumbs7Day},")
            appendLine("  \"highwayFollowZoomMode\": ${jsonString(settings.highwayFollowZoomMode.name)},")
            appendLine("  \"speedAutoZoomEnabled\": ${settings.speedAutoZoomEnabled},")
            appendLine("  \"twistyRouteEnabled\": ${settings.twistyRouteEnabled},")
            appendLine("  \"twistyWindingness\": ${jsonString(settings.twistyWindingness.name)},")
            appendLine("  \"twistyHilliness\": ${jsonString(settings.twistyHilliness.name)},")
            appendLine("  \"twistyMaxDetourCap\": ${jsonString(settings.twistyMaxDetourCap.name)},")
            appendLine("  \"mapTileCacheMaxMb\": ${settings.clampedMapTileCacheMaxMb},")
            appendLine("  \"garageMuteAllowKa\": ${settings.garageMuteAllowKa},")
            appendLine("  \"garageMuteAllowLaser\": ${settings.garageMuteAllowLaser},")
            appendLine("  \"garageMuteAllowPop\": ${settings.garageMuteAllowPop},")
            appendLine("  \"garagePriorityExemptZoneCount\": ${settings.garagePriorityExemptZoneIds.size},")
            if (mode == DiagnosticExportMode.FULL_RAW) {
                appendLine("  \"preferredR8Address\": ${jsonString(settings.preferredR8Address)},")
                appendLine("  \"lastPairedBleUuid\": ${jsonString(settings.lastPairedBleUuid)},")
            } else {
                appendLine("  \"hasPreferredR8Address\": ${settings.preferredR8Address.isNotBlank()},")
                appendLine("  \"hasLastPairedBleUuid\": ${settings.lastPairedBleUuid.isNotBlank()},")
            }
            appendLine("  \"activeVehicleProfile\": {")
            appendLine("    \"displayName\": ${jsonString(vehicleDisplayLabel)},")
            appendLine("    \"avatarModel\": ${jsonString(activeVehicleProfile.avatarModel.name)},")
            appendLine("    \"clusterTelemetryMode\": ${jsonString(activeVehicleProfile.clusterTelemetryMode.name)},")
            appendLine("    \"isBuiltInPreset\": ${activeVehicleProfile.isBuiltInPreset},")
            appendLine("    \"isElectricVehicle\": ${activeVehicleProfile.isElectricVehicle?.toString() ?: "null"},")
            appendLine("    \"hasBluetoothLink\": ${!activeVehicleProfile.bluetoothAddress.isNullOrBlank()},")
            appendLine("    \"hasAssociatedDetector\": ${!activeVehicleProfile.associatedDetectorAddress.isNullOrBlank()},")
            appendLine("    \"aaDisplayConfig\": ${buildAaDisplayConfigJsonBlock(activeVehicleProfile.toAaDisplayConfig(), indent = "    ")}")
            appendLine("  },")
            appendLine("  \"aaViewportDiagnostics\": ${buildAaViewportJsonBlock(aaViewportSnapshot, mode, indent = "  ")}")
            append("}")
        }
    }

    /**
     * Pure-JVM chronological merger combining persisted dual-segment [AppActivityLogger] lines
     * (`.1` older + active newer) with live [inMemoryLines] from the current process session.
     *
     * Preserves prior pre-restart `[NAV]`, `[LIMIT]`, `[BLE]`, `[R8 ALERT]`, `[R8 GPS]`, and
     * `[GARAGE MUTE]` events while deduplicating overlapping current-session tail lines,
     * applying [ApiKeyVault.redactSecrets], and stripping any Bandit CH 19 quip lines.
     */
    fun mergeActivityLogLines(
        persistedLines: List<String>,
        inMemoryLines: List<String>
    ): List<String> {
        val cleanPersisted = ArrayList<String>(persistedLines.size)
        for (raw in persistedLines) {
            val normalized = normalizeMergeableActivityLine(raw)
            if (normalized != null) cleanPersisted.add(normalized)
        }
        val cleanInMemory = ArrayList<String>(inMemoryLines.size)
        for (raw in inMemoryLines) {
            val normalized = normalizeMergeableActivityLine(raw)
            if (normalized != null) cleanInMemory.add(normalized)
        }

        if (cleanPersisted.isEmpty()) return cleanInMemory
        if (cleanInMemory.isEmpty()) return cleanPersisted
        if (containsContiguousSublist(haystack = cleanPersisted, needle = cleanInMemory)) {
            return cleanPersisted
        }
        if (containsContiguousSublist(haystack = cleanInMemory, needle = cleanPersisted)) {
            return cleanInMemory
        }

        val maxOverlap = minOf(cleanPersisted.size, cleanInMemory.size)
        var overlap = 0
        for (k in maxOverlap downTo 1) {
            if (matchesSuffixToPrefix(cleanPersisted, cleanInMemory, k)) {
                overlap = k
                break
            }
        }

        val merged = ArrayList<String>(cleanPersisted.size + (cleanInMemory.size - overlap))
        merged.addAll(cleanPersisted)
        for (i in overlap until cleanInMemory.size) {
            merged.add(cleanInMemory[i])
        }
        return merged
    }

    /**
     * Pure-JVM builder for `app_activity_log.txt` that merges [persistedLines] and [inMemoryLines]
     * chronologically, strips Bandit CH 19 quips, and scrubs every exported line through
     * [ApiKeyVault.redactSecrets] and [DiagnosticExportMode] (`SANITIZED` vs `FULL_RAW`) scrubbers.
     */
    @JvmOverloads
    fun buildAppActivityLogText(
        persistedLines: List<String>,
        inMemoryLines: List<String>,
        mode: DiagnosticExportMode = DiagnosticExportMode.FULL_RAW,
        extraSensitiveLiterals: Collection<String> = emptyList()
    ): String {
        val merged = mergeActivityLogLines(
            persistedLines = persistedLines,
            inMemoryLines = inMemoryLines
        )
        val preparedLiterals = if (mode == DiagnosticExportMode.SANITIZED) {
            prepareSensitiveLiterals(extraSensitiveLiterals)
        } else {
            emptyList()
        }
        val scrubbedLines = ArrayList<String>(merged.size)
        for (line in merged) {
            if (AppActivityLogger.isBanditCh19QuipLine(line)) continue
            val scrubbed = scrubWithPreparedLiterals(line, mode, preparedLiterals).trim()
            if (scrubbed.isNotEmpty() && !AppActivityLogger.isBanditCh19QuipLine(scrubbed)) {
                scrubbedLines.add(scrubbed)
            }
        }
        if (scrubbedLines.isEmpty()) {
            return "=== RadarHUD App Activity Log (0/${RadarAppState.DIAGNOSTIC_ACTIVITY_RING_MAX_ENTRIES}) ===\n$ACTIVITY_LOG_EMPTY_PLACEHOLDER"
        }
        return buildString(scrubbedLines.size * 96 + 80) {
            appendLine("=== RadarHUD App Activity Log (${scrubbedLines.size}/${RadarAppState.DIAGNOSTIC_ACTIVITY_RING_MAX_ENTRIES}) ===")
            for (line in scrubbedLines) {
                appendLine(line)
            }
        }.trimEnd()
    }

    /**
     * Pure-JVM `File`-backed assembler for `app_activity_log.txt` that flushes pending off-Main
     * [AppActivityLogger] writes, reads persisted `.1` + active segments from [logDir], merges
     * live [inMemoryEntries] without duplicating current-session tail lines, and scrubs every line
     * for [mode] (`SANITIZED` vs `FULL_RAW`) with zero Bandit CH 19 leakage.
     */
    @JvmOverloads
    fun assembleAppActivityLogFromDiskAndMemory(
        logDir: File?,
        inMemoryEntries: List<ActivityLogEntry> = RadarAppState.snapshotDiagnosticActivityLog(),
        mode: DiagnosticExportMode = DiagnosticExportMode.FULL_RAW,
        extraSensitiveLiterals: Collection<String> = emptyList(),
        flushTimeoutMs: Long = AppActivityLogger.DEFAULT_FLUSH_TIMEOUT_MS
    ): String {
        safeBestEffort { AppActivityLogger.flushPending(flushTimeoutMs) }
        val persistedLines = if (logDir != null) {
            safeReadOrDefault(emptyList()) { AppActivityLogger.readPersistedLines(logDir) }
        } else {
            emptyList()
        }
        val inMemoryLines = ArrayList<String>(inMemoryEntries.size)
        for (entry in inMemoryEntries) {
            if (!AppActivityLogger.isBanditCh19LogEntry(entry.tag, entry.message)) {
                inMemoryLines.add(RadarAppState.formatDiagnosticActivityLogLine(entry))
            }
        }
        return buildAppActivityLogText(
            persistedLines = persistedLines,
            inMemoryLines = inMemoryLines,
            mode = mode,
            extraSensitiveLiterals = extraSensitiveLiterals
        )
    }

    private fun normalizeMergeableActivityLine(raw: String): String? {
        if (raw.isBlank()) return null
        val singleLine = raw
            .replace("\r\n", " ")
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
        if (singleLine.isEmpty()) return null
        if (singleLine.startsWith(ACTIVITY_LOG_HEADER_PREFIX) && singleLine.endsWith("===")) {
            return null
        }
        if (singleLine == ACTIVITY_LOG_EMPTY_PLACEHOLDER) return null
        return AppActivityLogger.sanitizeLineForPersistence(singleLine)
    }

    private fun containsContiguousSublist(haystack: List<String>, needle: List<String>): Boolean {
        if (needle.isEmpty()) return true
        if (needle.size > haystack.size) return false
        val lastStart = haystack.size - needle.size
        val firstElem = needle[0]
        outer@ for (start in 0..lastStart) {
            if (haystack[start] != firstElem) continue
            for (j in 1 until needle.size) {
                if (haystack[start + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun matchesSuffixToPrefix(
        older: List<String>,
        newer: List<String>,
        overlapLen: Int
    ): Boolean {
        val olderOffset = older.size - overlapLen
        for (i in 0 until overlapLen) {
            if (older[olderOffset + i] != newer[i]) return false
        }
        return true
    }

    private fun scrubActivityLogReportForZip(
        rawContent: String,
        mode: DiagnosticExportMode,
        preparedLiterals: List<String>
    ): String {
        if (rawContent.isEmpty()) return ""
        val lines = rawContent.split('\n')
        val outLines = ArrayList<String>(lines.size)
        for (rawLine in lines) {
            val trimmedCr = rawLine.trimEnd('\r')
            if (trimmedCr.isNotBlank() && AppActivityLogger.isBanditCh19QuipLine(trimmedCr)) {
                continue
            }
            val scrubbed = scrubWithPreparedLiterals(trimmedCr, mode, preparedLiterals)
            if (scrubbed.isNotBlank() && AppActivityLogger.isBanditCh19QuipLine(scrubbed)) {
                continue
            }
            outLines.add(scrubbed)
        }
        return outLines.joinToString("\n")
    }

    /**
     * Pure-JVM deterministic `.zip` archive writer.
     *
     * Streams [carHardwareStreamWriter] line-by-line through a non-closing [FilterOutputStream]
     * wrapper applying [scrubDiagnosticText] per line so 10 MB CarHardware telemetry rings never
     * load into heap as a single `String`.
     *
     * If [manifestJson] is non-blank, it is scrubbed and written verbatim as `manifest.json`.
     * If [manifestJson] is blank, `manifest.json` is auto-generated from [versionName],
     * [versionCode], [mode], [nowMs], and exact uncompressed entry byte counts (including the
     * streamed `car_hardware_snoop.log` byte count).
     */
    fun writeBundleZip(
        output: OutputStream,
        mode: DiagnosticExportMode,
        manifestJson: String,
        systemSnapshotText: String,
        settingsSnapshotJson: String,
        appActivityLogText: String,
        bleLogText: String,
        osmCameraSyncLogText: String,
        crashRingReportText: String,
        carHardwareStreamWriter: ((OutputStream) -> Unit)? = null,
        extraSensitiveLiterals: Collection<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        versionName: String = "",
        versionCode: Int = 0,
        bleCurrentSessionLogText: String? = null
    ): DiagnosticExportSummary {
        val preparedLiterals = if (mode == DiagnosticExportMode.SANITIZED) {
            prepareSensitiveLiterals(extraSensitiveLiterals)
        } else {
            emptyList()
        }
        val exportedAtIso = formatIsoUtc(nowMs)
        val entryByteCounts = LinkedHashMap<String, Long>()
        var carHardwareHasData = false

        ZipOutputStream(NonClosingOutputStream(output)).use { zos ->
            fun writeTextEntry(entryName: String, rawContent: String) {
                val scrubbed = if (entryName == ENTRY_APP_ACTIVITY_LOG) {
                    scrubActivityLogReportForZip(rawContent, mode, preparedLiterals)
                } else {
                    scrubWithPreparedLiterals(rawContent, mode, preparedLiterals)
                }
                val bytes = scrubbed.toByteArray(Charsets.UTF_8)
                zos.putNextEntry(ZipEntry(entryName).apply { time = nowMs })
                zos.write(bytes)
                zos.closeEntry()
                entryByteCounts[entryName] = bytes.size.toLong()
            }

            writeTextEntry(ENTRY_SYSTEM_SNAPSHOT, systemSnapshotText)
            writeTextEntry(ENTRY_SETTINGS_SNAPSHOT, settingsSnapshotJson)
            writeTextEntry(ENTRY_APP_ACTIVITY_LOG, appActivityLogText)
            writeTextEntry(ENTRY_BLE_PACKET_LOG, bleLogText)
            if (bleCurrentSessionLogText != null) {
                writeTextEntry(ENTRY_BLE_CURRENT_SESSION_LOG, bleCurrentSessionLogText)
            }

            // Stream CarHardware log line-by-line into the zip entry without closing ZipOutputStream
            zos.putNextEntry(ZipEntry(ENTRY_CAR_HARDWARE_SNOOP_LOG).apply { time = nowMs })
            val carBytesWritten: Long = if (carHardwareStreamWriter != null) {
                val lineScrubber = LineScrubbingOutputStream(
                    target = NonClosingOutputStream(zos),
                    mode = mode,
                    preparedLiterals = preparedLiterals
                )
                carHardwareStreamWriter.invoke(lineScrubber)
                lineScrubber.finish()
                if (lineScrubber.bytesWritten > 0L) {
                    carHardwareHasData = true
                    lineScrubber.bytesWritten
                } else {
                    val placeholderBytes = CAR_HARDWARE_NO_DATA_PLACEHOLDER.toByteArray(Charsets.UTF_8)
                    zos.write(placeholderBytes)
                    placeholderBytes.size.toLong()
                }
            } else {
                val placeholderBytes = CAR_HARDWARE_NO_DATA_PLACEHOLDER.toByteArray(Charsets.UTF_8)
                zos.write(placeholderBytes)
                placeholderBytes.size.toLong()
            }
            zos.closeEntry()
            entryByteCounts[ENTRY_CAR_HARDWARE_SNOOP_LOG] = carBytesWritten

            writeTextEntry(ENTRY_OSM_CAMERA_SYNC_LOG, osmCameraSyncLogText)
            writeTextEntry(ENTRY_CRASH_RING_BUFFER, crashRingReportText)

            val resolvedManifestJson = if (manifestJson.isNotBlank()) {
                manifestJson
            } else {
                buildManifestJson(
                    versionName = versionName,
                    versionCode = versionCode,
                    mode = mode,
                    exportedAtIso = exportedAtIso,
                    entryByteCounts = entryByteCounts
                )
            }
            writeTextEntry(ENTRY_MANIFEST_JSON, resolvedManifestJson)
            zos.flush()
        }

        val totalBytes = entryByteCounts.values.sum()
        return DiagnosticExportSummary(
            mode = mode,
            entryByteCounts = entryByteCounts.toMap(),
            totalUncompressedBytes = totalBytes,
            exportedAtIso = exportedAtIso,
            carHardwareHasPersistedData = carHardwareHasData
        )
    }

    /**
     * Android Context orchestrator that flushes rolling disk logs, collects live diagnostic
     * snapshots + sensitive literals (when [mode] is [DiagnosticExportMode.SANITIZED]), streams
     * `CarHardwareSnoopLogger` line-by-line without loading the 10 MB ring into heap, and writes
     * the complete `.zip` bundle to [output] on [Dispatchers.IO].
     */
    suspend fun exportToOutputStream(
        context: Context,
        output: OutputStream,
        mode: DiagnosticExportMode,
        systemSnapshotText: String,
        extraSensitiveLiterals: Collection<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): DiagnosticExportSummary = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext ?: context
        val contextFilesDir = safeReadOrDefault<File?>(null) { appContext.filesDir }
        if (contextFilesDir != null) {
            safeBestEffort { AppActivityLogger.bindFilesDir(contextFilesDir) }
        }
        val activityLogDir = contextFilesDir?.let(AppActivityLogger::resolveLogDir)
            ?: AppActivityLogger.currentLogDir()

        safeBestEffort { BlePacketLogger.flushToDiskNow() }
        safeBestEffort { CarHardwareSnoopLogger.flushToDiskNow() }
        safeBestEffort { AppActivityLogger.flushPending() }

        val combinedLiterals = if (mode == DiagnosticExportMode.SANITIZED) {
            LinkedHashSet<String>().apply {
                addAll(extraSensitiveLiterals)
                addAll(collectSensitiveLiteralsFromAppState())
            }
        } else {
            emptyList()
        }

        val settings = RadarAppState.settings.value
        val activeVehicle = RadarAppState.activeVehicleProfile.value
        val driverMode = RadarAppState.driverMode.value
        val aaViewportSnapshot = RadarAppState.aaViewportDiagnostics.value
            ?: safeReadOrDefault(null) {
                SettingsStore(appContext).lastSeenAaViewportDiagnosticsFlow.firstOrNull()
            }

        val settingsSnapshotJson = buildSettingsSnapshotJson(
            settings = settings,
            activeVehicleProfile = activeVehicle,
            driverMode = driverMode,
            mode = mode,
            aaViewportSnapshot = aaViewportSnapshot
        )
        val appActivityLogText = assembleAppActivityLogFromDiskAndMemory(
            logDir = activityLogDir,
            inMemoryEntries = RadarAppState.snapshotDiagnosticActivityLog(),
            mode = mode,
            extraSensitiveLiterals = combinedLiterals
        )
        val bleLogText = safeReadOrDefault("No BLE packets captured.") {
            BlePacketLogger.exportTextReport(appContext)
        }.ifBlank { "No BLE packets captured." }
        val bleCurrentSessionLogText = safeReadOrDefault("No current-session BLE packets captured.") {
            BlePacketLogger.exportCurrentSessionTextReport(appContext)
        }.ifBlank { "No current-session BLE packets captured." }
        val osmCameraSyncLogText = safeReadOrDefault("No OSM camera sync log entries recorded.") {
            OsmCameraSyncLogger.readLogContent(appContext)
        }.ifBlank { "No OSM camera sync log entries recorded." }
        val crashRingReportText = safeReadOrDefault("No crashes or boundary exceptions recorded.") {
            CrashRingBuffer.formatCrashLogReport()
        }.ifBlank { "No crashes or boundary exceptions recorded." }

        val hasCarHardwareData = safeReadOrDefault(false) {
            CarHardwareSnoopLogger.hasPersistedData(appContext)
        }
        val carHardwareWriter: ((OutputStream) -> Unit)? = if (hasCarHardwareData) {
            { streamOut ->
                CarHardwareSnoopLogger.streamToOutputStream(
                    context = appContext,
                    output = streamOut,
                    includeExportHeader = true,
                    nowMs = nowMs
                )
            }
        } else {
            null
        }

        writeBundleZip(
            output = output,
            mode = mode,
            manifestJson = "",
            systemSnapshotText = systemSnapshotText,
            settingsSnapshotJson = settingsSnapshotJson,
            appActivityLogText = appActivityLogText,
            bleLogText = bleLogText,
            osmCameraSyncLogText = osmCameraSyncLogText,
            crashRingReportText = crashRingReportText,
            carHardwareStreamWriter = carHardwareWriter,
            extraSensitiveLiterals = combinedLiterals,
            nowMs = nowMs,
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            bleCurrentSessionLogText = bleCurrentSessionLogText
        )
    }

    /**
     * Collects known user-private literals from [RadarAppState] for [DiagnosticExportMode.SANITIZED]
     * scrubbing (active/pending/recent/favorite destinations, garage mute zone names, live street/city,
     * custom vehicle display names, and connected/paired BT device names & addresses).
     */
    internal fun collectSensitiveLiteralsFromAppState(): List<String> {
        val collected = LinkedHashSet<String>()
        fun addIfUseful(value: String?) {
            val trimmed = value?.trim().orEmpty()
            if (trimmed.length >= MIN_SENSITIVE_LITERAL_LENGTH) {
                collected.add(trimmed)
            }
        }

        safeBestEffort {
            RadarAppState.activeDestination.value?.let { dest ->
                addIfUseful(dest.name)
                addIfUseful(dest.address)
            }
            RadarAppState.routeOverviewPendingDestination.value?.let { dest ->
                addIfUseful(dest.name)
                addIfUseful(dest.address)
            }
            RadarAppState.favoriteDestinations.value.forEach { fav ->
                addIfUseful(fav.label)
                addIfUseful(fav.destination.name)
                addIfUseful(fav.destination.address)
                addIfUseful(fav.cleanPinZoneStreetOverride)
            }
            RadarAppState.recentDestinations.value.forEach { recent ->
                addIfUseful(recent.name)
                addIfUseful(recent.address)
            }
            RadarAppState.gpsLossZones.value.forEach { zone ->
                addIfUseful(zone.label)
            }
            addIfUseful(RadarAppState.currentRoadName.value)
            RadarAppState.freeDriveLocationInfo.value.let { locInfo ->
                addIfUseful(locInfo.streetName)
                addIfUseful(locInfo.city)
            }
            val profiles = buildList {
                add(RadarAppState.activeVehicleProfile.value)
                addAll(RadarAppState.vehicleProfiles.value.values)
            }
            profiles.forEach { profile ->
                if (profile.hasCustomName || !profile.isBuiltInPreset) {
                    addIfUseful(profile.displayName)
                }
                addIfUseful(profile.bluetoothName)
                addIfUseful(profile.bluetoothAddress)
                addIfUseful(profile.associatedDetectorAddress)
            }
            when (val conn = RadarAppState.unidenConnectionState.value) {
                is UnidenConnectionState.Connected -> {
                    addIfUseful(conn.deviceName)
                    addIfUseful(conn.deviceAddress)
                }
                is UnidenConnectionState.Connecting -> {
                    addIfUseful(conn.deviceName)
                }
                else -> Unit
            }
            RadarAppState.pairedDevices.value.forEach { dev ->
                addIfUseful(dev.name)
                addIfUseful(dev.address)
            }
            addIfUseful(RadarAppState.settings.value.preferredR8Address)
        }
        return collected.toList()
    }

    private inline fun safeBestEffort(block: () -> Unit) {
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort diagnostic collection; never abort export on secondary failure.
        }
    }

    private inline fun <T> safeReadOrDefault(defaultValue: T, block: () -> T): T {
        return try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            defaultValue
        }
    }

    private fun jsonString(raw: String): String = buildString(raw.length + 2) {
        append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        append(ch)
                    }
                }
            }
        }
        append('"')
    }

    /**
     * Fast non-closing [FilterOutputStream] wrapper so streaming writers (like
     * `CarHardwareSnoopLogger.streamToOutputStream` or `ZipOutputStream`) never close a
     * caller-owned or parent `ZipOutputStream`.
     */
    private class NonClosingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: Int) {
            out.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
        }

        override fun close() {
            out.flush()
        }
    }

    /**
     * Line-by-line UTF-8 streaming scrubber that processes arbitrary multi-megabyte log streams
     * with O(single-line) heap allocation and never closes [target].
     */
    private class LineScrubbingOutputStream(
        private val target: OutputStream,
        private val mode: DiagnosticExportMode,
        private val preparedLiterals: List<String>
    ) : OutputStream() {

        private val lineBuffer = ByteArrayOutputStream(512)
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            if (b == '\n'.code) {
                flushBufferedLine(appendNewline = true)
            } else {
                lineBuffer.write(b)
                if (lineBuffer.size() >= MAX_STREAM_LINE_BYTES) {
                    flushBufferedLine(appendNewline = false)
                }
            }
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            var cursor = off
            val end = off + len
            while (cursor < end) {
                var nlIndex = -1
                for (i in cursor until end) {
                    if (b[i] == '\n'.code.toByte()) {
                        nlIndex = i
                        break
                    }
                }
                if (nlIndex >= 0) {
                    val chunkLen = nlIndex - cursor
                    if (chunkLen > 0) {
                        lineBuffer.write(b, cursor, chunkLen)
                    }
                    flushBufferedLine(appendNewline = true)
                    cursor = nlIndex + 1
                } else {
                    val remaining = end - cursor
                    lineBuffer.write(b, cursor, remaining)
                    if (lineBuffer.size() >= MAX_STREAM_LINE_BYTES) {
                        flushBufferedLine(appendNewline = false)
                    }
                    cursor = end
                }
            }
        }

        fun finish() {
            if (lineBuffer.size() > 0) {
                flushBufferedLine(appendNewline = false)
            }
            target.flush()
        }

        override fun flush() {
            target.flush()
        }

        override fun close() {
            finish()
        }

        private fun flushBufferedLine(appendNewline: Boolean) {
            val rawBytes = lineBuffer.toByteArray()
            lineBuffer.reset()
            var effectiveLen = rawBytes.size
            if (appendNewline && effectiveLen > 0 && rawBytes[effectiveLen - 1] == '\r'.code.toByte()) {
                effectiveLen--
            }
            val lineText = if (effectiveLen > 0) {
                String(rawBytes, 0, effectiveLen, Charsets.UTF_8)
            } else {
                ""
            }
            val scrubbed = if (lineText.isNotEmpty()) {
                scrubWithPreparedLiterals(lineText, mode, preparedLiterals)
            } else {
                ""
            }
            if (scrubbed.isNotEmpty()) {
                val outBytes = scrubbed.toByteArray(Charsets.UTF_8)
                target.write(outBytes)
                bytesWritten += outBytes.size.toLong()
            }
            if (appendNewline) {
                target.write('\n'.code)
                bytesWritten += 1L
            }
        }
    }
}
