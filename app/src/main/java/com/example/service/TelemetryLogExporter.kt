package com.example.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.state.TelemetryTripMode
import com.example.state.TripSummary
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
     * Pure-JVM export preparation helper: filters [samples] for [scope] (applying the exact
     * `[nowMs - 86_400_000L, nowMs]` window for [TelemetryExportScope.LAST_24H]) and orders
     * samples **newest-first** (descending by `timestamp`).
     */
    fun prepareSamplesForExport(
        samples: List<TelemetryLogSample>,
        scope: TelemetryExportScope = TelemetryExportScope.ALL,
        nowMs: Long = System.currentTimeMillis()
    ): List<TelemetryLogSample> =
        TelemetryLogRepository.filterAndSortSamplesForExport(
            samples = samples,
            scope = scope,
            nowMs = nowMs
        )

    /**
     * Builds a timestamped CSV telemetry export preserving exact Trip 1 and Trip 2 peak-hold
     * metadata in comment headers plus 2-second downsampled rows ordered **newest-first**.
     */
    fun buildCsv(
        samples: List<TelemetryLogSample>,
        trip1Meta: TelemetryTripPeakMetadata,
        trip2Meta: TelemetryTripPeakMetadata,
        scope: TelemetryExportScope = TelemetryExportScope.ALL,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String {
        val orderedSamples = prepareSamplesForExport(
            samples = samples,
            scope = scope,
            nowMs = generatedAtMs
        )
        val sb = StringBuilder(orderedSamples.size * 84 + 512)
        sb.append("# RadarHUD Telemetry Export\n")
        sb.append(
            "# generatedAtUtc=${formatIsoUtc(generatedAtMs)},scope=${scope.name}," +
                "downsampleIntervalMs=${TelemetryLogRepository.DOWNSAMPLE_INTERVAL_MS}," +
                "sampleCount=${orderedSamples.size},altitudeUnit=meters\n"
        )
        val effectiveTrip1Meta = reconcileTripPeakMetadata(trip1Meta, orderedSamples, TelemetryTripMode.TRIP_1)
        val effectiveTrip2Meta = reconcileTripPeakMetadata(trip2Meta, orderedSamples, TelemetryTripMode.TRIP_2)
        sb.append(formatMetaCsvComment("trip1_peaks", effectiveTrip1Meta))
        sb.append(formatMetaCsvComment("trip2_peaks", effectiveTrip2Meta))
        sb.append("timestamp,timestampIsoUtc,avgLongitudinalG,peakLongitudinalG,avgLateralG,peakLateralG,altitude,tripSlot\n")

        for (sample in orderedSamples) {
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

    /**
     * Preserves exact 50 Hz persisted [meta] peaks while reconciling missing or zeroed climb,
     * descent, altitude bounds, or flattened directional peaks from chronological [samples] for
     * [slot] using hysteresis elevation accumulation. Always sorts [slot] samples ascending before
     * computing elevation deltas so newest-first export ordering never reverses climb/descent.
     */
    fun reconcileTripPeakMetadata(
        meta: TelemetryTripPeakMetadata,
        samples: List<TelemetryLogSample>,
        slot: TelemetryTripMode
    ): TelemetryTripPeakMetadata {
        val slotSamples = samples
            .filter { it.tripSlot == slot }
            .sortedBy { it.timestamp }
        if (slotSamples.isEmpty()) return meta

        var peakAccel = 0.0
        var peakBrake = 0.0
        var peakLeft = 0.0
        var peakRight = 0.0
        var peakCombined = 0.0
        var totalClimb = 0.0
        var totalDescent = 0.0
        var startAlt: Double? = null
        var prevAlt: Double? = null
        var prevAltTs = 0L
        var climbAnchorAlt: Double? = null
        var minAlt: Double? = null
        var maxAlt: Double? = null
        var altCount = 0

        for (sample in slotSamples) {
            val lon = sample.peakLongitudinalG.takeIf { it.isFinite() } ?: 0.0
            val lat = sample.peakLateralG.takeIf { it.isFinite() } ?: 0.0
            if (lon > 0.0) peakAccel = kotlin.math.max(peakAccel, lon)
            if (lon < 0.0) peakBrake = kotlin.math.max(peakBrake, -lon)
            if (lat < 0.0) peakLeft = kotlin.math.max(peakLeft, -lat)
            if (lat > 0.0) peakRight = kotlin.math.max(peakRight, lat)
            val combined = kotlin.math.hypot(lat, lon)
            if (combined.isFinite()) {
                peakCombined = kotlin.math.max(peakCombined, combined)
            }
            val alt = sample.altitude?.takeIf { it.isFinite() }
            if (alt != null) {
                if (startAlt == null) startAlt = alt
                minAlt = minAlt?.let { kotlin.math.min(it, alt) } ?: alt
                maxAlt = maxAlt?.let { kotlin.math.max(it, alt) } ?: alt
                val pAlt = prevAlt
                val dtMs = if (pAlt != null) (sample.timestamp - prevAltTs).coerceAtLeast(0L) else Long.MAX_VALUE
                val isImpossibleShortJump = pAlt != null &&
                    dtMs <= TelemetryGaugeTracker.GARAGE_EXIT_WINDOW_MS &&
                    kotlin.math.abs(alt - pAlt) > TelemetryGaugeTracker.GARAGE_EXIT_MAX_JUMP_METERS
                if (isImpossibleShortJump) {
                    climbAnchorAlt = alt
                } else {
                    val (creditedDelta, nextAnchor) = TelemetryGaugeTracker.accumulateHysteresisAltitudeDelta(
                        anchorAltitudeMeters = climbAnchorAlt,
                        currentAltitudeMeters = alt
                    )
                    if (creditedDelta > 0.0) {
                        totalClimb += creditedDelta
                    } else if (creditedDelta < 0.0) {
                        totalDescent += -creditedDelta
                    }
                    climbAnchorAlt = nextAnchor
                }
                prevAlt = alt
                prevAltTs = sample.timestamp
                altCount++
            }
        }
        val derived = TelemetryTripPeakMetadata(
            tripSlot = slot,
            peakAccelG = peakAccel,
            peakBrakeG = peakBrake,
            peakLeftG = peakLeft,
            peakRightG = peakRight,
            peakCombinedG = peakCombined,
            peakLateralG = kotlin.math.max(peakLeft, peakRight),
            startAltitudeMeters = startAlt,
            latestAltitudeMeters = prevAlt,
            minAltitudeMeters = minAlt,
            maxAltitudeMeters = maxAlt,
            totalClimbMeters = totalClimb,
            totalDescentMeters = totalDescent,
            gSampleCount = slotSamples.size,
            altSampleCount = altCount,
            lastUpdatedMs = slotSamples.last().timestamp,
            tripStartMs = slotSamples.first().timestamp
        )
        return TelemetryLogRepository.mergeTripPeakMetadata(
            primary = meta,
            secondary = derived
        )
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
     * metadata alongside all downsampled 2-second records ordered **newest-first**.
     */
    fun buildJson(
        samples: List<TelemetryLogSample>,
        trip1Meta: TelemetryTripPeakMetadata,
        trip2Meta: TelemetryTripPeakMetadata,
        scope: TelemetryExportScope = TelemetryExportScope.ALL,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String {
        val orderedSamples = prepareSamplesForExport(
            samples = samples,
            scope = scope,
            nowMs = generatedAtMs
        )
        val effectiveTrip1Meta = reconcileTripPeakMetadata(trip1Meta, orderedSamples, TelemetryTripMode.TRIP_1)
        val effectiveTrip2Meta = reconcileTripPeakMetadata(trip2Meta, orderedSamples, TelemetryTripMode.TRIP_2)
        val sampleArray = JSONArray()
        for (sample in orderedSamples) {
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
            put(TelemetryTripMode.TRIP_1.name, effectiveTrip1Meta.toJsonObject())
            put(TelemetryTripMode.TRIP_2.name, effectiveTrip2Meta.toJsonObject())
        }

        return JSONObject().apply {
            put("generator", "RadarHUD")
            put("schemaVersion", 1)
            put("generatedAtMs", generatedAtMs)
            put("generatedAtUtc", formatIsoUtc(generatedAtMs))
            put("scope", scope.name)
            put("downsampleIntervalMs", TelemetryLogRepository.DOWNSAMPLE_INTERVAL_MS)
            put("altitudeUnit", "meters")
            put("sampleCount", orderedSamples.size)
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

    fun buildTripExportFilename(
        trip: TripSummary,
        format: TelemetryExportFormat
    ): String {
        val stamp = FILE_TS_FORMATTER.format(Instant.ofEpochMilli(trip.endedAtMs.coerceAtLeast(0L)))
        val vehicleSlug = trip.displayVehicleName
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(24)
            .ifBlank { "trip" }
        return "radarhud_trip_${vehicleSlug}_${stamp}.${format.extension}"
    }

    fun buildTripCsv(
        trip: TripSummary,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String {
        fun escapeCsv(value: String): String {
            val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
            return if (needsQuotes) "\"${value.replace("\"", "\"\"")}\"" else value
        }

        val bandsSummary = trip.radarBandCounts.entries
            .filter { it.value > 0 }
            .sortedBy { it.key.ordinal }
            .joinToString(";") { "${it.key.displayName}:${it.value}" }

        val sb = StringBuilder(512)
        sb.append("# RadarHUD Trip Summary Export\n")
        sb.append("# generatedAtUtc=${formatIsoUtc(generatedAtMs)},schemaVersion=1\n")
        sb.append(
            "tripId,title,vehicleId,vehicleName,startedAtMs,startedAtUtc,endedAtMs,endedAtUtc," +
                "durationSeconds,distanceMiles,distanceKm,averageSpeedMph,averageSpeedKmh," +
                "maxSpeedMph,maxSpeedKmh,radarAlertsCount,speedTrapsCount,hazardAlertsCount," +
                "totalAlerts,radarBandBreakdown,peakCombinedG,peakLateralG,peakAccelG,peakBrakeG," +
                "elevationGainMeters,elevationLossMeters\n"
        )
        val distanceKm = trip.distanceMiles * 1.609344
        val avgKmh = trip.averageSpeedMph * 1.609344
        val maxKmh = trip.maxSpeedMph * 1.609344
        val title = trip.destinationName?.takeIf { it.isNotBlank() } ?: "Cruise Session"

        sb.append(escapeCsv(trip.id)).append(',')
        sb.append(escapeCsv(title)).append(',')
        sb.append(escapeCsv(trip.vehicleId.orEmpty())).append(',')
        sb.append(escapeCsv(trip.displayVehicleName)).append(',')
        sb.append(trip.startedAtMs).append(',')
        sb.append(formatIsoUtc(trip.startedAtMs)).append(',')
        sb.append(trip.endedAtMs).append(',')
        sb.append(formatIsoUtc(trip.endedAtMs)).append(',')
        sb.append(trip.durationSeconds).append(',')
        sb.append(String.format(Locale.US, "%.3f", trip.distanceMiles)).append(',')
        sb.append(String.format(Locale.US, "%.3f", distanceKm)).append(',')
        sb.append(String.format(Locale.US, "%.2f", trip.averageSpeedMph)).append(',')
        sb.append(String.format(Locale.US, "%.2f", avgKmh)).append(',')
        sb.append(String.format(Locale.US, "%.2f", trip.maxSpeedMph)).append(',')
        sb.append(String.format(Locale.US, "%.2f", maxKmh)).append(',')
        sb.append(trip.radarAlertsCount).append(',')
        sb.append(trip.speedTrapsCount).append(',')
        sb.append(trip.hazardAlertsCount).append(',')
        sb.append(trip.totalAlerts).append(',')
        sb.append(escapeCsv(bandsSummary)).append(',')
        sb.append(trip.peakCombinedG?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.3f", it) }.orEmpty()).append(',')
        sb.append(trip.peakLateralG?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.3f", it) }.orEmpty()).append(',')
        sb.append(trip.peakAccelG?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.3f", it) }.orEmpty()).append(',')
        sb.append(trip.peakBrakeG?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.3f", it) }.orEmpty()).append(',')
        sb.append(trip.elevationGainMeters?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.1f", it) }.orEmpty()).append(',')
        sb.append(trip.elevationLossMeters?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.1f", it) }.orEmpty()).append('\n')
        return sb.toString()
    }

    fun buildTripJson(
        trip: TripSummary,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String {
        val bandObj = JSONObject()
        trip.radarBandCounts.forEach { (band, count) ->
            if (count > 0) bandObj.put(band.name, count)
        }
        val telemetryObj = JSONObject().apply {
            put("peakCombinedG", trip.peakCombinedG?.takeIf { it.isFinite() } ?: JSONObject.NULL)
            put("peakLateralG", trip.peakLateralG?.takeIf { it.isFinite() } ?: JSONObject.NULL)
            put("peakAccelG", trip.peakAccelG?.takeIf { it.isFinite() } ?: JSONObject.NULL)
            put("peakBrakeG", trip.peakBrakeG?.takeIf { it.isFinite() } ?: JSONObject.NULL)
            put("elevationGainMeters", trip.elevationGainMeters?.takeIf { it.isFinite() } ?: JSONObject.NULL)
            put("elevationLossMeters", trip.elevationLossMeters?.takeIf { it.isFinite() } ?: JSONObject.NULL)
        }
        val tripObj = JSONObject().apply {
            put("id", trip.id)
            put("title", trip.destinationName?.takeIf { it.isNotBlank() } ?: "Cruise Session")
            put("vehicleId", trip.vehicleId ?: JSONObject.NULL)
            put("vehicleName", trip.displayVehicleName)
            put("startedAtMs", trip.startedAtMs)
            put("startedAtUtc", formatIsoUtc(trip.startedAtMs))
            put("endedAtMs", trip.endedAtMs)
            put("endedAtUtc", formatIsoUtc(trip.endedAtMs))
            put("durationSeconds", trip.durationSeconds)
            put("durationMinutes", trip.durationMinutes)
            put("distanceMiles", trip.distanceMiles)
            put("distanceKm", trip.distanceMiles * 1.609344)
            put("averageSpeedMph", trip.averageSpeedMph)
            put("averageSpeedKmh", trip.averageSpeedMph * 1.609344)
            put("maxSpeedMph", trip.maxSpeedMph)
            put("maxSpeedKmh", trip.maxSpeedMph * 1.609344)
            put(
                "alerts",
                JSONObject().apply {
                    put("radarAlertsCount", trip.radarAlertsCount)
                    put("speedTrapsCount", trip.speedTrapsCount)
                    put("hazardAlertsCount", trip.hazardAlertsCount)
                    put("totalAlerts", trip.totalAlerts)
                    put("radarBandCounts", bandObj)
                }
            )
            put("phase5Telemetry", telemetryObj)
        }
        return JSONObject().apply {
            put("generator", "RadarHUD")
            put("schemaVersion", 1)
            put("generatedAtMs", generatedAtMs)
            put("generatedAtUtc", formatIsoUtc(generatedAtMs))
            put("trip", tripObj)
        }.toString(2)
    }

    fun buildTripPayload(
        trip: TripSummary,
        format: TelemetryExportFormat,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String = when (format) {
        TelemetryExportFormat.CSV -> buildTripCsv(trip, generatedAtMs)
        TelemetryExportFormat.JSON -> buildTripJson(trip, generatedAtMs)
    }

    fun writeTripCacheExportFile(
        context: Context,
        trip: TripSummary,
        format: TelemetryExportFormat,
        content: String
    ): File {
        val dir = File(context.cacheDir, EXPORTS_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val file = File(dir, buildTripExportFilename(trip, format))
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    fun buildTripShareIntent(
        context: Context,
        file: File,
        trip: TripSummary,
        format: TelemetryExportFormat
    ): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        val title = trip.destinationName?.takeIf { it.isNotBlank() } ?: "Cruise Session"
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(
                Intent.EXTRA_SUBJECT,
                "RadarHUD Trip ${format.label}: $title (${trip.displayVehicleName})"
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share RadarHUD Trip (${format.label})").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
