package com.example.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.state.TelemetryTripMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure, Play-compliant, zero-storage-permission telemetry exporter for ~2-second downsampled
 * G-Force & Altimeter logs plus exact persisted Trip 1 and Trip 2 peak-hold metadata.
 *
 * Supports:
 * - Timestamped CSV (`text/csv`) and JSON (`application/json`) formats.
 * - Android Share Sheet via `FileProvider` (`${applicationId}.fileprovider`) + `Intent.ACTION_SEND`.
 * - Storage Access Framework (`ACTION_CREATE_DOCUMENT`) streaming to user-selected document URIs.
 */
object TelemetryLogExporter {

    private const val EXPORTS_SUBDIR = "exports"

    private val FILE_TS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US).withZone(ZoneOffset.UTC)

    fun formatIsoUtc(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs.coerceAtLeast(0L)).toString()

    fun buildTimestampedFilename(
        scope: TelemetryExportScope,
        format: TelemetryExportFormat,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val stamp = FILE_TS_FORMATTER.format(Instant.ofEpochMilli(nowMs))
        return "radarhud_telemetry_${scope.fileSlug}_${stamp}.${format.extension}"
    }

    /**
     * Builds a timestamped CSV telemetry export preserving exact Trip 1 and Trip 2 peak-hold
     * metadata in comment headers plus 2-second downsampled rows.
     */
    fun buildCsv(
        samples: List<TelemetryLogSample>,
        trip1Meta: TelemetryTripPeakMetadata,
        trip2Meta: TelemetryTripPeakMetadata,
        scope: TelemetryExportScope = TelemetryExportScope.ALL,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String {
        val sb = StringBuilder(samples.size * 84 + 512)
        sb.append("# RadarHUD Telemetry Export\n")
        sb.append(
            "# generatedAtUtc=${formatIsoUtc(generatedAtMs)},scope=${scope.name}," +
                "downsampleIntervalMs=${TelemetryLogRepository.DOWNSAMPLE_INTERVAL_MS}," +
                "sampleCount=${samples.size},altitudeUnit=meters\n"
        )
        sb.append(formatMetaCsvComment("trip1_peaks", trip1Meta))
        sb.append(formatMetaCsvComment("trip2_peaks", trip2Meta))
        sb.append("timestamp,timestampIsoUtc,avgLongitudinalG,peakLongitudinalG,avgLateralG,peakLateralG,altitude,tripSlot\n")

        for (sample in samples) {
            sb.append(sample.timestamp).append(',')
            sb.append(formatIsoUtc(sample.timestamp)).append(',')
            sb.append(String.format(Locale.US, "%.4f", sample.avgLongitudinalG)).append(',')
            sb.append(String.format(Locale.US, "%.4f", sample.peakLongitudinalG)).append(',')
            sb.append(String.format(Locale.US, "%.4f", sample.avgLateralG)).append(',')
            sb.append(String.format(Locale.US, "%.4f", sample.peakLateralG)).append(',')
            val alt = sample.altitude
            if (alt != null && alt.isFinite()) {
                sb.append(String.format(Locale.US, "%.2f", alt))
            }
            sb.append(',')
            sb.append(sample.tripSlot.name).append('\n')
        }
        return sb.toString()
    }

    private fun formatMetaCsvComment(prefix: String, meta: TelemetryTripPeakMetadata): String {
        return String.format(
            Locale.US,
            "# %s,peakAccelG=%.4f,peakBrakeG=%.4f,peakLeftG=%.4f,peakRightG=%.4f,peakCombinedG=%.4f," +
                "totalClimbM=%.1f,totalDescentM=%.1f\n",
            prefix,
            meta.peakAccelG,
            meta.peakBrakeG,
            meta.peakLeftG,
            meta.peakRightG,
            meta.peakCombinedG,
            meta.totalClimbMeters,
            meta.totalDescentMeters
        )
    }

    /**
     * Builds a timestamped JSON telemetry export embedding exact Trip 1 and Trip 2 peak-hold
     * metadata alongside all downsampled 2-second records.
     */
    fun buildJson(
        samples: List<TelemetryLogSample>,
        trip1Meta: TelemetryTripPeakMetadata,
        trip2Meta: TelemetryTripPeakMetadata,
        scope: TelemetryExportScope = TelemetryExportScope.ALL,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String {
        val sampleArray = JSONArray()
        for (sample in samples) {
            sampleArray.put(
                JSONObject().apply {
                    put("timestamp", sample.timestamp)
                    put("timestampIsoUtc", formatIsoUtc(sample.timestamp))
                    put("avgLongitudinalG", sample.avgLongitudinalG)
                    put("peakLongitudinalG", sample.peakLongitudinalG)
                    put("avgLateralG", sample.avgLateralG)
                    put("peakLateralG", sample.peakLateralG)
                    val alt = sample.altitude
                    if (alt != null && alt.isFinite()) {
                        put("altitude", alt)
                    } else {
                        put("altitude", JSONObject.NULL)
                    }
                    put("tripSlot", sample.tripSlot.name)
                }
            )
        }

        val tripMetadataObj = JSONObject().apply {
            put(TelemetryTripMode.TRIP_1.name, trip1Meta.toJsonObject())
            put(TelemetryTripMode.TRIP_2.name, trip2Meta.toJsonObject())
        }

        return JSONObject().apply {
            put("generator", "RadarHUD")
            put("schemaVersion", 1)
            put("generatedAtMs", generatedAtMs)
            put("generatedAtUtc", formatIsoUtc(generatedAtMs))
            put("scope", scope.name)
            put("downsampleIntervalMs", TelemetryLogRepository.DOWNSAMPLE_INTERVAL_MS)
            put("altitudeUnit", "meters")
            put("sampleCount", samples.size)
            put("tripPeakMetadata", tripMetadataObj)
            put("samples", sampleArray)
        }.toString(2)
    }

    fun buildPayload(
        format: TelemetryExportFormat,
        samples: List<TelemetryLogSample>,
        trip1Meta: TelemetryTripPeakMetadata,
        trip2Meta: TelemetryTripPeakMetadata,
        scope: TelemetryExportScope = TelemetryExportScope.ALL,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String = when (format) {
        TelemetryExportFormat.CSV -> buildCsv(samples, trip1Meta, trip2Meta, scope, generatedAtMs)
        TelemetryExportFormat.JSON -> buildJson(samples, trip1Meta, trip2Meta, scope, generatedAtMs)
    }

    /**
     * Writes the export payload into `cacheDir/exports/` for `FileProvider`-backed sharing.
     */
    fun writeCacheExportFile(
        context: Context,
        scope: TelemetryExportScope,
        format: TelemetryExportFormat,
        content: String,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val dir = File(context.cacheDir, EXPORTS_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val file = File(dir, buildTimestampedFilename(scope, format, nowMs))
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    /**
     * Creates a zero-permission `Intent.ACTION_SEND` chooser backed by [FileProvider].
     */
    fun buildShareIntent(
        context: Context,
        file: File,
        scope: TelemetryExportScope,
        format: TelemetryExportFormat
    ): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(
                Intent.EXTRA_SUBJECT,
                "RadarHUD Telemetry ${format.label} (${scope.label})"
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share RadarHUD Telemetry (${format.label})").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * Writes exported CSV/JSON payload directly to a user-chosen Storage Access Framework URI
     * (`ACTION_CREATE_DOCUMENT`) without requiring any legacy storage permissions.
     */
    fun writeToSafUri(
        context: Context,
        uri: Uri,
        content: String
    ) {
        val stream = context.contentResolver.openOutputStream(uri, "wt")
            ?: context.contentResolver.openOutputStream(uri)
            ?: throw IOException("Unable to open destination document for writing")
        stream.use { output ->
            output.write(content.toByteArray(Charsets.UTF_8))
            output.flush()
        }
    }
}
