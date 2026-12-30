package com.example.service

import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.GpsLossMuteZoneEntity
import com.example.db.ImportedTrafficCameraEntity
import com.example.db.LearnedRoadControlEntity
import com.example.db.PerformanceRunEntity
import com.example.db.RejectedSuggestionEntity
import com.example.db.RouteBreadcrumbEntity
import com.example.db.TrafficCameraEntity
import com.example.state.AaVehicleDisplayConfig
import com.example.state.AlertEncounter
import com.example.state.PerformanceRunRecord
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileJsonCodec
import java.io.Reader
import java.io.StringReader
import java.io.StringWriter
import java.io.Writer
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Typed key-value preference entry supporting lossless round-trip serialization across
 * Jetpack DataStore `Preferences` and Android `SharedPreferences`.
 */
data class TypedPrefEntry(
    val key: String,
    val type: String,
    val stringValue: String = "",
    val stringSetValue: List<String> = emptyList()
)

/**
 * Root `manifest.json` metadata stored inside a RadarHUD Master Backup `.zip` archive.
 * Explicitly supports cross-package restores (`sourceApplicationId != targetApplicationId`).
 */
data class MasterBackupManifest(
    val schemaId: String = MasterBackupCodec.SCHEMA_ID,
    val schemaVersion: Int = MasterBackupCodec.SCHEMA_VERSION,
    val exportedAtMs: Long,
    val sourceApplicationId: String,
    val versionCode: Int,
    val versionName: String,
    val includesApiKeys: Boolean,
    val countsSummary: Map<String, Int> = emptyMap()
)

/**
 * Complete lossless snapshot of all 9 Room v7 tables in `RadarAlertDatabase`.
 */
data class RoomV7BackupSnapshot(
    val alertHistory: List<AlertHistoryEntity> = emptyList(),
    val autoMuteZones: List<AutoMuteZoneEntity> = emptyList(),
    val rejectedSuggestions: List<RejectedSuggestionEntity> = emptyList(),
    val routeBreadcrumbs: List<RouteBreadcrumbEntity> = emptyList(),
    val trafficCameras: List<TrafficCameraEntity> = emptyList(),
    val gpsLossMuteZones: List<GpsLossMuteZoneEntity> = emptyList(),
    val performanceRuns: List<PerformanceRunEntity> = emptyList(),
    val learnedRoadControls: List<LearnedRoadControlEntity> = emptyList(),
    val importedTrafficCameras: List<ImportedTrafficCameraEntity> = emptyList()
)

/**
 * 100% pure-JVM codec and path/manifest validator for RadarHUD Master Backup `.zip` archives.
 * Contains zero `android.*` and zero `org.json.*` imports so unit tests execute on bare JVM.
 */
object MasterBackupCodec {

    const val SCHEMA_ID: String = "radarhud_master_backup_v1"
    const val SCHEMA_VERSION: Int = 1

    const val ENTRY_MANIFEST: String = "manifest.json"
    const val ENTRY_DATASTORES: String = "datastores.json"
    const val ENTRY_SHARED_PREFS: String = "shared_prefs.json"
    const val ENTRY_ROOM_V7_FULL: String = "room_v7_full.json"
    const val ENTRY_VAULT_MIGRATION: String = "vault_migration.json"
    const val FILES_DIR_PREFIX: String = "files_dir/"

    const val TYPE_BOOLEAN: String = "boolean"
    const val TYPE_INT: String = "int"
    const val TYPE_LONG: String = "long"
    const val TYPE_FLOAT: String = "float"
    const val TYPE_DOUBLE: String = "double"
    const val TYPE_STRING: String = "string"
    const val TYPE_STRING_SET: String = "string_set"

    const val COUNT_VEHICLES: String = "vehicles"
    const val COUNT_TRAFFIC_CAMERAS: String = "trafficCameras"
    const val COUNT_OSM_ROAD_CONTROL_NODES: String = "osmRoadControlNodes"
    const val COUNT_LEARNED_ROAD_CONTROLS: String = "learnedRoadControls"
    const val COUNT_ALERT_HISTORY: String = "alertHistory"
    const val COUNT_LOCKOUT_ZONES: String = "lockoutZones"
    const val COUNT_GPS_LOSS_ZONES: String = "gpsLossZones"
    const val COUNT_BREADCRUMBS: String = "breadcrumbs"
    const val COUNT_PERFORMANCE_RUNS: String = "performanceRuns"
    const val COUNT_SAVED_TRIPS: String = "savedTrips"
    const val COUNT_FAVORITES: String = "favorites"
    const val COUNT_CUSTOM_THEMES: String = "customThemes"

    const val PREF_KEY_VEHICLE_PROFILES_JSON: String = "vehicle_profiles_json"
    const val PREF_KEY_LAST_SEEN_AA_VIEWPORT_JSON: String = "last_seen_aa_viewport_json"
    const val DEFAULT_AA_CAR_VERTICAL_ANCHOR_PCT: Int =
        AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT
    const val MIN_AA_CAR_VERTICAL_ANCHOR_PCT: Int =
        AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT
    const val MAX_AA_CAR_VERTICAL_ANCHOR_PCT: Int =
        AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT

    private const val FIELD_AA_CAR_VERTICAL_ANCHOR_PCT: String = "aaCarVerticalAnchorPct"
    private const val FIELD_LEGACY_CAR_VERTICAL_ANCHOR_PCT: String = "carVerticalAnchorPct"
    private const val FIELD_NESTED_AA_DISPLAY_CONFIG: String = "aaDisplayConfig"
    private const val FIELD_ACTIVE_DISPLAY_CONFIG: String = "activeDisplayConfig"
    private const val FIELD_VEHICLES: String = "vehicles"

    private const val UNIX_FILE_TYPE_MASK: Int = 0xF000
    private const val UNIX_SYMLINK_MODE: Int = 0xA000
    private val PROTECTED_RADAR_BANDS: Set<String> = setOf("KA", "LASER", "POP")

    /**
     * Validates a relative `.zip` entry path, rejecting blank strings, control/NUL characters,
     * leading or trailing `/`, backslashes `\`, drive colons `:`, `.` segments, and any `..` traversal.
     */
    fun sanitizeArchiveSubpath(entryName: String): String? {
        if (entryName.isBlank()) return null
        if (entryName.startsWith("/") || entryName.endsWith("/")) return null
        if (entryName.contains('\\') || entryName.contains(':')) return null
        if (entryName.any { it.code < 32 || it == '\u007F' }) return null
        if (entryName.contains("..")) return null
        val segments = entryName.split('/')
        if (segments.isEmpty()) return null
        for (segment in segments) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                return null
            }
        }
        return segments.joinToString("/")
    }

    /**
     * Checks whether ZIP Central Directory `externalFileAttributes` indicates a UNIX symlink (`S_IFLNK`).
     */
    fun isUnixSymlinkExternalAttr(externalFileAttributes: Int): Boolean {
        val unixMode = (externalFileAttributes ushr 16) and UNIX_FILE_TYPE_MASK
        return unixMode == UNIX_SYMLINK_MODE
    }

    /**
     * Allowlist validator for relative paths under `files_dir/<relPath>`, permitting only:
     * - Root `.json` sidecar files (excluding `.tmp` and `radarhud_crash_ring_buffer.json`)
     * - `themes/<subpath>`
     * - `telemetry_logs/<subpath>`
     * - `camera_logs/osm_camera_sync.log`
     */
    fun isAllowedFilesDirRelativePath(relPath: String): Boolean {
        val clean = sanitizeArchiveSubpath(relPath) ?: return false
        if (clean.endsWith(".tmp", ignoreCase = true)) return false
        if (clean.equals("radarhud_crash_ring_buffer.json", ignoreCase = true)) return false
        if (clean.startsWith("vault/") || clean.equals("vault", ignoreCase = true)) return false
        if (clean.startsWith("datastore/") || clean.equals("datastore", ignoreCase = true)) return false
        return when {
            !clean.contains('/') -> clean.endsWith(".json", ignoreCase = true)
            clean.startsWith("themes/") -> clean.length > "themes/".length
            clean.startsWith("telemetry_logs/") -> clean.length > "telemetry_logs/".length
            clean == "camera_logs/osm_camera_sync.log" -> true
            else -> false
        }
    }

    /**
     * Returns `true` if [zone] is an invalid `KA`, `LASER`, or `POP` `RADAR` auto-mute lockout row
     * that must never be restored into `auto_mute_zones`.
     */
    fun isProtectedRadarLockoutZone(zone: AutoMuteZoneEntity): Boolean {
        val isRadarSource = zone.source.trim().equals(AlertSource.RADAR.name, ignoreCase = true) ||
            zone.source.isBlank()
        if (!isRadarSource) return false
        val bandUpper = zone.radarBand?.trim()?.uppercase(Locale.US) ?: return false
        return bandUpper in PROTECTED_RADAR_BANDS
    }

    fun sanitizeAutoMuteZonesForRestore(zones: List<AutoMuteZoneEntity>): List<AutoMuteZoneEntity> =
        zones.filterNot(::isProtectedRadarLockoutZone)

    // -------------------------------------------------------------------------
    // Typed Preferences Conversion & Pure-JVM JSON Serialization
    // -------------------------------------------------------------------------

    fun encodeFloatToString(value: Float): String {
        val decimal = value.toString()
        val parsed = decimal.toFloatOrNull()
        return if (parsed != null && parsed.toBits() == value.toBits()) {
            decimal
        } else {
            "bits:${value.toBits()}"
        }
    }

    fun decodeFloatFromString(raw: String, fallbackBits: Int? = null): Float {
        if (fallbackBits != null) {
            return Float.fromBits(fallbackBits)
        }
        val trimmed = raw.trim()
        if (trimmed.startsWith("bits:")) {
            val bits = trimmed.removePrefix("bits:").trim().toIntOrNull()
                ?: throw IllegalArgumentException("Invalid float bits value: '$raw'")
            return Float.fromBits(bits)
        }
        val parsed = trimmed.toFloatOrNull()
        if (parsed != null) return parsed
        val rawBits = trimmed.toIntOrNull()
        if (rawBits != null) return Float.fromBits(rawBits)
        throw IllegalArgumentException("Invalid float preference value: '$raw'")
    }

    fun encodeDoubleToString(value: Double): String {
        val decimal = value.toString()
        val parsed = decimal.toDoubleOrNull()
        return if (parsed != null && parsed.toBits() == value.toBits()) {
            decimal
        } else {
            "bits:${value.toBits()}"
        }
    }

    fun decodeDoubleFromString(raw: String, fallbackBits: Long? = null): Double {
        if (fallbackBits != null) {
            return Double.fromBits(fallbackBits)
        }
        val trimmed = raw.trim()
        if (trimmed.startsWith("bits:")) {
            val bits = trimmed.removePrefix("bits:").trim().toLongOrNull()
                ?: throw IllegalArgumentException("Invalid double bits value: '$raw'")
            return Double.fromBits(bits)
        }
        val parsed = trimmed.toDoubleOrNull()
        if (parsed != null) return parsed
        val rawBits = trimmed.toLongOrNull()
        if (rawBits != null) return Double.fromBits(rawBits)
        throw IllegalArgumentException("Invalid double preference value: '$raw'")
    }

    fun toTypedPrefEntry(key: String, value: Any?): TypedPrefEntry? {
        if (key.isEmpty() || value == null) return null
        return when (value) {
            is Boolean -> TypedPrefEntry(key = key, type = TYPE_BOOLEAN, stringValue = value.toString())
            is Int -> TypedPrefEntry(key = key, type = TYPE_INT, stringValue = value.toString())
            is Long -> TypedPrefEntry(key = key, type = TYPE_LONG, stringValue = value.toString())
            is Float -> TypedPrefEntry(key = key, type = TYPE_FLOAT, stringValue = encodeFloatToString(value))
            is Double -> TypedPrefEntry(key = key, type = TYPE_DOUBLE, stringValue = encodeDoubleToString(value))
            is String -> TypedPrefEntry(
                key = key,
                type = TYPE_STRING,
                stringValue = normalizeBackupPreferenceString(key, value)
            )
            is Set<*> -> TypedPrefEntry(
                key = key,
                type = TYPE_STRING_SET,
                stringSetValue = value.mapNotNull { it as? String }
            )
            else -> null
        }
    }

    fun toTypedPrefEntries(rawMap: Map<*, *>): List<TypedPrefEntry> {
        val entries = ArrayList<TypedPrefEntry>(rawMap.size)
        for ((rawKey, rawVal) in rawMap) {
            val keyName = when (rawKey) {
                is String -> rawKey
                null -> continue
                else -> rawKey.toString()
            }
            toTypedPrefEntry(keyName, rawVal)?.let { entries.add(it) }
        }
        entries.sortBy { it.key }
        return entries
    }

    fun toRuntimeValue(entry: TypedPrefEntry): Any {
        return when (entry.type) {
            TYPE_BOOLEAN -> when (entry.stringValue.trim().lowercase(Locale.US)) {
                "true" -> true
                "false" -> false
                else -> throw IllegalArgumentException("Invalid boolean value '${entry.stringValue}' for key '${entry.key}'")
            }
            TYPE_INT -> entry.stringValue.trim().toIntOrNull()
                ?: throw IllegalArgumentException("Invalid int value '${entry.stringValue}' for key '${entry.key}'")
            TYPE_LONG -> entry.stringValue.trim().toLongOrNull()
                ?: throw IllegalArgumentException("Invalid long value '${entry.stringValue}' for key '${entry.key}'")
            TYPE_FLOAT -> decodeFloatFromString(entry.stringValue)
            TYPE_DOUBLE -> decodeDoubleFromString(entry.stringValue)
            TYPE_STRING -> normalizeBackupPreferenceString(entry.key, entry.stringValue)
            TYPE_STRING_SET -> LinkedHashSet(entry.stringSetValue)
            else -> throw IllegalArgumentException("Unsupported preference type '${entry.type}' for key '${entry.key}'")
        }
    }

    fun encodeNamedStoreMap(stores: Map<String, List<TypedPrefEntry>>): String {
        val sw = StringWriter()
        writeNamedStoreMap(sw, stores)
        return sw.toString()
    }

    fun writeNamedStoreMap(writer: Writer, stores: Map<String, List<TypedPrefEntry>>) {
        writer.write("{\"stores\":{")
        var firstStore = true
        for ((storeName, entries) in stores) {
            if (!firstStore) writer.write(",") else firstStore = false
            writeJsonString(writer, storeName)
            writer.write(":[")
            for (i in entries.indices) {
                if (i > 0) writer.write(",")
                val e = entries[i]
                writer.write("{\"key\":")
                writeJsonString(writer, e.key)
                writer.write(",\"type\":")
                writeJsonString(writer, e.type)
                if (e.type == TYPE_STRING_SET) {
                    writer.write(",\"stringSetValue\":[")
                    for (j in e.stringSetValue.indices) {
                        if (j > 0) writer.write(",")
                        writeJsonString(writer, e.stringSetValue[j])
                    }
                    writer.write("]")
                } else {
                    val serializedStringValue = if (e.type == TYPE_STRING) {
                        normalizeBackupPreferenceString(e.key, e.stringValue)
                    } else {
                        e.stringValue
                    }
                    writer.write(",\"stringValue\":")
                    writeJsonString(writer, serializedStringValue)
                    if (e.type == TYPE_FLOAT) {
                        runCatching { decodeFloatFromString(e.stringValue).toBits() }.getOrNull()?.let { bits ->
                            writer.write(",\"floatBits\":")
                            writer.write(bits.toString())
                        }
                    } else if (e.type == TYPE_DOUBLE) {
                        runCatching { decodeDoubleFromString(e.stringValue).toBits() }.getOrNull()?.let { bits ->
                            writer.write(",\"doubleBits\":")
                            writer.write(bits.toString())
                        }
                    }
                }
                writer.write("}")
            }
            writer.write("]")
        }
        writer.write("}}")
        writer.flush()
    }

    fun decodeNamedStoreMap(rawJson: String): Map<String, List<TypedPrefEntry>> {
        require(rawJson.isNotBlank()) { "Named store JSON cannot be blank." }
        return readNamedStoreMap(StringReader(rawJson))
    }

    fun readNamedStoreMap(reader: Reader): Map<String, List<TypedPrefEntry>> {
        val jr = JsonTokenReader(reader)
        val result = LinkedHashMap<String, List<TypedPrefEntry>>()
        var sawStoresWrapper = false
        jr.forEachObjectField { topField ->
            if (topField == "stores") {
                sawStoresWrapper = true
                jr.forEachObjectField { storeName ->
                    result[storeName] = readTypedPrefEntryArray(jr)
                }
            } else {
                // Also support direct top-level `{ "store_name": [ ... ] }` maps if no "stores" wrapper
                if (!sawStoresWrapper && jr.peekNextNonWhitespaceChar() == '[') {
                    result[topField] = readTypedPrefEntryArray(jr)
                } else {
                    jr.skipValue()
                }
            }
        }
        jr.ensureFullyConsumed()
        return result
    }

    private fun readTypedPrefEntryArray(jr: JsonTokenReader): List<TypedPrefEntry> {
        val list = ArrayList<TypedPrefEntry>()
        jr.forEachArrayElement {
            var key: String? = null
            var type: String? = null
            var stringValue = ""
            var hasStringValue = false
            var floatBits: Int? = null
            var doubleBits: Long? = null
            val stringSet = ArrayList<String>()
            jr.forEachObjectField { field ->
                when (field) {
                    "key" -> key = jr.readString()
                    "type" -> type = jr.readString()
                    "stringValue" -> {
                        stringValue = jr.readNullableString().orEmpty()
                        hasStringValue = true
                    }
                    "floatBits" -> floatBits = jr.readNullableInt()
                    "doubleBits" -> doubleBits = jr.readNullableLong()
                    "stringSetValue" -> {
                        if (!jr.tryConsumeNull()) {
                            jr.forEachArrayElement {
                                stringSet.add(jr.readString())
                            }
                        }
                    }
                    else -> jr.skipValue()
                }
            }
            val resolvedKey = key ?: throw IllegalArgumentException("TypedPrefEntry missing 'key'")
            val resolvedType = type ?: throw IllegalArgumentException("TypedPrefEntry missing 'type'")
            val resolvedStringValue = when {
                resolvedType == TYPE_FLOAT && floatBits != null -> {
                    val exact = Float.fromBits(floatBits!!)
                    if (hasStringValue && stringValue.toFloatOrNull()?.toBits() == floatBits) {
                        stringValue
                    } else {
                        encodeFloatToString(exact)
                    }
                }
                resolvedType == TYPE_DOUBLE && doubleBits != null -> {
                    val exact = Double.fromBits(doubleBits!!)
                    if (hasStringValue && stringValue.toDoubleOrNull()?.toBits() == doubleBits) {
                        stringValue
                    } else {
                        encodeDoubleToString(exact)
                    }
                }
                resolvedType == TYPE_STRING -> normalizeBackupPreferenceString(resolvedKey, stringValue)
                else -> stringValue
            }
            val entry = TypedPrefEntry(
                key = resolvedKey,
                type = resolvedType,
                stringValue = if (resolvedType == TYPE_STRING_SET) "" else resolvedStringValue,
                stringSetValue = if (resolvedType == TYPE_STRING_SET) stringSet.toList() else emptyList()
            )
            // Validate typed value parses losslessly before accepting
            toRuntimeValue(entry)
            list.add(entry)
        }
        return list
    }

    // -------------------------------------------------------------------------
    // Vehicle Profile & AA Vertical Anchor Pure-JVM Normalization (Default 68)
    // -------------------------------------------------------------------------

    /**
     * Pure-JVM lossless serializer for [VehicleProfile] maps ensuring `aaCarVerticalAnchorPct`
     * is normalized in `50..80` (default `68`).
     */
    fun encodeVehicleProfiles(profiles: Map<String, VehicleProfile>): String =
        normalizeVehicleProfilesJson(VehicleProfileJsonCodec.encode(profiles))

    /**
     * Pure-JVM deserializer for [VehicleProfile] maps ensuring legacy backups without
     * `aaCarVerticalAnchorPct` safely default to `68`.
     */
    fun decodeVehicleProfiles(rawJson: String?): Map<String, VehicleProfile> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return VehicleProfileJsonCodec.decode(normalizeVehicleProfilesJson(rawJson))
    }

    /**
     * Normalizes a `"vehicle_profiles_json"` payload (either a top-level JSON array of vehicle
     * profile objects or a `{ "vehicles": [ ... ] }` envelope) using pure-JVM streaming tokens:
     * - Preserves every existing vehicle field and value token losslessly.
     * - Round-trips `aaCarVerticalAnchorPct` clamped to `50..80`.
     * - Backfills `aaCarVerticalAnchorPct = 68` when missing, `null`, or invalid in legacy backups
     *   (checking legacy `"carVerticalAnchorPct"` and nested `"aaDisplayConfig.carVerticalAnchorPct"`
     *   aliases first).
     * - Returns [rawJson] untouched if [rawJson] is not valid JSON.
     */
    fun normalizeVehicleProfilesJson(rawJson: String): String {
        val trimmed = rawJson.trimStart('\uFEFF').trim()
        if (trimmed.isEmpty()) return rawJson
        if (trimmed[0] != '[' && trimmed[0] != '{') return rawJson
        return try {
            val parsed = parseBackupJsonValue(trimmed)
            val normalized = when (parsed) {
                is BackupJsonValue.Arr -> normalizeVehicleArrayNode(parsed)
                is BackupJsonValue.Obj -> {
                    val vehiclesNode = parsed.fields[FIELD_VEHICLES]
                    if (vehiclesNode is BackupJsonValue.Arr) {
                        val updatedRoot = LinkedHashMap<String, BackupJsonValue>(parsed.fields.size)
                        for ((k, v) in parsed.fields) {
                            updatedRoot[k] = if (k == FIELD_VEHICLES) {
                                normalizeVehicleArrayNode(vehiclesNode)
                            } else {
                                v
                            }
                        }
                        BackupJsonValue.Obj(updatedRoot)
                    } else {
                        return rawJson
                    }
                }
                else -> return rawJson
            }
            stringifyBackupJsonValue(normalized)
        } catch (_: Throwable) {
            rawJson
        }
    }

    /**
     * Normalizes `"last_seen_aa_viewport_json"` so legacy viewport snapshots lacking
     * `activeDisplayConfig.carVerticalAnchorPct` safely default to `68`.
     */
    fun normalizeAaViewportSnapshotJson(rawJson: String): String {
        val trimmed = rawJson.trimStart('\uFEFF').trim()
        if (trimmed.isEmpty() || trimmed[0] != '{') return rawJson
        return try {
            val parsed = parseBackupJsonValue(trimmed) as? BackupJsonValue.Obj ?: return rawJson
            val activeCfg = parsed.fields[FIELD_ACTIVE_DISPLAY_CONFIG] as? BackupJsonValue.Obj
                ?: return rawJson
            val anchorPct = (
                parseLenientAnchorPct(activeCfg.fields[FIELD_LEGACY_CAR_VERTICAL_ANCHOR_PCT])
                    ?: parseLenientAnchorPct(activeCfg.fields[FIELD_AA_CAR_VERTICAL_ANCHOR_PCT])
                    ?: DEFAULT_AA_CAR_VERTICAL_ANCHOR_PCT
                ).coerceIn(MIN_AA_CAR_VERTICAL_ANCHOR_PCT, MAX_AA_CAR_VERTICAL_ANCHOR_PCT)
            val updatedCfgFields = LinkedHashMap<String, BackupJsonValue>(activeCfg.fields.size + 1)
            updatedCfgFields.putAll(activeCfg.fields)
            updatedCfgFields[FIELD_LEGACY_CAR_VERTICAL_ANCHOR_PCT] =
                BackupJsonValue.Num(anchorPct.toString())
            val updatedRootFields = LinkedHashMap<String, BackupJsonValue>(parsed.fields.size)
            for ((k, v) in parsed.fields) {
                updatedRootFields[k] = if (k == FIELD_ACTIVE_DISPLAY_CONFIG) {
                    BackupJsonValue.Obj(updatedCfgFields)
                } else {
                    v
                }
            }
            stringifyBackupJsonValue(BackupJsonValue.Obj(updatedRootFields))
        } catch (_: Throwable) {
            rawJson
        }
    }

    private fun normalizeBackupPreferenceString(key: String, rawValue: String): String =
        when (key) {
            PREF_KEY_VEHICLE_PROFILES_JSON -> normalizeVehicleProfilesJson(rawValue)
            PREF_KEY_LAST_SEEN_AA_VIEWPORT_JSON -> normalizeAaViewportSnapshotJson(rawValue)
            else -> rawValue
        }

    private fun normalizeVehicleArrayNode(arr: BackupJsonValue.Arr): BackupJsonValue.Arr {
        if (arr.items.isEmpty()) return arr
        val out = ArrayList<BackupJsonValue>(arr.items.size)
        for (item in arr.items) {
            out.add(
                if (item is BackupJsonValue.Obj) {
                    normalizeVehicleProfileObjectNode(item)
                } else {
                    item
                }
            )
        }
        return BackupJsonValue.Arr(out)
    }

    private fun normalizeVehicleProfileObjectNode(obj: BackupJsonValue.Obj): BackupJsonValue.Obj {
        val nestedAa = obj.fields[FIELD_NESTED_AA_DISPLAY_CONFIG] as? BackupJsonValue.Obj
        val resolvedAnchorPct = (
            parseLenientAnchorPct(obj.fields[FIELD_AA_CAR_VERTICAL_ANCHOR_PCT])
                ?: parseLenientAnchorPct(obj.fields[FIELD_LEGACY_CAR_VERTICAL_ANCHOR_PCT])
                ?: nestedAa?.let { parseLenientAnchorPct(it.fields[FIELD_LEGACY_CAR_VERTICAL_ANCHOR_PCT]) }
                ?: nestedAa?.let { parseLenientAnchorPct(it.fields[FIELD_AA_CAR_VERTICAL_ANCHOR_PCT]) }
                ?: DEFAULT_AA_CAR_VERTICAL_ANCHOR_PCT
            ).coerceIn(MIN_AA_CAR_VERTICAL_ANCHOR_PCT, MAX_AA_CAR_VERTICAL_ANCHOR_PCT)

        val updated = LinkedHashMap<String, BackupJsonValue>(obj.fields.size + 1)
        updated.putAll(obj.fields)
        updated[FIELD_AA_CAR_VERTICAL_ANCHOR_PCT] = BackupJsonValue.Num(resolvedAnchorPct.toString())
        return BackupJsonValue.Obj(updated)
    }

    private fun parseLenientAnchorPct(node: BackupJsonValue?): Int? = when (node) {
        null, BackupJsonValue.Null -> null
        is BackupJsonValue.Num -> node.rawToken.toIntOrNull()
            ?: node.rawToken.toDoubleOrNull()?.takeIf { it.isFinite() }?.roundToInt()
        is BackupJsonValue.Str -> {
            val s = node.value.trim()
            s.toIntOrNull()
                ?: s.toDoubleOrNull()?.takeIf { it.isFinite() }?.roundToInt()
        }
        is BackupJsonValue.Bool, is BackupJsonValue.Arr, is BackupJsonValue.Obj -> null
    }

    private sealed interface BackupJsonValue {
        data class Obj(val fields: LinkedHashMap<String, BackupJsonValue>) : BackupJsonValue
        data class Arr(val items: List<BackupJsonValue>) : BackupJsonValue
        data class Str(val value: String) : BackupJsonValue
        data class Num(val rawToken: String) : BackupJsonValue
        data class Bool(val value: Boolean) : BackupJsonValue
        data object Null : BackupJsonValue
    }

    private fun parseBackupJsonValue(rawJson: String): BackupJsonValue {
        val jr = JsonTokenReader(StringReader(rawJson))
        val root = readBackupJsonNode(jr, depth = 0)
        jr.ensureFullyConsumed()
        return root
    }

    private fun readBackupJsonNode(jr: JsonTokenReader, depth: Int): BackupJsonValue {
        require(depth <= 64) { "JSON nesting depth exceeded" }
        return when (val ch = jr.peekNextNonWhitespaceChar()) {
            '{' -> {
                val map = LinkedHashMap<String, BackupJsonValue>()
                jr.forEachObjectField { key ->
                    map[key] = readBackupJsonNode(jr, depth + 1)
                }
                BackupJsonValue.Obj(map)
            }
            '[' -> {
                val list = ArrayList<BackupJsonValue>()
                jr.forEachArrayElement {
                    list.add(readBackupJsonNode(jr, depth + 1))
                }
                BackupJsonValue.Arr(list)
            }
            '"' -> BackupJsonValue.Str(jr.readString())
            't', 'f' -> BackupJsonValue.Bool(jr.readBoolean())
            'n' -> {
                if (!jr.tryConsumeNull()) {
                    throw IllegalArgumentException("Malformed null literal")
                }
                BackupJsonValue.Null
            }
            '-', in '0'..'9' -> {
                val token = jr.readNumberToken()
                val asDouble = token.toDoubleOrNull()
                if (asDouble == null || !asDouble.isFinite() || token.startsWith("+")) {
                    throw IllegalArgumentException("Malformed JSON number '$token'")
                }
                BackupJsonValue.Num(token)
            }
            else -> throw IllegalArgumentException("Unexpected JSON token '${ch ?: "EOF"}'")
        }
    }

    private fun stringifyBackupJsonValue(root: BackupJsonValue): String {
        val sw = StringWriter()
        writeBackupJsonNode(sw, root)
        return sw.toString()
    }

    private fun writeBackupJsonNode(writer: Writer, node: BackupJsonValue) {
        when (node) {
            is BackupJsonValue.Obj -> {
                writer.write("{")
                var first = true
                for ((k, v) in node.fields) {
                    if (!first) writer.write(",") else first = false
                    writeJsonString(writer, k)
                    writer.write(":")
                    writeBackupJsonNode(writer, v)
                }
                writer.write("}")
            }
            is BackupJsonValue.Arr -> {
                writer.write("[")
                for (i in node.items.indices) {
                    if (i > 0) writer.write(",")
                    writeBackupJsonNode(writer, node.items[i])
                }
                writer.write("]")
            }
            is BackupJsonValue.Str -> writeJsonString(writer, node.value)
            is BackupJsonValue.Num -> writer.write(node.rawToken)
            is BackupJsonValue.Bool -> writer.write(if (node.value) "true" else "false")
            BackupJsonValue.Null -> writer.write("null")
        }
    }

    // -------------------------------------------------------------------------
    // Manifest Encode / Decode / Cross-Package Validation
    // -------------------------------------------------------------------------

    fun encodeManifest(manifest: MasterBackupManifest): String {
        val sw = StringWriter()
        writeManifest(sw, manifest)
        return sw.toString()
    }

    fun writeManifest(writer: Writer, manifest: MasterBackupManifest) {
        writer.write("{\"schemaId\":")
        writeJsonString(writer, manifest.schemaId)
        writer.write(",\"schemaVersion\":")
        writer.write(manifest.schemaVersion.toString())
        writer.write(",\"exportedAtMs\":")
        writer.write(manifest.exportedAtMs.toString())
        writer.write(",\"sourceApplicationId\":")
        writeJsonString(writer, manifest.sourceApplicationId)
        writer.write(",\"versionCode\":")
        writer.write(manifest.versionCode.toString())
        writer.write(",\"versionName\":")
        writeJsonString(writer, manifest.versionName)
        writer.write(",\"includesApiKeys\":")
        writer.write(manifest.includesApiKeys.toString())
        writer.write(",\"countsSummary\":{")
        var first = true
        for ((k, v) in manifest.countsSummary) {
            if (!first) writer.write(",") else first = false
            writeJsonString(writer, k)
            writer.write(":")
            writer.write(v.toString())
        }
        writer.write("}}")
        writer.flush()
    }

    fun decodeManifest(rawJson: String): MasterBackupManifest {
        require(rawJson.isNotBlank()) { "Manifest JSON cannot be blank." }
        return readManifest(StringReader(rawJson))
    }

    fun readManifest(reader: Reader): MasterBackupManifest {
        val jr = JsonTokenReader(reader)
        var schemaId: String? = null
        var schemaVersion: Int? = null
        var exportedAtMs = 0L
        var sourceApplicationId = ""
        var versionCode = 0
        var versionName = ""
        var includesApiKeys = false
        val counts = LinkedHashMap<String, Int>()

        jr.forEachObjectField { field ->
            when (field) {
                "schemaId" -> schemaId = jr.readString()
                "schemaVersion" -> schemaVersion = jr.readInt()
                "exportedAtMs" -> exportedAtMs = jr.readLong()
                "sourceApplicationId" -> sourceApplicationId = jr.readNullableString().orEmpty()
                "versionCode" -> versionCode = jr.readInt()
                "versionName" -> versionName = jr.readNullableString().orEmpty()
                "includesApiKeys" -> includesApiKeys = jr.readBoolean()
                "countsSummary" -> {
                    if (!jr.tryConsumeNull()) {
                        jr.forEachObjectField { countKey ->
                            counts[countKey] = jr.readInt()
                        }
                    }
                }
                else -> jr.skipValue()
            }
        }
        jr.ensureFullyConsumed()

        val resolvedSchemaId = schemaId
            ?: throw IllegalArgumentException("Backup manifest is missing 'schemaId'.")
        val resolvedVersion = schemaVersion
            ?: throw IllegalArgumentException("Backup manifest is missing 'schemaVersion'.")

        return MasterBackupManifest(
            schemaId = resolvedSchemaId,
            schemaVersion = resolvedVersion,
            exportedAtMs = exportedAtMs,
            sourceApplicationId = sourceApplicationId,
            versionCode = versionCode,
            versionName = versionName,
            includesApiKeys = includesApiKeys,
            countsSummary = counts
        )
    }

    /**
     * Validates [manifest] for restore. Strictly requires `schemaId == SCHEMA_ID` and a supported
     * `schemaVersion`, while explicitly permitting cross-package restores where
     * `manifest.sourceApplicationId != targetApplicationId` (e.g. `v8k2m` -> `v8k2n`).
     */
    fun validateManifestForRestore(
        manifest: MasterBackupManifest,
        @Suppress("UNUSED_PARAMETER") targetApplicationId: String? = null
    ): MasterBackupManifest {
        require(manifest.schemaId == SCHEMA_ID) {
            "Unsupported backup schemaId '${manifest.schemaId}' (expected '$SCHEMA_ID')."
        }
        require(manifest.schemaVersion in 1..SCHEMA_VERSION) {
            "Unsupported backup schemaVersion ${manifest.schemaVersion} (expected 1..$SCHEMA_VERSION)."
        }
        return manifest
    }

    // -------------------------------------------------------------------------
    // Room v7 Full 9-Table Lossless Streaming JSON Codec
    // -------------------------------------------------------------------------

    fun encodeRoomSnapshot(snapshot: RoomV7BackupSnapshot): String {
        val sw = StringWriter()
        writeRoomSnapshot(sw, snapshot)
        return sw.toString()
    }

    fun decodeRoomSnapshot(rawJson: String): RoomV7BackupSnapshot {
        require(rawJson.isNotBlank()) { "Room v7 JSON cannot be blank." }
        return readRoomSnapshot(StringReader(rawJson))
    }

    fun writeRoomSnapshot(writer: Writer, snapshot: RoomV7BackupSnapshot) {
        writer.write("{\"roomSchemaVersion\":7")

        writer.write(",\"alert_history\":[")
        for (i in snapshot.alertHistory.indices) {
            if (i > 0) writer.write(",")
            writeAlertHistoryEntity(writer, snapshot.alertHistory[i])
        }
        writer.write("]")

        writer.write(",\"auto_mute_zones\":[")
        for (i in snapshot.autoMuteZones.indices) {
            if (i > 0) writer.write(",")
            writeAutoMuteZoneEntity(writer, snapshot.autoMuteZones[i])
        }
        writer.write("]")

        writer.write(",\"rejected_suggestions\":[")
        for (i in snapshot.rejectedSuggestions.indices) {
            if (i > 0) writer.write(",")
            writeRejectedSuggestionEntity(writer, snapshot.rejectedSuggestions[i])
        }
        writer.write("]")

        writer.write(",\"route_breadcrumbs\":[")
        for (i in snapshot.routeBreadcrumbs.indices) {
            if (i > 0) writer.write(",")
            writeRouteBreadcrumbEntity(writer, snapshot.routeBreadcrumbs[i])
        }
        writer.write("]")

        writer.write(",\"traffic_cameras\":[")
        for (i in snapshot.trafficCameras.indices) {
            if (i > 0) writer.write(",")
            writeTrafficCameraEntity(writer, snapshot.trafficCameras[i])
        }
        writer.write("]")

        writer.write(",\"gps_loss_mute_zones\":[")
        for (i in snapshot.gpsLossMuteZones.indices) {
            if (i > 0) writer.write(",")
            writeGpsLossMuteZoneEntity(writer, snapshot.gpsLossMuteZones[i])
        }
        writer.write("]")

        writer.write(",\"performance_runs\":[")
        for (i in snapshot.performanceRuns.indices) {
            if (i > 0) writer.write(",")
            writePerformanceRunEntity(writer, snapshot.performanceRuns[i])
        }
        writer.write("]")

        writer.write(",\"learned_road_controls\":[")
        for (i in snapshot.learnedRoadControls.indices) {
            if (i > 0) writer.write(",")
            writeLearnedRoadControlEntity(writer, snapshot.learnedRoadControls[i])
        }
        writer.write("]")

        writer.write(",\"imported_traffic_cameras\":[")
        for (i in snapshot.importedTrafficCameras.indices) {
            if (i > 0) writer.write(",")
            writeImportedTrafficCameraEntity(writer, snapshot.importedTrafficCameras[i])
        }
        writer.write("]}")
        writer.flush()
    }

    fun readRoomSnapshot(reader: Reader): RoomV7BackupSnapshot {
        val jr = JsonTokenReader(reader)
        val alertHistory = ArrayList<AlertHistoryEntity>()
        val autoMuteZones = ArrayList<AutoMuteZoneEntity>()
        val rejectedSuggestions = ArrayList<RejectedSuggestionEntity>()
        val routeBreadcrumbs = ArrayList<RouteBreadcrumbEntity>()
        val trafficCameras = ArrayList<TrafficCameraEntity>()
        val gpsLossMuteZones = ArrayList<GpsLossMuteZoneEntity>()
        val performanceRuns = ArrayList<PerformanceRunEntity>()
        val learnedRoadControls = ArrayList<LearnedRoadControlEntity>()
        val importedTrafficCameras = ArrayList<ImportedTrafficCameraEntity>()

        jr.forEachObjectField { table ->
            when (table) {
                "roomSchemaVersion" -> {
                    val v = jr.readInt()
                    require(v in 1..7) { "Unsupported Room backup schema version: $v" }
                }
                "alert_history" -> jr.forEachArrayElement {
                    alertHistory.add(readAlertHistoryEntity(jr))
                }
                "auto_mute_zones" -> jr.forEachArrayElement {
                    autoMuteZones.add(readAutoMuteZoneEntity(jr))
                }
                "rejected_suggestions" -> jr.forEachArrayElement {
                    rejectedSuggestions.add(readRejectedSuggestionEntity(jr))
                }
                "route_breadcrumbs" -> jr.forEachArrayElement {
                    routeBreadcrumbs.add(readRouteBreadcrumbEntity(jr))
                }
                "traffic_cameras" -> jr.forEachArrayElement {
                    trafficCameras.add(readTrafficCameraEntity(jr))
                }
                "gps_loss_mute_zones" -> jr.forEachArrayElement {
                    gpsLossMuteZones.add(readGpsLossMuteZoneEntity(jr))
                }
                "performance_runs" -> jr.forEachArrayElement {
                    performanceRuns.add(readPerformanceRunEntity(jr))
                }
                "learned_road_controls" -> jr.forEachArrayElement {
                    learnedRoadControls.add(readLearnedRoadControlEntity(jr))
                }
                "imported_traffic_cameras" -> jr.forEachArrayElement {
                    importedTrafficCameras.add(readImportedTrafficCameraEntity(jr))
                }
                else -> jr.skipValue()
            }
        }
        jr.ensureFullyConsumed()

        return RoomV7BackupSnapshot(
            alertHistory = alertHistory,
            autoMuteZones = autoMuteZones,
            rejectedSuggestions = rejectedSuggestions,
            routeBreadcrumbs = routeBreadcrumbs,
            trafficCameras = trafficCameras,
            gpsLossMuteZones = gpsLossMuteZones,
            performanceRuns = performanceRuns,
            learnedRoadControls = learnedRoadControls,
            importedTrafficCameras = importedTrafficCameras
        )
    }

    private fun writeAlertHistoryEntity(w: Writer, e: AlertHistoryEntity) {
        w.write("{\"id\":"); writeJsonString(w, e.id)
        w.write(",\"source\":"); writeJsonString(w, e.source)
        w.write(",\"lat\":"); writeDouble(w, e.lat)
        w.write(",\"lng\":"); writeDouble(w, e.lng)
        w.write(",\"endLat\":"); writeNullableDouble(w, e.endLat)
        w.write(",\"endLng\":"); writeNullableDouble(w, e.endLng)
        w.write(",\"bearingDeg\":"); writeNullableDouble(w, e.bearingDeg)
        w.write(",\"roadName\":"); writeJsonString(w, e.roadName)
        w.write(",\"occurredAtMs\":"); w.write(e.occurredAtMs.toString())
        w.write(",\"startedAtMs\":"); w.write(e.startedAtMs.toString())
        w.write(",\"endedAtMs\":"); w.write(e.endedAtMs.toString())
        w.write(",\"radarBand\":"); writeNullableString(w, e.radarBand)
        w.write(",\"frequencyGhz\":"); writeNullableDouble(w, e.frequencyGhz)
        w.write(",\"initialBars\":"); w.write(e.initialBars.toString())
        w.write(",\"peakBars\":"); w.write(e.peakBars.toString())
        w.write(",\"maxBars\":"); w.write(e.maxBars.toString())
        w.write(",\"peakStrengthTen\":"); w.write(e.peakStrengthTen.toString())
        w.write(",\"excludedWeakSignal\":"); w.write(e.excludedWeakSignal.toString())
        w.write(",\"isBsmFlagged\":"); w.write(e.isBsmFlagged.toString())
        w.write(",\"travelDistanceMeters\":"); writeDouble(w, e.travelDistanceMeters)
        w.write(",\"tripSessionId\":"); writeJsonString(w, e.tripSessionId)
        w.write(",\"telemetryTickCount\":"); w.write(e.telemetryTickCount.toString())
        w.write(",\"isInstantOn\":"); w.write(e.isInstantOn.toString())
        w.write(",\"direction\":"); writeNullableString(w, e.direction)
        w.write(",\"endDirection\":"); writeNullableString(w, e.endDirection)
        w.write(",\"durationMs\":"); w.write(e.durationMs.toString())
        w.write(",\"speedMph\":"); writeDouble(w, e.speedMph)
        w.write(",\"speedLimitMph\":"); writeNullableInt(w, e.speedLimitMph)
        w.write(",\"sabreCorroborated\":"); w.write(e.sabreCorroborated.toString())
        w.write(",\"tagsCsv\":"); writeJsonString(w, e.tagsCsv)
        w.write(",\"aiConfidence\":"); writeNullableDouble(w, e.aiConfidence)
        w.write(",\"aiExplanation\":"); writeNullableString(w, e.aiExplanation)
        w.write(",\"aiTagged\":"); w.write(e.aiTagged.toString())
        w.write(",\"sabreType\":"); writeNullableString(w, e.sabreType)
        w.write(",\"sabreDescription\":"); writeJsonString(w, e.sabreDescription)
        w.write(",\"sabreHitCount\":"); w.write(e.sabreHitCount.toString())
        w.write(",\"sabreConfidenceThumbs\":"); w.write(e.sabreConfidenceThumbs.toString())
        w.write(",\"linkedCameraId\":"); writeNullableString(w, e.linkedCameraId)
        w.write(",\"mrcdConfirmed\":"); w.write(e.mrcdConfirmed.toString())
        w.write("}")
    }

    private fun readAlertHistoryEntity(jr: JsonTokenReader): AlertHistoryEntity {
        var id: String? = null
        var source = AlertSource.RADAR.name
        var lat = 0.0
        var lng = 0.0
        var endLat: Double? = null
        var endLng: Double? = null
        var bearingDeg: Double? = null
        var roadName = ""
        var occurredAtMs = 0L
        var startedAtMs = 0L
        var endedAtMs = 0L
        var radarBand: String? = null
        var frequencyGhz: Double? = null
        var initialBars = 1
        var peakBars = 1
        var maxBars = 8
        var peakStrengthTen: Int? = null
        var excludedWeakSignal = false
        var isBsmFlagged = false
        var travelDistanceMeters = 0.0
        var tripSessionId = ""
        var telemetryTickCount = 1
        var isInstantOn = false
        var direction: String? = null
        var endDirection: String? = null
        var durationMs = 0L
        var speedMph = 0.0
        var speedLimitMph: Int? = null
        var sabreCorroborated = false
        var tagsCsv = ""
        var aiConfidence: Double? = null
        var aiExplanation: String? = null
        var aiTagged = false
        var sabreType: String? = null
        var sabreDescription = ""
        var sabreHitCount = 1
        var sabreConfidenceThumbs = 1
        var linkedCameraId: String? = null
        var mrcdConfirmed = false

        jr.forEachObjectField { f ->
            when (f) {
                "id" -> id = jr.readString()
                "source" -> source = jr.readString()
                "lat" -> lat = jr.readDouble()
                "lng" -> lng = jr.readDouble()
                "endLat" -> endLat = jr.readNullableDouble()
                "endLng" -> endLng = jr.readNullableDouble()
                "bearingDeg" -> bearingDeg = jr.readNullableDouble()
                "roadName" -> roadName = jr.readNullableString().orEmpty()
                "occurredAtMs" -> occurredAtMs = jr.readLong()
                "startedAtMs" -> startedAtMs = jr.readLong()
                "endedAtMs" -> endedAtMs = jr.readLong()
                "radarBand" -> radarBand = jr.readNullableString()
                "frequencyGhz" -> frequencyGhz = jr.readNullableDouble()
                "initialBars" -> initialBars = jr.readInt()
                "peakBars" -> peakBars = jr.readInt()
                "maxBars" -> maxBars = jr.readInt()
                "peakStrengthTen" -> peakStrengthTen = jr.readNullableInt()
                "excludedWeakSignal" -> excludedWeakSignal = jr.readBoolean()
                "isBsmFlagged" -> isBsmFlagged = jr.readBoolean()
                "travelDistanceMeters" -> travelDistanceMeters = jr.readDouble()
                "tripSessionId" -> tripSessionId = jr.readNullableString().orEmpty()
                "telemetryTickCount" -> telemetryTickCount = jr.readInt()
                "isInstantOn" -> isInstantOn = jr.readBoolean()
                "direction" -> direction = jr.readNullableString()
                "endDirection" -> endDirection = jr.readNullableString()
                "durationMs" -> durationMs = jr.readLong()
                "speedMph" -> speedMph = jr.readDouble()
                "speedLimitMph" -> speedLimitMph = jr.readNullableInt()
                "sabreCorroborated" -> sabreCorroborated = jr.readBoolean()
                "tagsCsv" -> tagsCsv = jr.readNullableString().orEmpty()
                "aiConfidence" -> aiConfidence = jr.readNullableDouble()
                "aiExplanation" -> aiExplanation = jr.readNullableString()
                "aiTagged" -> aiTagged = jr.readBoolean()
                "sabreType" -> sabreType = jr.readNullableString()
                "sabreDescription" -> sabreDescription = jr.readNullableString().orEmpty()
                "sabreHitCount" -> sabreHitCount = jr.readInt()
                "sabreConfidenceThumbs" -> sabreConfidenceThumbs = jr.readInt()
                "linkedCameraId" -> linkedCameraId = jr.readNullableString()
                "mrcdConfirmed" -> mrcdConfirmed = jr.readBoolean()
                else -> jr.skipValue()
            }
        }
        val resolvedId = id?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("AlertHistoryEntity missing 'id'")
        return AlertHistoryEntity(
            id = resolvedId,
            source = source,
            lat = lat,
            lng = lng,
            endLat = endLat,
            endLng = endLng,
            bearingDeg = bearingDeg,
            roadName = roadName,
            occurredAtMs = occurredAtMs,
            startedAtMs = startedAtMs,
            endedAtMs = endedAtMs,
            radarBand = radarBand,
            frequencyGhz = frequencyGhz,
            initialBars = initialBars,
            peakBars = peakBars,
            maxBars = maxBars,
            peakStrengthTen = peakStrengthTen ?: AlertEncounter.computePeakStrengthTen(peakBars, maxBars),
            excludedWeakSignal = excludedWeakSignal,
            isBsmFlagged = isBsmFlagged,
            travelDistanceMeters = travelDistanceMeters,
            tripSessionId = tripSessionId,
            telemetryTickCount = telemetryTickCount,
            isInstantOn = isInstantOn,
            direction = direction,
            endDirection = endDirection,
            durationMs = durationMs,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            sabreCorroborated = sabreCorroborated,
            tagsCsv = tagsCsv,
            aiConfidence = aiConfidence,
            aiExplanation = aiExplanation,
            aiTagged = aiTagged,
            sabreType = sabreType,
            sabreDescription = sabreDescription,
            sabreHitCount = sabreHitCount,
            sabreConfidenceThumbs = sabreConfidenceThumbs,
            linkedCameraId = linkedCameraId,
            mrcdConfirmed = mrcdConfirmed
        )
    }

    private fun writeAutoMuteZoneEntity(w: Writer, e: AutoMuteZoneEntity) {
        w.write("{\"id\":"); writeJsonString(w, e.id)
        w.write(",\"source\":"); writeJsonString(w, e.source)
        w.write(",\"lat\":"); writeDouble(w, e.lat)
        w.write(",\"lng\":"); writeDouble(w, e.lng)
        w.write(",\"radiusMeters\":"); writeDouble(w, e.radiusMeters)
        w.write(",\"radarBand\":"); writeNullableString(w, e.radarBand)
        w.write(",\"frequencyGhz\":"); writeNullableDouble(w, e.frequencyGhz)
        w.write(",\"frequencyToleranceGhz\":"); writeDouble(w, e.frequencyToleranceGhz)
        w.write(",\"bearingDeg\":"); writeNullableDouble(w, e.bearingDeg)
        w.write(",\"headingToleranceDeg\":"); writeDouble(w, e.headingToleranceDeg)
        w.write(",\"matchHeading\":"); w.write(e.matchHeading.toString())
        w.write(",\"lastMatchedAtMs\":"); writeNullableLong(w, e.lastMatchedAtMs)
        w.write(",\"sabreType\":"); writeNullableString(w, e.sabreType)
        w.write(",\"roadName\":"); writeJsonString(w, e.roadName)
        w.write(",\"origin\":"); writeJsonString(w, e.origin)
        w.write(",\"hitCount\":"); w.write(e.hitCount.toString())
        w.write(",\"enabled\":"); w.write(e.enabled.toString())
        w.write(",\"createdAtMs\":"); w.write(e.createdAtMs.toString())
        w.write(",\"suppressCameraCallout\":"); w.write(e.suppressCameraCallout.toString())
        w.write(",\"linkedCameraId\":"); writeNullableString(w, e.linkedCameraId)
        w.write(",\"mrcdConfirmed\":"); w.write(e.mrcdConfirmed.toString())
        w.write("}")
    }

    private fun readAutoMuteZoneEntity(jr: JsonTokenReader): AutoMuteZoneEntity {
        var id: String? = null
        var source = AlertSource.RADAR.name
        var lat = 0.0
        var lng = 0.0
        var radiusMeters = 180.0
        var radarBand: String? = null
        var frequencyGhz: Double? = null
        var frequencyToleranceGhz = 0.010
        var bearingDeg: Double? = null
        var headingToleranceDeg = 45.0
        var matchHeading = false
        var lastMatchedAtMs: Long? = null
        var sabreType: String? = null
        var roadName = ""
        var origin = AutoMuteOrigin.MANUAL_HEATMAP.name
        var hitCount = 1
        var enabled = true
        var createdAtMs = 0L
        var suppressCameraCallout = true
        var linkedCameraId: String? = null
        var mrcdConfirmed = false

        jr.forEachObjectField { f ->
            when (f) {
                "id" -> id = jr.readString()
                "source" -> source = jr.readString()
                "lat" -> lat = jr.readDouble()
                "lng" -> lng = jr.readDouble()
                "radiusMeters" -> radiusMeters = jr.readDouble()
                "radarBand" -> radarBand = jr.readNullableString()
                "frequencyGhz" -> frequencyGhz = jr.readNullableDouble()
                "frequencyToleranceGhz" -> frequencyToleranceGhz = jr.readDouble()
                "bearingDeg" -> bearingDeg = jr.readNullableDouble()
                "headingToleranceDeg" -> headingToleranceDeg = jr.readDouble()
                "matchHeading" -> matchHeading = jr.readBoolean()
                "lastMatchedAtMs" -> lastMatchedAtMs = jr.readNullableLong()
                "sabreType" -> sabreType = jr.readNullableString()
                "roadName" -> roadName = jr.readNullableString().orEmpty()
                "origin" -> origin = jr.readString()
                "hitCount" -> hitCount = jr.readInt()
                "enabled" -> enabled = jr.readBoolean()
                "createdAtMs" -> createdAtMs = jr.readLong()
                "suppressCameraCallout" -> suppressCameraCallout = jr.readBoolean()
                "linkedCameraId" -> linkedCameraId = jr.readNullableString()
                "mrcdConfirmed" -> mrcdConfirmed = jr.readBoolean()
                else -> jr.skipValue()
            }
        }
        val resolvedId = id?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("AutoMuteZoneEntity missing 'id'")
        return AutoMuteZoneEntity(
            id = resolvedId,
            source = source,
            lat = lat,
            lng = lng,
            radiusMeters = radiusMeters,
            radarBand = radarBand,
            frequencyGhz = frequencyGhz,
            frequencyToleranceGhz = frequencyToleranceGhz,
            bearingDeg = bearingDeg,
            headingToleranceDeg = headingToleranceDeg,
            matchHeading = matchHeading,
            lastMatchedAtMs = lastMatchedAtMs,
            sabreType = sabreType,
            roadName = roadName,
            origin = origin,
            hitCount = hitCount,
            enabled = enabled,
            createdAtMs = createdAtMs,
            suppressCameraCallout = suppressCameraCallout,
            linkedCameraId = linkedCameraId,
            mrcdConfirmed = mrcdConfirmed
        )
    }

    private fun writeRejectedSuggestionEntity(w: Writer, e: RejectedSuggestionEntity) {
        w.write("{\"fingerprintKey\":"); writeJsonString(w, e.fingerprintKey)
        w.write(",\"lat\":"); writeDouble(w, e.lat)
        w.write(",\"lng\":"); writeDouble(w, e.lng)
        w.write(",\"radarBand\":"); writeJsonString(w, e.radarBand)
        w.write(",\"frequencyGhz\":"); writeNullableDouble(w, e.frequencyGhz)
        w.write(",\"roadName\":"); writeJsonString(w, e.roadName)
        w.write(",\"rejectedAtMs\":"); w.write(e.rejectedAtMs.toString())
        w.write("}")
    }

    private fun readRejectedSuggestionEntity(jr: JsonTokenReader): RejectedSuggestionEntity {
        var fingerprintKey: String? = null
        var lat = 0.0
        var lng = 0.0
        var radarBand = "K"
        var frequencyGhz: Double? = null
        var roadName = ""
        var rejectedAtMs = 0L

        jr.forEachObjectField { f ->
            when (f) {
                "fingerprintKey" -> fingerprintKey = jr.readString()
                "lat" -> lat = jr.readDouble()
                "lng" -> lng = jr.readDouble()
                "radarBand" -> radarBand = jr.readString()
                "frequencyGhz" -> frequencyGhz = jr.readNullableDouble()
                "roadName" -> roadName = jr.readNullableString().orEmpty()
                "rejectedAtMs" -> rejectedAtMs = jr.readLong()
                else -> jr.skipValue()
            }
        }
        val resolvedKey = fingerprintKey?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("RejectedSuggestionEntity missing 'fingerprintKey'")
        return RejectedSuggestionEntity(
            fingerprintKey = resolvedKey,
            lat = lat,
            lng = lng,
            radarBand = radarBand,
            frequencyGhz = frequencyGhz,
            roadName = roadName,
            rejectedAtMs = rejectedAtMs
        )
    }

    private fun writeRouteBreadcrumbEntity(w: Writer, e: RouteBreadcrumbEntity) {
        w.write("{\"id\":"); w.write(e.id.toString())
        w.write(",\"startLat\":"); writeDouble(w, e.startLat)
        w.write(",\"startLng\":"); writeDouble(w, e.startLng)
        w.write(",\"endLat\":"); writeDouble(w, e.endLat)
        w.write(",\"endLng\":"); writeDouble(w, e.endLng)
        w.write(",\"corridorKey\":"); writeJsonString(w, e.corridorKey)
        w.write(",\"recordedAtMs\":"); w.write(e.recordedAtMs.toString())
        w.write(",\"tripSessionId\":"); writeJsonString(w, e.tripSessionId)
        w.write("}")
    }

    private fun readRouteBreadcrumbEntity(jr: JsonTokenReader): RouteBreadcrumbEntity {
        var id = 0L
        var startLat = 0.0
        var startLng = 0.0
        var endLat = 0.0
        var endLng = 0.0
        var corridorKey: String? = null
        var recordedAtMs = 0L
        var tripSessionId = ""

        jr.forEachObjectField { f ->
            when (f) {
                "id" -> id = jr.readLong()
                "startLat" -> startLat = jr.readDouble()
                "startLng" -> startLng = jr.readDouble()
                "endLat" -> endLat = jr.readDouble()
                "endLng" -> endLng = jr.readDouble()
                "corridorKey" -> corridorKey = jr.readString()
                "recordedAtMs" -> recordedAtMs = jr.readLong()
                "tripSessionId" -> tripSessionId = jr.readNullableString().orEmpty()
                else -> jr.skipValue()
            }
        }
        val resolvedCorridor = corridorKey
            ?: throw IllegalArgumentException("RouteBreadcrumbEntity missing 'corridorKey'")
        return RouteBreadcrumbEntity(
            id = id,
            startLat = startLat,
            startLng = startLng,
            endLat = endLat,
            endLng = endLng,
            corridorKey = resolvedCorridor,
            recordedAtMs = recordedAtMs,
            tripSessionId = tripSessionId
        )
    }

    private fun writeTrafficCameraEntity(w: Writer, e: TrafficCameraEntity) {
        w.write("{\"id\":"); writeJsonString(w, e.id)
        w.write(",\"cameraType\":"); writeJsonString(w, e.cameraType)
        w.write(",\"lat\":"); writeDouble(w, e.lat)
        w.write(",\"lng\":"); writeDouble(w, e.lng)
        w.write(",\"bearingDeg\":"); writeNullableDouble(w, e.bearingDeg)
        w.write(",\"speedLimitMph\":"); writeNullableInt(w, e.speedLimitMph)
        w.write(",\"roadName\":"); writeJsonString(w, e.roadName)
        w.write(",\"source\":"); writeJsonString(w, e.source)
        w.write(",\"updatedAtMs\":"); w.write(e.updatedAtMs.toString())
        w.write("}")
    }

    private fun readTrafficCameraEntity(jr: JsonTokenReader): TrafficCameraEntity {
        var id: String? = null
        var cameraType = "SPEED_CAMERA"
        var lat = 0.0
        var lng = 0.0
        var bearingDeg: Double? = null
        var speedLimitMph: Int? = null
        var roadName = ""
        var source = "OSM"
        var updatedAtMs = 0L

        jr.forEachObjectField { f ->
            when (f) {
                "id" -> id = jr.readString()
                "cameraType" -> cameraType = jr.readString()
                "lat" -> lat = jr.readDouble()
                "lng" -> lng = jr.readDouble()
                "bearingDeg" -> bearingDeg = jr.readNullableDouble()
                "speedLimitMph" -> speedLimitMph = jr.readNullableInt()
                "roadName" -> roadName = jr.readNullableString().orEmpty()
                "source" -> source = jr.readNullableString().orEmpty().ifBlank { "OSM" }
                "updatedAtMs" -> updatedAtMs = jr.readLong()
                else -> jr.skipValue()
            }
        }
        val resolvedId = id?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("TrafficCameraEntity missing 'id'")
        return TrafficCameraEntity(
            id = resolvedId,
            cameraType = cameraType,
            lat = lat,
            lng = lng,
            bearingDeg = bearingDeg,
            speedLimitMph = speedLimitMph,
            roadName = roadName,
            source = source,
            updatedAtMs = updatedAtMs
        )
    }

    private fun writeGpsLossMuteZoneEntity(w: Writer, e: GpsLossMuteZoneEntity) {
        w.write("{\"id\":"); writeJsonString(w, e.id)
        w.write(",\"label\":"); writeJsonString(w, e.label)
        w.write(",\"entryLat\":"); writeDouble(w, e.entryLat)
        w.write(",\"entryLng\":"); writeDouble(w, e.entryLng)
        w.write(",\"radiusMeters\":"); writeDouble(w, e.radiusMeters)
        w.write(",\"hitCount\":"); w.write(e.hitCount.toString())
        w.write(",\"enabled\":"); w.write(e.enabled.toString())
        w.write(",\"createdAtMs\":"); w.write(e.createdAtMs.toString())
        w.write(",\"lastTriggeredAtMs\":"); writeNullableLong(w, e.lastTriggeredAtMs)
        w.write("}")
    }

    private fun readGpsLossMuteZoneEntity(jr: JsonTokenReader): GpsLossMuteZoneEntity {
        var id: String? = null
        var label = ""
        var entryLat = 0.0
        var entryLng = 0.0
        var radiusMeters = 150.0
        var hitCount = 1
        var enabled = true
        var createdAtMs = 0L
        var lastTriggeredAtMs: Long? = null

        jr.forEachObjectField { f ->
            when (f) {
                "id" -> id = jr.readString()
                "label" -> label = jr.readNullableString().orEmpty()
                "entryLat" -> entryLat = jr.readDouble()
                "entryLng" -> entryLng = jr.readDouble()
                "radiusMeters" -> radiusMeters = jr.readDouble()
                "hitCount" -> hitCount = jr.readInt()
                "enabled" -> enabled = jr.readBoolean()
                "createdAtMs" -> createdAtMs = jr.readLong()
                "lastTriggeredAtMs" -> lastTriggeredAtMs = jr.readNullableLong()
                else -> jr.skipValue()
            }
        }
        val resolvedId = id?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("GpsLossMuteZoneEntity missing 'id'")
        return GpsLossMuteZoneEntity(
            id = resolvedId,
            label = label,
            entryLat = entryLat,
            entryLng = entryLng,
            radiusMeters = radiusMeters,
            hitCount = hitCount,
            enabled = enabled,
            createdAtMs = createdAtMs,
            lastTriggeredAtMs = lastTriggeredAtMs
        )
    }

    private fun writePerformanceRunEntity(w: Writer, e: PerformanceRunEntity) {
        w.write("{\"id\":"); writeJsonString(w, e.id)
        w.write(",\"metricType\":"); writeJsonString(w, e.metricType)
        w.write(",\"value\":"); writeDouble(w, e.value)
        w.write(",\"startSpeedMph\":"); writeDouble(w, e.startSpeedMph)
        w.write(",\"endSpeedMph\":"); writeDouble(w, e.endSpeedMph)
        w.write(",\"peakSpeedMph\":"); writeDouble(w, e.peakSpeedMph)
        w.write(",\"recordedAtMs\":"); w.write(e.recordedAtMs.toString())
        w.write(",\"tripSessionId\":"); writeJsonString(w, e.tripSessionId)
        w.write(",\"vehicleId\":"); writeJsonString(w, e.vehicleId)
        w.write(",\"vehicleName\":"); writeJsonString(w, e.vehicleName)
        w.write("}")
    }

    private fun readPerformanceRunEntity(jr: JsonTokenReader): PerformanceRunEntity {
        var id: String? = null
        var metricType: String? = null
        var value = 0.0
        var startSpeedMph = 0.0
        var endSpeedMph = 0.0
        var peakSpeedMph = 0.0
        var recordedAtMs = 0L
        var tripSessionId = ""
        var vehicleId = PerformanceRunRecord.UNASSIGNED_VEHICLE_ID
        var vehicleName = PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME

        jr.forEachObjectField { f ->
            when (f) {
                "id" -> id = jr.readString()
                "metricType" -> metricType = jr.readString()
                "value" -> value = jr.readDouble()
                "startSpeedMph" -> startSpeedMph = jr.readDouble()
                "endSpeedMph" -> endSpeedMph = jr.readDouble()
                "peakSpeedMph" -> peakSpeedMph = jr.readDouble()
                "recordedAtMs" -> recordedAtMs = jr.readLong()
                "tripSessionId" -> tripSessionId = jr.readNullableString().orEmpty()
                "vehicleId" -> vehicleId = jr.readNullableString().orEmpty().ifBlank {
                    PerformanceRunRecord.UNASSIGNED_VEHICLE_ID
                }
                "vehicleName" -> vehicleName = jr.readNullableString().orEmpty().ifBlank {
                    PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME
                }
                else -> jr.skipValue()
            }
        }
        val resolvedId = id?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("PerformanceRunEntity missing 'id'")
        val resolvedMetric = metricType?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("PerformanceRunEntity missing 'metricType'")
        return PerformanceRunEntity(
            id = resolvedId,
            metricType = resolvedMetric,
            value = value,
            startSpeedMph = startSpeedMph,
            endSpeedMph = endSpeedMph,
            peakSpeedMph = peakSpeedMph,
            recordedAtMs = recordedAtMs,
            tripSessionId = tripSessionId,
            vehicleId = vehicleId,
            vehicleName = vehicleName
        )
    }

    private fun writeLearnedRoadControlEntity(w: Writer, e: LearnedRoadControlEntity) {
        w.write("{\"id\":"); writeJsonString(w, e.id)
        w.write(",\"controlType\":"); writeJsonString(w, e.controlType)
        w.write(",\"latitude\":"); writeDouble(w, e.latitude)
        w.write(",\"longitude\":"); writeDouble(w, e.longitude)
        w.write(",\"headingDeg\":"); writeNullableDouble(w, e.headingDeg)
        w.write(",\"roadName\":"); writeNullableString(w, e.roadName)
        w.write(",\"stopCount\":"); w.write(e.stopCount.toString())
        w.write(",\"passThroughCount\":"); w.write(e.passThroughCount.toString())
        w.write(",\"avgStopDurationMs\":"); w.write(e.avgStopDurationMs.toString())
        w.write(",\"distinctTripIdsCsv\":"); writeJsonString(w, e.distinctTripIdsCsv)
        w.write(",\"status\":"); writeJsonString(w, e.status)
        w.write(",\"createdAtMs\":"); w.write(e.createdAtMs.toString())
        w.write(",\"lastSeenAtMs\":"); w.write(e.lastSeenAtMs.toString())
        w.write(",\"userLocked\":"); w.write(e.userLocked.toString())
        w.write(",\"userDeleted\":"); w.write(e.userDeleted.toString())
        w.write("}")
    }

    private fun readLearnedRoadControlEntity(jr: JsonTokenReader): LearnedRoadControlEntity {
        var id: String? = null
        var controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN
        var latitude = 0.0
        var longitude = 0.0
        var headingDeg: Double? = null
        var roadName: String? = null
        var stopCount = 1
        var passThroughCount = 0
        var avgStopDurationMs = 0L
        var distinctTripIdsCsv = ""
        var status = LearnedRoadControlEntity.STATUS_CANDIDATE
        var createdAtMs = 0L
        var lastSeenAtMs = 0L
        var userLocked = false
        var userDeleted = false

        jr.forEachObjectField { f ->
            when (f) {
                "id" -> id = jr.readString()
                "controlType" -> controlType = jr.readString()
                "latitude" -> latitude = jr.readDouble()
                "longitude" -> longitude = jr.readDouble()
                "headingDeg" -> headingDeg = jr.readNullableDouble()
                "roadName" -> roadName = jr.readNullableString()
                "stopCount" -> stopCount = jr.readInt()
                "passThroughCount" -> passThroughCount = jr.readInt()
                "avgStopDurationMs" -> avgStopDurationMs = jr.readLong()
                "distinctTripIdsCsv" -> distinctTripIdsCsv = jr.readNullableString().orEmpty()
                "status" -> status = jr.readString()
                "createdAtMs" -> createdAtMs = jr.readLong()
                "lastSeenAtMs" -> lastSeenAtMs = jr.readLong()
                "userLocked" -> userLocked = jr.readBoolean()
                "userDeleted" -> userDeleted = jr.readBoolean()
                else -> jr.skipValue()
            }
        }
        val resolvedId = id?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("LearnedRoadControlEntity missing 'id'")
        return LearnedRoadControlEntity(
            id = resolvedId,
            controlType = controlType,
            latitude = latitude,
            longitude = longitude,
            headingDeg = headingDeg,
            roadName = roadName,
            stopCount = stopCount,
            passThroughCount = passThroughCount,
            avgStopDurationMs = avgStopDurationMs,
            distinctTripIdsCsv = distinctTripIdsCsv,
            status = status,
            createdAtMs = createdAtMs,
            lastSeenAtMs = lastSeenAtMs,
            userLocked = userLocked,
            userDeleted = userDeleted
        )
    }

    private fun writeImportedTrafficCameraEntity(w: Writer, e: ImportedTrafficCameraEntity) {
        w.write("{\"id\":"); writeJsonString(w, e.id)
        w.write(",\"cameraType\":"); writeJsonString(w, e.cameraType)
        w.write(",\"latitude\":"); writeDouble(w, e.latitude)
        w.write(",\"longitude\":"); writeDouble(w, e.longitude)
        w.write(",\"headingDeg\":"); writeNullableDouble(w, e.headingDeg)
        w.write(",\"speedLimitMph\":"); writeNullableInt(w, e.speedLimitMph)
        w.write(",\"roadName\":"); writeNullableString(w, e.roadName)
        w.write(",\"sourceLabel\":"); writeJsonString(w, e.sourceLabel)
        w.write(",\"importedAtMs\":"); w.write(e.importedAtMs.toString())
        w.write("}")
    }

    private fun readImportedTrafficCameraEntity(jr: JsonTokenReader): ImportedTrafficCameraEntity {
        var id: String? = null
        var cameraType = ImportedTrafficCameraEntity.TYPE_SPEED
        var latitude = 0.0
        var longitude = 0.0
        var headingDeg: Double? = null
        var speedLimitMph: Int? = null
        var roadName: String? = null
        var sourceLabel = "Imported"
        var importedAtMs = 0L

        jr.forEachObjectField { f ->
            when (f) {
                "id" -> id = jr.readString()
                "cameraType" -> cameraType = jr.readString()
                "latitude" -> latitude = jr.readDouble()
                "longitude" -> longitude = jr.readDouble()
                "headingDeg" -> headingDeg = jr.readNullableDouble()
                "speedLimitMph" -> speedLimitMph = jr.readNullableInt()
                "roadName" -> roadName = jr.readNullableString()
                "sourceLabel" -> sourceLabel = jr.readNullableString().orEmpty().ifBlank { "Imported" }
                "importedAtMs" -> importedAtMs = jr.readLong()
                else -> jr.skipValue()
            }
        }
        val resolvedId = id?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("ImportedTrafficCameraEntity missing 'id'")
        return ImportedTrafficCameraEntity(
            id = resolvedId,
            cameraType = cameraType,
            latitude = latitude,
            longitude = longitude,
            headingDeg = headingDeg,
            speedLimitMph = speedLimitMph,
            roadName = roadName,
            sourceLabel = sourceLabel,
            importedAtMs = importedAtMs
        )
    }

    // -------------------------------------------------------------------------
    // Pure-JVM Streaming JSON Writer & Token Reader (RFC 8259)
    // -------------------------------------------------------------------------

    private fun writeDouble(writer: Writer, value: Double) {
        if (value.isFinite()) {
            writer.write(value.toString())
        } else {
            writer.write("0.0")
        }
    }

    private fun writeNullableDouble(writer: Writer, value: Double?) {
        if (value == null || !value.isFinite()) {
            writer.write("null")
        } else {
            writer.write(value.toString())
        }
    }

    private fun writeNullableInt(writer: Writer, value: Int?) {
        if (value == null) writer.write("null") else writer.write(value.toString())
    }

    private fun writeNullableLong(writer: Writer, value: Long?) {
        if (value == null) writer.write("null") else writer.write(value.toString())
    }

    private fun writeNullableString(writer: Writer, value: String?) {
        if (value == null) writer.write("null") else writeJsonString(writer, value)
    }

    internal fun writeJsonString(writer: Writer, value: String) {
        writer.write("\"")
        for (i in value.indices) {
            when (val ch = value[i]) {
                '"' -> writer.write("\\\"")
                '\\' -> writer.write("\\\\")
                '\b' -> writer.write("\\b")
                '\u000C' -> writer.write("\\f")
                '\n' -> writer.write("\\n")
                '\r' -> writer.write("\\r")
                '\t' -> writer.write("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        writer.write("\\u")
                        val hex = ch.code.toString(16).padStart(4, '0')
                        writer.write(hex)
                    } else {
                        writer.append(ch)
                    }
                }
            }
        }
        writer.write("\"")
    }

    internal class JsonTokenReader(private val reader: Reader) {
        private var peeked: Int = -2
        private var scratch: StringBuilder = StringBuilder(128)

        internal fun scratchCapacityForTest(): Int = scratch.capacity()

        private fun consumeScratchToken(sb: StringBuilder): String {
            val token = sb.toString()
            if (sb.capacity() > 65_536) {
                scratch = StringBuilder(128)
            }
            return token
        }

        internal fun peek(): Int {
            if (peeked == -2) {
                peeked = reader.read()
            }
            return peeked
        }

        internal fun next(): Int {
            val ch = peek()
            peeked = -2
            return ch
        }

        internal fun skipWhitespace() {
            while (true) {
                when (peek()) {
                    ' '.code, '\t'.code, '\n'.code, '\r'.code -> next()
                    else -> return
                }
            }
        }

        fun peekNextNonWhitespaceChar(): Char? {
            skipWhitespace()
            val c = peek()
            return if (c == -1) null else c.toChar()
        }

        fun expectChar(expected: Char) {
            skipWhitespace()
            val actual = next()
            if (actual != expected.code) {
                throw IllegalArgumentException(
                    "Expected '$expected' in JSON but found ${if (actual == -1) "EOF" else "'${actual.toChar()}'"}"
                )
            }
        }

        fun ensureFullyConsumed() {
            skipWhitespace()
            val trailing = peek()
            if (trailing != -1) {
                throw IllegalArgumentException("Unexpected trailing JSON character '${trailing.toChar()}'")
            }
        }

        fun tryConsumeNull(): Boolean {
            skipWhitespace()
            if (peek() != 'n'.code) return false
            next()
            expectExactRawChar('u')
            expectExactRawChar('l')
            expectExactRawChar('l')
            return true
        }

        private fun expectExactRawChar(expected: Char) {
            val actual = next()
            if (actual != expected.code) {
                throw IllegalArgumentException("Malformed JSON literal; expected '$expected'")
            }
        }

        fun readBoolean(): Boolean {
            skipWhitespace()
            return when (peek()) {
                't'.code -> {
                    next()
                    expectExactRawChar('r')
                    expectExactRawChar('u')
                    expectExactRawChar('e')
                    true
                }
                'f'.code -> {
                    next()
                    expectExactRawChar('a')
                    expectExactRawChar('l')
                    expectExactRawChar('s')
                    expectExactRawChar('e')
                    false
                }
                else -> throw IllegalArgumentException("Expected JSON boolean literal")
            }
        }

        fun readString(): String {
            expectChar('"')
            val sb = scratch
            sb.setLength(0)
            while (true) {
                val c = next()
                if (c == -1) {
                    throw IllegalArgumentException("Unterminated JSON string")
                }
                if (c == '"'.code) {
                    return consumeScratchToken(sb)
                }
                if (c == '\\'.code) {
                    when (val esc = next()) {
                        '"'.code -> sb.append('"')
                        '\\'.code -> sb.append('\\')
                        '/'.code -> sb.append('/')
                        'b'.code -> sb.append('\b')
                        'f'.code -> sb.append('\u000C')
                        'n'.code -> sb.append('\n')
                        'r'.code -> sb.append('\r')
                        't'.code -> sb.append('\t')
                        'u'.code -> {
                            val h1 = readHexNibble()
                            val h2 = readHexNibble()
                            val h3 = readHexNibble()
                            val h4 = readHexNibble()
                            val codePoint = (h1 shl 12) or (h2 shl 8) or (h3 shl 4) or h4
                            sb.append(codePoint.toChar())
                        }
                        else -> throw IllegalArgumentException("Invalid JSON escape sequence '\\${esc.toChar()}'")
                    }
                } else {
                    sb.append(c.toChar())
                }
            }
        }

        private fun readHexNibble(): Int {
            val c = next()
            return when (c) {
                in '0'.code..'9'.code -> c - '0'.code
                in 'a'.code..'f'.code -> c - 'a'.code + 10
                in 'A'.code..'F'.code -> c - 'A'.code + 10
                else -> throw IllegalArgumentException("Invalid hex digit in \\uXXXX escape")
            }
        }

        internal fun readNumberToken(): String {
            skipWhitespace()
            val sb = scratch
            sb.setLength(0)
            while (true) {
                val c = peek()
                if (c in '0'.code..'9'.code ||
                    c == '-'.code ||
                    c == '+'.code ||
                    c == '.'.code ||
                    c == 'e'.code ||
                    c == 'E'.code
                ) {
                    sb.append(next().toChar())
                } else {
                    break
                }
            }
            if (sb.isEmpty()) {
                throw IllegalArgumentException("Expected JSON number")
            }
            return consumeScratchToken(sb)
        }

        fun readInt(): Int = readNumberToken().toIntOrNull()
            ?: throw IllegalArgumentException("Invalid JSON integer")

        fun readLong(): Long = readNumberToken().toLongOrNull()
            ?: throw IllegalArgumentException("Invalid JSON long")

        fun readDouble(): Double = readNumberToken().toDoubleOrNull()
            ?: throw IllegalArgumentException("Invalid JSON double")

        fun readNullableString(): String? = if (tryConsumeNull()) null else readString()

        fun readNullableInt(): Int? = if (tryConsumeNull()) null else readInt()

        fun readNullableLong(): Long? = if (tryConsumeNull()) null else readLong()

        fun readNullableDouble(): Double? = if (tryConsumeNull()) null else readDouble()

        inline fun forEachObjectField(block: (String) -> Unit) {
            expectChar('{')
            skipWhitespace()
            if (peek() == '}'.code) {
                next()
                return
            }
            while (true) {
                val key = readString()
                expectChar(':')
                block(key)
                skipWhitespace()
                when (next()) {
                    ','.code -> continue
                    '}'.code -> return
                    else -> throw IllegalArgumentException("Expected ',' or '}' in JSON object")
                }
            }
        }

        inline fun forEachArrayElement(block: () -> Unit) {
            expectChar('[')
            skipWhitespace()
            if (peek() == ']'.code) {
                next()
                return
            }
            while (true) {
                block()
                skipWhitespace()
                when (next()) {
                    ','.code -> continue
                    ']'.code -> return
                    else -> throw IllegalArgumentException("Expected ',' or ']' in JSON array")
                }
            }
        }

        fun skipValue() {
            skipWhitespace()
            when (val c = peek()) {
                '{'.code -> forEachObjectField { skipValue() }
                '['.code -> forEachArrayElement { skipValue() }
                '"'.code -> readString()
                't'.code, 'f'.code -> readBoolean()
                'n'.code -> {
                    if (!tryConsumeNull()) {
                        throw IllegalArgumentException("Malformed null token")
                    }
                }
                '-'.code, in '0'.code..'9'.code -> readNumberToken()
                else -> throw IllegalArgumentException(
                    "Unexpected token in JSON: ${if (c == -1) "EOF" else "'${c.toChar()}'"}"
                )
            }
        }
    }
}
