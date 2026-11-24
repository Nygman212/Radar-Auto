package com.example.service

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.example.db.RouteBreadcrumbEntity
import com.example.state.AlertEncounter
import com.example.state.RoadAlert
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class GeospatialExportFormat(
    val extension: String,
    val mimeType: String,
    val label: String
) {
    GPX(extension = "gpx", mimeType = "application/gpx+xml", label = "GPX 1.1"),
    GEOJSON(extension = "geojson", mimeType = "application/geo+json", label = "GeoJSON")
}

/**
 * Pure, zero-storage-permission geospatial session exporter producing standards-compliant
 * GPX 1.1 XML and GeoJSON FeatureCollection files under `cacheDir/exports/`, shared via
 * Android [FileProvider] and `Intent.ACTION_SEND`.
 *
 * Includes the last 24 hours of route breadcrumbs, recorded Uniden R8 radar encounters,
 * and currently active WzSabre alerts.
 */
object SessionGeospatialExporter {

    const val DEFAULT_EXPORT_WINDOW_MS: Long = 24L * 60L * 60L * 1_000L
    private const val EXPORTS_SUBDIR = "exports"

    private val FILE_TS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US).withZone(ZoneOffset.UTC)

    fun formatIsoUtc(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs.coerceAtLeast(0L)).toString()

    fun escapeXml(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length + 12)
        for (ch in raw) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Generates a valid GPX 1.1 XML document containing:
     * - `<wpt>` entries for recorded Uniden R8 encounters and active WzSabre alerts
     * - `<trk><trkseg><trkpt>` track segments built from chronological route breadcrumbs
     */
    fun buildGpx11Xml(
        breadcrumbs: List<RouteBreadcrumbEntity>,
        encounters: List<AlertEncounter>,
        sabreAlerts: List<RoadAlert>,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String {
        val sb = StringBuilder(4096)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append(
            "<gpx version=\"1.1\" creator=\"RadarHUD\" " +
                "xmlns=\"http://www.topografix.com/GPX/1/1\" " +
                "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" " +
                "xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd\">\n"
        )
        sb.append("  <metadata>\n")
        sb.append("    <name>RadarHUD Session Export (Last 24h)</name>\n")
        sb.append("    <desc>Breadcrumbs: ${breadcrumbs.size}, R8 Encounters: ${encounters.size}, Active WzSabre: ${sabreAlerts.size}</desc>\n")
        sb.append("    <time>${formatIsoUtc(generatedAtMs)}</time>\n")
        sb.append("  </metadata>\n")

        // Waypoints: Recorded Uniden R8 Encounters
        encounters.sortedBy { it.startedAtMs }.forEach { enc ->
            val freqText = enc.frequencyGhz?.takeIf { it > 0.0 }
                ?.let { String.format(Locale.US, "%.3f GHz", it) } ?: "N/A"
            val name = "${enc.band.displayName} ${if (freqText != "N/A") freqText else ""}".trim()
            val desc = buildString {
                append("Band=${enc.band.name}; Freq=$freqText; PeakBars=${enc.peakBars}/${enc.maxBars}; ")
                append("Dir=${enc.direction.name}->${enc.endDirection.name}; ")
                enc.bearingDeg?.let { append("Heading=${String.format(Locale.US, "%.1f", it)}deg; ") }
                append("Speed=${String.format(Locale.US, "%.1f", enc.speedMph)}mph; ")
                if (enc.sabreCorroborated) append("WzSabreCorroborated=true; ")
                if (enc.roadName.isNotBlank()) append("Road=${enc.roadName}")
            }.trimEnd(';', ' ')

            sb.append(
                String.format(
                    Locale.US,
                    "  <wpt lat=\"%.6f\" lon=\"%.6f\">\n",
                    enc.lat,
                    enc.lng
                )
            )
            sb.append("    <time>${formatIsoUtc(enc.endedAtMs.takeIf { it > 0L } ?: enc.startedAtMs)}</time>\n")
            sb.append("    <name>${escapeXml(name)}</name>\n")
            sb.append("    <desc>${escapeXml(desc)}</desc>\n")
            sb.append("    <type>uniden_r8_encounter</type>\n")
            sb.append("  </wpt>\n")
        }

        // Waypoints: Active WzSabre Alerts
        sabreAlerts.forEach { alert ->
            val tsMs = if (alert.timestampSec > 0L) alert.timestampSec * 1_000L else generatedAtMs
            val desc = buildString {
                append("Type=${alert.type.name}; Source=${alert.source}; Thumbs=${alert.confidenceThumbs}")
                if (alert.roadName.isNotBlank()) append("; Road=${alert.roadName}")
                if (alert.description.isNotBlank()) append("; ${alert.description}")
            }
            sb.append(
                String.format(
                    Locale.US,
                    "  <wpt lat=\"%.6f\" lon=\"%.6f\">\n",
                    alert.lat,
                    alert.lng
                )
            )
            sb.append("    <time>${formatIsoUtc(tsMs)}</time>\n")
            sb.append("    <name>${escapeXml(alert.label)}</name>\n")
            sb.append("    <desc>${escapeXml(desc)}</desc>\n")
            sb.append("    <type>wzsabre_${escapeXml(alert.type.name.lowercase(Locale.US))}</type>\n")
            sb.append("  </wpt>\n")
        }

        // Track: Chronological route breadcrumbs grouped by tripSessionId
        val sortedCrumbs = breadcrumbs.sortedBy { it.recordedAtMs }
        if (sortedCrumbs.isNotEmpty()) {
            sb.append("  <trk>\n")
            sb.append("    <name>RadarHUD Driven Breadcrumbs (Last 24h)</name>\n")
            val bySession = sortedCrumbs.groupBy { it.tripSessionId.ifBlank { "default" } }
            bySession.values.forEach { sessionCrumbs ->
                sb.append("    <trkseg>\n")
                var lastLat: Double? = null
                var lastLng: Double? = null
                sessionCrumbs.forEach { seg ->
                    if (lastLat != seg.startLat || lastLng != seg.startLng) {
                        sb.append(
                            String.format(
                                Locale.US,
                                "      <trkpt lat=\"%.6f\" lon=\"%.6f\"><time>%s</time></trkpt>\n",
                                seg.startLat,
                                seg.startLng,
                                formatIsoUtc(seg.recordedAtMs)
                            )
                        )
                    }
                    sb.append(
                        String.format(
                            Locale.US,
                            "      <trkpt lat=\"%.6f\" lon=\"%.6f\"><time>%s</time></trkpt>\n",
                            seg.endLat,
                            seg.endLng,
                            formatIsoUtc(seg.recordedAtMs)
                        )
                    )
                    lastLat = seg.endLat
                    lastLng = seg.endLng
                }
                sb.append("    </trkseg>\n")
            }
            sb.append("  </trk>\n")
        }

        sb.append("</gpx>\n")
        return sb.toString()
    }

    /**
     * Generates a standards-compliant GeoJSON FeatureCollection containing:
     * - `LineString` feature(s) for chronological 24h route breadcrumb tracks
     * - `Point` features for recorded Uniden R8 encounters (band, frequency, peak bars, heading)
     * - `Point` features for active WzSabre alerts
     */
    fun buildGeoJsonFeatureCollection(
        breadcrumbs: List<RouteBreadcrumbEntity>,
        encounters: List<AlertEncounter>,
        sabreAlerts: List<RoadAlert>,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String {
        val features = JSONArray()

        // 1. LineString feature per tripSessionId
        val sortedCrumbs = breadcrumbs.sortedBy { it.recordedAtMs }
        if (sortedCrumbs.isNotEmpty()) {
            val bySession = sortedCrumbs.groupBy { it.tripSessionId.ifBlank { "default" } }
            bySession.forEach { (sessionId, sessionCrumbs) ->
                val coords = JSONArray()
                var lastLat: Double? = null
                var lastLng: Double? = null
                sessionCrumbs.forEach { seg ->
                    if (lastLat != seg.startLat || lastLng != seg.startLng) {
                        coords.put(JSONArray().put(seg.startLng).put(seg.startLat))
                    }
                    coords.put(JSONArray().put(seg.endLng).put(seg.endLat))
                    lastLat = seg.endLat
                    lastLng = seg.endLng
                }
                if (coords.length() >= 2) {
                    val feature = JSONObject().apply {
                        put("type", "Feature")
                        put(
                            "geometry",
                            JSONObject().apply {
                                put("type", "LineString")
                                put("coordinates", coords)
                            }
                        )
                        put(
                            "properties",
                            JSONObject().apply {
                                put("feature_type", "route_breadcrumbs")
                                put("trip_session_id", sessionId)
                                put("segment_count", sessionCrumbs.size)
                                put("started_at", formatIsoUtc(sessionCrumbs.first().recordedAtMs))
                                put("ended_at", formatIsoUtc(sessionCrumbs.last().recordedAtMs))
                            }
                        )
                    }
                    features.put(feature)
                }
            }
        }

        // 2. Point features: Recorded Uniden R8 Encounters
        encounters.sortedBy { it.startedAtMs }.forEach { enc ->
            val feature = JSONObject().apply {
                put("type", "Feature")
                put(
                    "geometry",
                    JSONObject().apply {
                        put("type", "Point")
                        put("coordinates", JSONArray().put(enc.lng).put(enc.lat))
                    }
                )
                put(
                    "properties",
                    JSONObject().apply {
                        put("feature_type", "uniden_r8_encounter")
                        put("id", enc.id)
                        put("band", enc.band.name)
                        if (enc.frequencyGhz != null && enc.frequencyGhz > 0.0) {
                            put("frequency_ghz", enc.frequencyGhz)
                        }
                        put("peak_bars", enc.peakBars)
                        put("max_bars", enc.maxBars)
                        put("direction", enc.direction.name)
                        put("end_direction", enc.endDirection.name)
                        if (enc.bearingDeg != null) put("heading_deg", enc.bearingDeg)
                        put("speed_mph", enc.speedMph)
                        put("is_instant_on", enc.isInstantOn)
                        put("sabre_corroborated", enc.sabreCorroborated)
                        put("road_name", enc.roadName)
                        put("timestamp", formatIsoUtc(enc.endedAtMs.takeIf { it > 0L } ?: enc.startedAtMs))
                    }
                )
            }
            features.put(feature)
        }

        // 3. Point features: Active WzSabre Alerts
        sabreAlerts.forEach { alert ->
            val tsMs = if (alert.timestampSec > 0L) alert.timestampSec * 1_000L else generatedAtMs
            val feature = JSONObject().apply {
                put("type", "Feature")
                put(
                    "geometry",
                    JSONObject().apply {
                        put("type", "Point")
                        put("coordinates", JSONArray().put(alert.lng).put(alert.lat))
                    }
                )
                put(
                    "properties",
                    JSONObject().apply {
                        put("feature_type", "wzsabre_alert")
                        put("id", alert.id)
                        put("alert_type", alert.type.name)
                        put("label", alert.label)
                        put("description", alert.description)
                        put("source", alert.source)
                        put("confidence_thumbs", alert.confidenceThumbs)
                        put("road_name", alert.roadName)
                        put("timestamp", formatIsoUtc(tsMs))
                    }
                )
            }
            features.put(feature)
        }

        return JSONObject().apply {
            put("type", "FeatureCollection")
            put(
                "metadata",
                JSONObject().apply {
                    put("generator", "RadarHUD")
                    put("window_hours", 24)
                    put("generated_at", formatIsoUtc(generatedAtMs))
                    put("breadcrumbs_count", breadcrumbs.size)
                    put("encounters_count", encounters.size)
                    put("active_sabre_count", sabreAlerts.size)
                }
            )
            put("features", features)
        }.toString(2)
    }

    fun writeExportFile(
        context: Context,
        format: GeospatialExportFormat,
        content: String,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val dir = File(context.cacheDir, EXPORTS_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val stamp = FILE_TS_FORMATTER.format(Instant.ofEpochMilli(nowMs))
        val file = File(dir, "radarhud_session_${stamp}.${format.extension}")
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    fun buildShareIntent(
        context: Context,
        file: File,
        format: GeospatialExportFormat
    ): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "RadarHUD ${format.label} Session Export (Last 24h)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share RadarHUD ${format.label} Export").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
