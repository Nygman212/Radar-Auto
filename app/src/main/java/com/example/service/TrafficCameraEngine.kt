package com.example.service

import android.content.Context
import android.location.Location
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.db.ImportedTrafficCameraDao
import com.example.db.ImportedTrafficCameraEntity
import com.example.db.RadarAlertDatabase
import com.example.db.TrafficCameraDao
import com.example.db.TrafficCameraEntity
import com.example.sabre.AheadFilter
import com.example.state.ActiveCameraAlert
import com.example.state.CameraImportResult
import com.example.state.LatLngPoint
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Queries real speed & red-light enforcement camera nodes from the public OpenStreetMap Overpass API
 * (`highway=speed_camera`, `enforcement=speed|maxspeed|traffic_signals|red_light`) around the
 * vehicle's region, throttled cleanly by distance and TTL and cached locally in Room.
 */
object OverpassCameraClient {
    private const val TAG = "OverpassCameraClient"
    private const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"
    private const val KPH_TO_MPH = 0.62137119

    private val httpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 8L,
        readTimeoutSec = 14L
    )

    fun buildOverpassQuery(lat: Double, lng: Double, radiusKm: Double = 15.0): String {
        val latDelta = radiusKm / 111.132
        val lngDelta = radiusKm / (111.412 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
        val south = lat - latDelta
        val west = lng - lngDelta
        val north = lat + latDelta
        val east = lng + lngDelta
        val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", south, west, north, east)
        return "[out:json][timeout:12];(" +
            "node[\"highway\"=\"speed_camera\"]($bbox);" +
            "node[\"enforcement\"~\"speed|maxspeed|traffic_signals|red_light\"]($bbox);" +
            ");out body;"
    }

    suspend fun fetchNearbyCameras(
        lat: Double,
        lng: Double,
        radiusKm: Double = 15.0
    ): Result<List<TrafficCamera>> = withContext(Dispatchers.IO) {
        runCatching {
            val query = buildOverpassQuery(lat, lng, radiusKm)
            val encoded = URLEncoder.encode(query, "UTF-8")
            val request = Request.Builder()
                .url("$OVERPASS_URL?data=$encoded")
                .header("User-Agent", MapsConfig.USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Overpass camera HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                parseOverpassJson(body)
            }
        }.onFailure { err ->
            Log.w(TAG, "Overpass camera refresh skipped: ${err.localizedMessage}")
        }
    }

    internal fun parseOverpassJson(
        rawJson: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<TrafficCamera> {
        if (rawJson.isBlank()) return emptyList()
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val elements = root.optJSONArray("elements") ?: return emptyList()
        return buildList {
            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                val idNum = el.optLong("id", 0L)
                val lat = el.optDouble("lat", Double.NaN)
                val lng = el.optDouble("lon", Double.NaN)
                if (idNum == 0L || !lat.isFinite() || !lng.isFinite()) continue
                val tags = el.optJSONObject("tags")
                val enforcement = tags?.optString("enforcement", "")?.lowercase(Locale.US).orEmpty()
                val highway = tags?.optString("highway", "")?.lowercase(Locale.US).orEmpty()
                val desc = tags?.optString("description", "")?.lowercase(Locale.US).orEmpty()
                val isRedLight = enforcement.contains("red_light") ||
                    enforcement.contains("traffic_signals") ||
                    desc.contains("red light") ||
                    desc.contains("red-light")
                val isSpeed = highway == "speed_camera" ||
                    enforcement.contains("speed") ||
                    enforcement.contains("maxspeed")
                val type = when {
                    isRedLight && isSpeed -> TrafficCameraType.COMBINED
                    isRedLight -> TrafficCameraType.RED_LIGHT_CAMERA
                    else -> TrafficCameraType.SPEED_CAMERA
                }
                val speedLimitMph = parseMaxSpeedMph(tags?.optString("maxspeed", ""))
                val bearing = parseDirectionDegrees(tags?.optString("direction", ""))
                val roadName = tags?.optString("name", "").orEmpty()
                    .ifBlank { tags?.optString("ref", "").orEmpty() }
                    .ifBlank { tags?.optString("addr:street", "").orEmpty() }
                add(
                    TrafficCamera(
                        id = "osm_$idNum",
                        type = type,
                        lat = lat,
                        lng = lng,
                        bearingDeg = bearing,
                        speedLimitMph = speedLimitMph,
                        roadName = roadName,
                        source = "OSM",
                        updatedAtMs = nowMs
                    )
                )
            }
        }
    }

    internal fun parseMaxSpeedMph(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().uppercase(Locale.US)
        val num = Regex("""(\d+)""").find(cleaned)?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        val mph = if (cleaned.contains("MPH") || (!cleaned.contains("KM") && !cleaned.contains("KPH"))) {
            if (cleaned.contains("MPH")) num.roundToInt() else (num * KPH_TO_MPH).roundToInt()
        } else {
            (num * KPH_TO_MPH).roundToInt()
        }
        return mph.takeIf { it in 10..95 }
    }

    internal fun parseImportedSpeedLimitMph(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().uppercase(Locale.US)
        val num = Regex("""(\d+(?:\.\d+)?)""").find(cleaned)?.groupValues?.get(1)?.toDoubleOrNull()
            ?: return null
        val mph = if (cleaned.contains("KM") || cleaned.contains("KPH")) {
            (num * KPH_TO_MPH).roundToInt()
        } else {
            num.roundToInt()
        }
        return mph.takeIf { it in 10..95 }
    }

    internal fun parseDirectionDegrees(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().uppercase(Locale.US)
        cleaned.toDoubleOrNull()?.let { deg ->
            if (deg in 0.0..360.0) return deg % 360.0
        }
        return when (cleaned) {
            "N", "NORTH", "NB" -> 0.0
            "NE", "NORTHEAST" -> 45.0
            "E", "EAST", "EB" -> 90.0
            "SE", "SOUTHEAST" -> 135.0
            "S", "SOUTH", "SB" -> 180.0
            "SW", "SOUTHWEST" -> 225.0
            "W", "WEST", "WB" -> 270.0
            "NW", "NORTHWEST" -> 315.0
            else -> null
        }
    }
}

/**
 * Defensive user-supplied local camera file importer supporting `.geojson`, `.json`, and `.csv`
 * files up to 5 MB and 25,000 rows via Android SAF (`ACTION_OPEN_DOCUMENT`), skipping malformed
 * rows cleanly without throwing.
 */
object TrafficCameraFileImporter {
    const val MAX_IMPORT_FILE_BYTES: Long = 5L * 1024L * 1024L
    const val MAX_IMPORT_ROWS: Int = 25_000

    fun resolveDisplayName(context: Context, uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Imported Cameras"
    }

    fun importFromUri(
        context: Context,
        uri: Uri,
        sourceLabelOverride: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<CameraImportResult, List<ImportedTrafficCameraEntity>> {
        val sourceLabel = sourceLabelOverride?.takeIf { it.isNotBlank() }
            ?: resolveDisplayName(context, uri)
        val rawBytes = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_IMPORT_FILE_BYTES) {
                        return CameraImportResult(
                            success = false,
                            sourceName = sourceLabel,
                            message = "File exceeds the 5 MB safety limit."
                        ) to emptyList()
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: return CameraImportResult(
                success = false,
                sourceName = sourceLabel,
                message = "Unable to open selected file."
            ) to emptyList()
        } catch (e: Exception) {
            return CameraImportResult(
                success = false,
                sourceName = sourceLabel,
                message = "Failed to read file: ${e.localizedMessage ?: "I/O error"}"
            ) to emptyList()
        }

        val text = rawBytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        return importFromText(text = text, sourceLabel = sourceLabel, nowMs = nowMs)
    }

    fun importFromText(
        text: String,
        sourceLabel: String,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<CameraImportResult, List<ImportedTrafficCameraEntity>> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return CameraImportResult(
                success = false,
                sourceName = sourceLabel,
                message = "Selected camera file is empty."
            ) to emptyList()
        }
        val lowerName = sourceLabel.lowercase(Locale.US)
        val isJson = lowerName.endsWith(".geojson") ||
            lowerName.endsWith(".json") ||
            trimmed.startsWith("{") ||
            trimmed.startsWith("[")
        return if (isJson) {
            parseGeoJsonOrJson(trimmed, sourceLabel, nowMs)
        } else {
            parseCsv(trimmed, sourceLabel, nowMs)
        }
    }

    internal fun parseGeoJsonOrJson(
        raw: String,
        sourceLabel: String,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<CameraImportResult, List<ImportedTrafficCameraEntity>> {
        val entities = ArrayList<ImportedTrafficCameraEntity>(256)
        var skipped = 0
        var truncated = false
        val seenIds = HashSet<String>(256)

        val itemsArray: JSONArray? = runCatching {
            if (raw.startsWith("[")) {
                JSONArray(raw)
            } else {
                val root = JSONObject(raw)
                root.optJSONArray("features")
                    ?: root.optJSONArray("cameras")
                    ?: root.optJSONArray("items")
                    ?: root.optJSONArray("records")
                    ?: root.optJSONArray("data")
                    ?: root.optJSONArray("elements")
            }
        }.getOrNull()

        if (itemsArray == null) {
            return CameraImportResult(
                success = false,
                sourceName = sourceLabel,
                message = "Invalid GeoJSON/JSON structure."
            ) to emptyList()
        }

        for (i in 0 until itemsArray.length()) {
            if (entities.size >= MAX_IMPORT_ROWS) {
                truncated = true
                break
            }
            val obj = itemsArray.optJSONObject(i)
            if (obj == null) {
                skipped++
                continue
            }
            val props = obj.optJSONObject("properties") ?: obj.optJSONObject("tags") ?: obj
            val coords = extractLatLngFromJson(obj, props)
            if (coords == null) {
                skipped++
                continue
            }
            val (lat, lng) = coords
            if (!isValidCoordinate(lat, lng)) {
                skipped++
                continue
            }
            val rawType = firstNonBlank(
                props.optClean("cameraType"),
                props.optClean("camera_type"),
                props.optClean("type"),
                props.optClean("category"),
                props.optClean("enforcement"),
                props.optClean("highway"),
                props.optClean("description"),
                obj.optClean("cameraType"),
                obj.optClean("type")
            )
            val cameraType = classifyImportedCameraType(rawType)
            val heading = OverpassCameraClient.parseDirectionDegrees(
                firstNonBlank(
                    props.optClean("headingDeg"),
                    props.optClean("heading"),
                    props.optClean("bearing"),
                    props.optClean("direction"),
                    props.optClean("course"),
                    obj.optClean("heading"),
                    obj.optClean("bearing")
                )
            )
            val speedLimit = OverpassCameraClient.parseImportedSpeedLimitMph(
                firstNonBlank(
                    props.optClean("speedLimitMph"),
                    props.optClean("speed_limit_mph"),
                    props.optClean("speed_limit"),
                    props.optClean("speedLimit"),
                    props.optClean("maxspeed"),
                    props.optClean("limit"),
                    obj.optClean("speed_limit")
                )
            )
            val roadName = firstNonBlank(
                props.optClean("roadName"),
                props.optClean("road_name"),
                props.optClean("road"),
                props.optClean("street"),
                props.optClean("name"),
                props.optClean("ref"),
                props.optClean("location"),
                obj.optClean("name")
            ).takeIf { it.isNotBlank() }?.take(120)

            val rawId = firstNonBlank(obj.optClean("id"), props.optClean("id"))
            val id = buildUniqueImportedId(rawId, lat, lng, cameraType, i, seenIds)
            entities.add(
                ImportedTrafficCameraEntity(
                    id = id,
                    cameraType = cameraType,
                    latitude = lat,
                    longitude = lng,
                    headingDeg = heading,
                    speedLimitMph = speedLimit,
                    roadName = roadName,
                    sourceLabel = sourceLabel,
                    importedAtMs = nowMs
                )
            )
        }

        val ok = entities.isNotEmpty()
        return CameraImportResult(
            success = ok,
            importedCount = entities.size,
            skippedMalformedCount = skipped,
            truncatedByLimit = truncated,
            sourceName = sourceLabel,
            message = if (ok) "Imported ${entities.size} camera(s)" else "No valid camera coordinates found in file."
        ) to entities
    }

    internal fun parseCsv(
        raw: String,
        sourceLabel: String,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<CameraImportResult, List<ImportedTrafficCameraEntity>> {
        val lines = raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()
        if (lines.isEmpty()) {
            return CameraImportResult(
                success = false,
                sourceName = sourceLabel,
                message = "CSV file contains no rows."
            ) to emptyList()
        }

        val delimiter = detectCsvDelimiter(lines.first())
        val firstCells = splitCsvLine(lines.first(), delimiter)
        val headerMap = buildCsvHeaderMap(firstCells)
        val hasHeader = headerMap.latIndex >= 0 && headerMap.lngIndex >= 0

        val effectiveMap = if (hasHeader) {
            headerMap
        } else {
            // Fallback for headerless POI CSV (lon,lat,name or lat,lon,name)
            inferHeaderlessColumns(firstCells) ?: return CameraImportResult(
                success = false,
                sourceName = sourceLabel,
                message = "CSV missing latitude/longitude columns."
            ) to emptyList()
        }

        val startIndex = if (hasHeader) 1 else 0
        val entities = ArrayList<ImportedTrafficCameraEntity>(256)
        var skipped = 0
        var truncated = false
        val seenIds = HashSet<String>(256)

        for (rowIdx in startIndex until lines.size) {
            if (entities.size >= MAX_IMPORT_ROWS) {
                truncated = true
                break
            }
            val cells = splitCsvLine(lines[rowIdx], delimiter)
            val lat = cells.getOrNull(effectiveMap.latIndex)?.trim()?.toDoubleOrNull()
            val lng = cells.getOrNull(effectiveMap.lngIndex)?.trim()?.toDoubleOrNull()
            if (lat == null || lng == null || !isValidCoordinate(lat, lng)) {
                skipped++
                continue
            }
            val rawType = effectiveMap.typeIndex.takeIf { it >= 0 }
                ?.let { cells.getOrNull(it) }.orEmpty()
            val roadName = effectiveMap.roadIndex.takeIf { it >= 0 }
                ?.let { cells.getOrNull(it)?.trim() }
                ?.takeIf { it.isNotBlank() }
                ?.take(120)
            val cameraType = classifyImportedCameraType("$rawType ${roadName.orEmpty()}")
            val heading = effectiveMap.headingIndex.takeIf { it >= 0 }
                ?.let { OverpassCameraClient.parseDirectionDegrees(cells.getOrNull(it)) }
            val speedLimit = effectiveMap.speedLimitIndex.takeIf { it >= 0 }
                ?.let { OverpassCameraClient.parseImportedSpeedLimitMph(cells.getOrNull(it)) }
            val rawId = effectiveMap.idIndex.takeIf { it >= 0 }?.let { cells.getOrNull(it)?.trim() }.orEmpty()
            val id = buildUniqueImportedId(rawId, lat, lng, cameraType, rowIdx, seenIds)
            entities.add(
                ImportedTrafficCameraEntity(
                    id = id,
                    cameraType = cameraType,
                    latitude = lat,
                    longitude = lng,
                    headingDeg = heading,
                    speedLimitMph = speedLimit,
                    roadName = roadName,
                    sourceLabel = sourceLabel,
                    importedAtMs = nowMs
                )
            )
        }

        val ok = entities.isNotEmpty()
        return CameraImportResult(
            success = ok,
            importedCount = entities.size,
            skippedMalformedCount = skipped,
            truncatedByLimit = truncated,
            sourceName = sourceLabel,
            message = if (ok) "Imported ${entities.size} camera(s)" else "No valid camera coordinates found in CSV."
        ) to entities
    }

    private data class CsvColumnMap(
        val latIndex: Int = -1,
        val lngIndex: Int = -1,
        val typeIndex: Int = -1,
        val headingIndex: Int = -1,
        val speedLimitIndex: Int = -1,
        val roadIndex: Int = -1,
        val idIndex: Int = -1
    )

    private fun buildCsvHeaderMap(cells: List<String>): CsvColumnMap {
        var lat = -1
        var lng = -1
        var type = -1
        var heading = -1
        var limit = -1
        var road = -1
        var id = -1
        cells.forEachIndexed { idx, raw ->
            val key = raw.trim().lowercase(Locale.US).replace(" ", "_")
            when (key) {
                "lat", "latitude", "y" -> if (lat < 0) lat = idx
                "lon", "lng", "long", "longitude", "x" -> if (lng < 0) lng = idx
                "type", "camera_type", "cameratype", "category", "enforcement" -> if (type < 0) type = idx
                "heading", "heading_deg", "bearing", "direction", "course" -> if (heading < 0) heading = idx
                "speed_limit", "speed_limit_mph", "speedlimit", "maxspeed", "limit", "mph" -> if (limit < 0) limit = idx
                "road", "road_name", "roadname", "street", "name", "location", "description" -> if (road < 0) road = idx
                "id", "camera_id", "uid" -> if (id < 0) id = idx
            }
        }
        return CsvColumnMap(lat, lng, type, heading, limit, road, id)
    }

    private fun inferHeaderlessColumns(cells: List<String>): CsvColumnMap? {
        if (cells.size < 2) return null
        val a = cells[0].trim().toDoubleOrNull() ?: return null
        val b = cells[1].trim().toDoubleOrNull() ?: return null
        val (latIdx, lngIdx) = when {
            isValidCoordinate(a, b) && abs(a) <= 90.0 && abs(b) > 90.0 -> 0 to 1
            isValidCoordinate(b, a) && abs(b) <= 90.0 && abs(a) > 90.0 -> 1 to 0
            // Standard GPS POI CSV (Garmin/PocketGPSWorld) puts lon,lat when first is negative US lon
            a < -50.0 && b in 15.0..72.0 -> 1 to 0
            isValidCoordinate(a, b) -> 0 to 1
            else -> return null
        }
        return CsvColumnMap(
            latIndex = latIdx,
            lngIndex = lngIdx,
            roadIndex = if (cells.size > 2) 2 else -1,
            typeIndex = if (cells.size > 3) 3 else -1
        )
    }

    private fun detectCsvDelimiter(headerLine: String): Char {
        val commas = headerLine.count { it == ',' }
        val semis = headerLine.count { it == ';' }
        val tabs = headerLine.count { it == '\t' }
        return when {
            tabs > commas && tabs >= semis -> '\t'
            semis > commas -> ';'
            else -> ','
        }
    }

    private fun splitCsvLine(line: String, delimiter: Char): List<String> {
        val result = ArrayList<String>(8)
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        current.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == delimiter && !inQuotes -> {
                    result.add(current.toString().trim())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
            i++
        }
        result.add(current.toString().trim())
        return result
    }

    private fun extractLatLngFromJson(obj: JSONObject, props: JSONObject): Pair<Double, Double>? {
        val geom = obj.optJSONObject("geometry")
        val coords = geom?.optJSONArray("coordinates") ?: obj.optJSONArray("coordinates")
        if (coords != null && coords.length() >= 2) {
            val lng = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            if (lat.isFinite() && lng.isFinite()) return lat to lng
        }
        val lat = obj.optFinite("lat", "latitude", "y")
            ?: props.optFinite("lat", "latitude", "y")
        val lng = obj.optFinite("lon", "lng", "longitude", "x")
            ?: props.optFinite("lon", "lng", "longitude", "x")
        return if (lat != null && lng != null) lat to lng else null
    }

    internal fun classifyImportedCameraType(raw: String): String {
        val lower = raw.lowercase(Locale.US)
        val hasRedLight = lower.contains("red") ||
            lower.contains("rlc") ||
            lower.contains("signal") ||
            lower.contains("light")
        val hasSpeed = lower.contains("speed") ||
            lower.contains("radar") ||
            lower.contains("maxspeed") ||
            lower.contains("fixed") ||
            lower.contains("mobile") ||
            lower.contains("average")
        val isCombined = lower.contains("combined") ||
            lower.contains("combo") ||
            lower.contains("both") ||
            (hasRedLight && hasSpeed)
        return when {
            isCombined -> ImportedTrafficCameraEntity.TYPE_COMBINED
            hasRedLight -> ImportedTrafficCameraEntity.TYPE_RED_LIGHT
            else -> ImportedTrafficCameraEntity.TYPE_SPEED
        }
    }

    private fun isValidCoordinate(lat: Double, lng: Double): Boolean {
        if (!lat.isFinite() || !lng.isFinite()) return false
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return false
        if (abs(lat) < 1e-5 && abs(lng) < 1e-5) return false
        return true
    }

    private fun buildUniqueImportedId(
        rawId: String,
        lat: Double,
        lng: Double,
        cameraType: String,
        rowIdx: Int,
        seenIds: MutableSet<String>
    ): String {
        val base = if (rawId.isNotBlank()) {
            "imp_${rawId.replace(Regex("[^A-Za-z0-9_\\-]"), "_").take(48)}"
        } else {
            val latKey = (lat * 100_000.0).roundToInt()
            val lngKey = (lng * 100_000.0).roundToInt()
            "imp_${cameraType.lowercase(Locale.US)}_${latKey}_${lngKey}"
        }
        var candidate = base
        if (!seenIds.add(candidate)) {
            candidate = "${base}_$rowIdx"
            seenIds.add(candidate)
        }
        return candidate
    }

    private fun JSONObject.optClean(key: String): String {
        if (!has(key) || isNull(key)) return ""
        val value = opt(key) ?: return ""
        if (value === JSONObject.NULL) return ""
        val str = value.toString().trim()
        return if (str.equals("null", ignoreCase = true)) "" else str
    }

    private fun JSONObject.optFinite(vararg keys: String): Double? {
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            val raw = opt(key)
            val parsed = when (raw) {
                is Number -> raw.toDouble()
                is String -> raw.trim().toDoubleOrNull()
                else -> null
            }
            if (parsed != null && parsed.isFinite()) return parsed
        }
        return null
    }

    private fun firstNonBlank(vararg values: String): String =
        values.firstOrNull { it.isNotBlank() }.orEmpty()
}

/**
 * Local Room-backed camera repository merging live OpenStreetMap Overpass camera nodes,
 * user-imported local camera databases (`imported_traffic_cameras`), and SABRE/Waze crowdsourced
 * traffic camera alerts with spatial deduplication within ~35 m.
 */
class TrafficCameraRepository(
    private val dao: TrafficCameraDao,
    private val importedDao: ImportedTrafficCameraDao? = null
) {
    constructor(context: Context) : this(
        dao = RadarAlertDatabase.getInstance(context).trafficCameraDao(),
        importedDao = RadarAlertDatabase.getInstance(context).importedTrafficCameraDao()
    )

    companion object {
        private const val REFRESH_DISTANCE_METERS = 5_000f
        private const val REFRESH_TTL_MS = 30L * 60L * 1_000L
        private const val CACHE_MAX_AGE_MS = 30L * 24L * 60L * 60L * 1_000L
        const val DEDUP_RADIUS_METERS: Double = 35.0
        private const val GRID_CELL_DEG: Double = 0.0004 // ~44 m lat cell

        fun classifySabreCamera(alert: RoadAlert, nowMs: Long = System.currentTimeMillis()): TrafficCamera? {
            if (alert.type != SabreAlertType.CAMERA) return null
            val text = "${alert.label} ${alert.description}".lowercase(Locale.US)
            val isRedLight = text.contains("red light") || text.contains("red-light") ||
                text.contains("redlight") || text.contains("signal")
            val isSpeed = text.contains("speed") || text.contains("radar") || !isRedLight
            val type = when {
                isRedLight && text.contains("speed") -> TrafficCameraType.COMBINED
                isRedLight -> TrafficCameraType.RED_LIGHT_CAMERA
                isSpeed -> TrafficCameraType.SPEED_CAMERA
                else -> TrafficCameraType.SPEED_CAMERA
            }
            return TrafficCamera(
                id = "sabre_cam_${alert.id}",
                type = type,
                lat = alert.lat,
                lng = alert.lng,
                roadName = alert.roadName,
                source = "SABRE",
                updatedAtMs = nowMs
            )
        }

        /**
         * Spatially deduplicates cameras across user-imported DB, Overpass OSM, and SABRE within
         * [radiusMeters] (default 35 m) using a fast spatial grid hash so large imports never
         * double-pin or double-alert the driver.
         */
        fun deduplicateCameras(
            overpassCameras: List<TrafficCamera>,
            importedCameras: List<TrafficCamera>,
            sabreCameras: List<TrafficCamera>,
            radiusMeters: Double = DEDUP_RADIUS_METERS
        ): List<TrafficCamera> {
            val ordered = ArrayList<TrafficCamera>(
                importedCameras.size + overpassCameras.size + sabreCameras.size
            ).apply {
                addAll(importedCameras)
                addAll(overpassCameras)
                addAll(sabreCameras)
            }
            if (ordered.size <= 1) return ordered

            val accepted = ArrayList<TrafficCamera>(ordered.size)
            val grid = HashMap<Long, MutableList<Int>>(ordered.size)

            fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) xor (cy.toLong() and 0xFFFF_FFFFL)

            for (cam in ordered) {
                if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
                val cx = floor(cam.lat / GRID_CELL_DEG).toInt()
                val cy = floor(cam.lng / GRID_CELL_DEG).toInt()
                var matchedIdx = -1
                val camPt = LatLngPoint(cam.lat, cam.lng)

                outer@ for (dx in -1..1) {
                    for (dy in -1..1) {
                        val bucket = grid[cellKey(cx + dx, cy + dy)] ?: continue
                        for (idx in bucket) {
                            val existing = accepted[idx]
                            val dist = AheadFilter.haversineMeters(
                                camPt,
                                LatLngPoint(existing.lat, existing.lng)
                            )
                            if (dist <= radiusMeters) {
                                matchedIdx = idx
                                break@outer
                            }
                        }
                    }
                }

                if (matchedIdx >= 0) {
                    val existing = accepted[matchedIdx]
                    val mergedType = when {
                        existing.type == cam.type -> existing.type
                        existing.type == TrafficCameraType.COMBINED || cam.type == TrafficCameraType.COMBINED ->
                            TrafficCameraType.COMBINED
                        else -> TrafficCameraType.COMBINED
                    }
                    accepted[matchedIdx] = existing.copy(
                        type = mergedType,
                        bearingDeg = existing.bearingDeg ?: cam.bearingDeg,
                        speedLimitMph = existing.speedLimitMph ?: cam.speedLimitMph,
                        roadName = existing.roadName.ifBlank { cam.roadName },
                        updatedAtMs = maxOf(existing.updatedAtMs, cam.updatedAtMs)
                    )
                } else {
                    val newIdx = accepted.size
                    accepted.add(cam)
                    grid.getOrPut(cellKey(cx, cy)) { ArrayList(2) }.add(newIdx)
                }
            }
            return accepted
        }
    }

    private var lastOsmQueryLoc: Location? = null
    private var lastOsmQueryAtMs: Long = 0L
    @Volatile
    var lastOverpassFetchSucceededAtMs: Long = 0L
        private set

    private suspend fun loadMergedDeduplicatedCameras(): List<TrafficCamera> {
        val baseAll = dao.getAllCameras().map { it.toModel() }
        val overpass = baseAll.filterNot { it.source.equals("SABRE", ignoreCase = true) }
        val sabre = baseAll.filter { it.source.equals("SABRE", ignoreCase = true) }
        val imported = importedDao?.getAll().orEmpty().map { it.toTrafficCamera() }
        return deduplicateCameras(
            overpassCameras = overpass,
            importedCameras = imported,
            sabreCameras = sabre,
            radiusMeters = DEDUP_RADIUS_METERS
        )
    }

    suspend fun loadCachedCameras(): List<TrafficCamera> = withContext(Dispatchers.IO) {
        loadMergedDeduplicatedCameras()
    }

    suspend fun ingestSabreAlerts(
        alerts: List<RoadAlert>,
        nowMs: Long = System.currentTimeMillis()
    ): List<TrafficCamera> = withContext(Dispatchers.IO) {
        val cameras = alerts.mapNotNull { classifySabreCamera(it, nowMs) }
        if (cameras.isNotEmpty()) {
            dao.upsertCameras(cameras.map { TrafficCameraEntity.fromModel(it) })
        }
        loadMergedDeduplicatedCameras()
    }

    suspend fun maybeRefreshOsmCameras(
        location: Location,
        nowMs: Long = System.currentTimeMillis()
    ): List<TrafficCamera>? = withContext(Dispatchers.IO) {
        val prev = lastOsmQueryLoc
        val movedEnough = prev == null || prev.distanceTo(location) >= REFRESH_DISTANCE_METERS
        val ttlExpired = (nowMs - lastOsmQueryAtMs) >= REFRESH_TTL_MS
        if (!movedEnough && !ttlExpired) return@withContext null

        lastOsmQueryLoc = Location(location)
        lastOsmQueryAtMs = nowMs

        val result = OverpassCameraClient.fetchNearbyCameras(location.latitude, location.longitude)
        if (result.isSuccess) {
            lastOverpassFetchSucceededAtMs = nowMs
            val fetched = result.getOrNull().orEmpty()
            if (fetched.isNotEmpty()) {
                dao.upsertCameras(fetched.map { TrafficCameraEntity.fromModel(it) })
                dao.pruneOlderThan(nowMs - CACHE_MAX_AGE_MS)
            }
        }
        loadMergedDeduplicatedCameras()
    }

    /**
     * Manual on-demand regional Overpass camera refresh bypassing the 5 km / 30 min throttle.
     * Returns `(fetchSucceeded, deduplicatedMergedCameras)`.
     */
    suspend fun refreshRegionalCamerasNow(
        location: Location,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<Boolean, List<TrafficCamera>> = withContext(Dispatchers.IO) {
        lastOsmQueryLoc = Location(location)
        lastOsmQueryAtMs = nowMs
        val result = OverpassCameraClient.fetchNearbyCameras(location.latitude, location.longitude)
        val ok = result.isSuccess
        if (ok) {
            lastOverpassFetchSucceededAtMs = nowMs
            val fetched = result.getOrNull().orEmpty()
            if (fetched.isNotEmpty()) {
                dao.upsertCameras(fetched.map { TrafficCameraEntity.fromModel(it) })
                dao.pruneOlderThan(nowMs - CACHE_MAX_AGE_MS)
            }
        }
        ok to loadMergedDeduplicatedCameras()
    }
}

/**
 * Evaluates cached speed and red-light cameras ahead of the vehicle, strictly honoring
 * individual Speed Camera and Red-Light Camera settings toggles.
 */
object TrafficCameraAlertEngine {
    const val ALERT_LOOKAHEAD_METERS: Double = 650.0 // ~0.40 miles
    const val ALERT_CONE_HALF_ANGLE_DEG: Double = 38.0
    const val CAMERA_HEADING_TOLERANCE_DEG: Double = 55.0

    fun isCameraTypeEnabled(type: TrafficCameraType, settings: RadarHudSettings): Boolean = when (type) {
        TrafficCameraType.SPEED_CAMERA -> settings.speedCameraAlertsEnabled
        TrafficCameraType.RED_LIGHT_CAMERA -> settings.redLightCameraAlertsEnabled
        TrafficCameraType.COMBINED -> settings.speedCameraAlertsEnabled || settings.redLightCameraAlertsEnabled
    }

    fun findNearestAheadCamera(
        location: Location,
        cameras: List<TrafficCamera>,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis()
    ): ActiveCameraAlert? {
        if (cameras.isEmpty()) return null
        val carPt = LatLngPoint(location.latitude, location.longitude)
        val hasHeading = location.hasBearing() && (!location.hasSpeed() || location.speed >= 1.5f)
        val carHeading = location.bearing.toDouble()

        var best: ActiveCameraAlert? = null
        for (cam in cameras) {
            if (!isCameraTypeEnabled(cam.type, settings)) continue
            val camPt = LatLngPoint(cam.lat, cam.lng)
            val dist = AheadFilter.haversineMeters(carPt, camPt)
            if (dist > ALERT_LOOKAHEAD_METERS || dist < 12.0) continue

            if (hasHeading) {
                val bearingToCam = AheadFilter.bearingDegrees(carPt, camPt)
                val angleDiff = angularDifferenceDeg(carHeading, bearingToCam)
                if (angleDiff > ALERT_CONE_HALF_ANGLE_DEG) continue

                val camDir = cam.bearingDeg
                if (camDir != null && angularDifferenceDeg(carHeading, camDir) > CAMERA_HEADING_TOLERANCE_DEG) {
                    continue
                }
            }

            if (best == null || dist < best.distanceMeters) {
                best = ActiveCameraAlert(
                    camera = cam,
                    distanceMeters = dist.roundToInt(),
                    announcedAtMs = nowMs
                )
            }
        }
        return best
    }

    private fun angularDifferenceDeg(a: Double, b: Double): Double {
        val diff = abs((a - b + 540.0) % 360.0 - 180.0)
        return diff.coerceIn(0.0, 180.0)
    }
}
