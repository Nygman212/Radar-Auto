package com.example.service

import android.content.Context
import com.example.state.TelemetryGaugeBucket
import com.example.state.TelemetryTripMode
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Compact ~2-second downsampled telemetry record persisted to app-private rotating log segments.
 * Preserves both window averages and signed window peaks alongside locked altitude and trip slot.
 */
data class TelemetryLogSample(
    val timestamp: Long,
    val avgLongitudinalG: Double,
    val peakLongitudinalG: Double,
    val avgLateralG: Double,
    val peakLateralG: Double,
    val altitude: Double?,
    val tripSlot: TelemetryTripMode
) {
    fun toJsonLine(): String {
        val obj = JSONObject()
        obj.put("timestamp", timestamp)
        obj.put("avgLongitudinalG", round4(avgLongitudinalG))
        obj.put("peakLongitudinalG", round4(peakLongitudinalG))
        obj.put("avgLateralG", round4(avgLateralG))
        obj.put("peakLateralG", round4(peakLateralG))
        if (altitude != null && altitude.isFinite()) {
            obj.put("altitude", round2(altitude))
        } else {
            obj.put("altitude", JSONObject.NULL)
        }
        obj.put("tripSlot", tripSlot.name)
        return obj.toString()
    }

    companion object {
        private fun round4(value: Double): Double {
            if (!value.isFinite()) return 0.0
            return (value * 10_000.0).roundToLong() / 10_000.0
        }

        private fun round2(value: Double): Double {
            if (!value.isFinite()) return 0.0
            return (value * 100.0).roundToLong() / 100.0
        }

        fun fromJsonLine(line: String): TelemetryLogSample? {
            if (line.isBlank()) return null
            return runCatching {
                val obj = JSONObject(line)
                val ts = obj.optLong("timestamp", -1L)
                if (ts < 0L) return null
                val alt = if (obj.has("altitude") && !obj.isNull("altitude")) {
                    obj.optDouble("altitude").takeIf { it.isFinite() }
                } else {
                    null
                }
                val slot = TelemetryTripMode.fromStorageName(obj.optString("tripSlot", ""))
                TelemetryLogSample(
                    timestamp = ts,
                    avgLongitudinalG = obj.optDouble("avgLongitudinalG", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    peakLongitudinalG = obj.optDouble("peakLongitudinalG", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    avgLateralG = obj.optDouble("avgLateralG", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    peakLateralG = obj.optDouble("peakLateralG", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    altitude = alt,
                    tripSlot = slot
                )
            }.getOrNull()
        }
    }
}

/**
 * Exact persisted peak-hold & elevation metadata for Trip 1 and Trip 2 so 2-second averaging
 * and app restarts never flatten short peak G-force events.
 */
data class TelemetryTripPeakMetadata(
    val tripSlot: TelemetryTripMode,
    val peakAccelG: Double = 0.0,
    val peakBrakeG: Double = 0.0,
    val peakLeftG: Double = 0.0,
    val peakRightG: Double = 0.0,
    val peakCombinedG: Double = 0.0,
    val peakLateralG: Double = 0.0,
    val startAltitudeMeters: Double? = null,
    val latestAltitudeMeters: Double? = null,
    val minAltitudeMeters: Double? = null,
    val maxAltitudeMeters: Double? = null,
    val totalClimbMeters: Double = 0.0,
    val totalDescentMeters: Double = 0.0,
    val gSampleCount: Int = 0,
    val altSampleCount: Int = 0,
    val lastUpdatedMs: Long = 0L,
    val tripStartMs: Long = 0L
) {
    val hasData: Boolean
        get() = gSampleCount > 0 || altSampleCount > 0 || peakCombinedG > 0.0 ||
            peakAccelG > 0.0 || peakBrakeG > 0.0 || peakLeftG > 0.0 || peakRightG > 0.0 ||
            totalClimbMeters > 0.0 || totalDescentMeters > 0.0 ||
            minAltitudeMeters != null || maxAltitudeMeters != null

    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("tripSlot", tripSlot.name)
        put("peakAccelG", peakAccelG)
        put("peakBrakeG", peakBrakeG)
        put("peakLeftG", peakLeftG)
        put("peakRightG", peakRightG)
        put("peakCombinedG", peakCombinedG)
        put("peakLateralG", peakLateralG)
        if (startAltitudeMeters != null && startAltitudeMeters.isFinite()) {
            put("startAltitudeMeters", startAltitudeMeters)
        }
        if (latestAltitudeMeters != null && latestAltitudeMeters.isFinite()) {
            put("latestAltitudeMeters", latestAltitudeMeters)
        }
        if (minAltitudeMeters != null && minAltitudeMeters.isFinite()) {
            put("minAltitudeMeters", minAltitudeMeters)
        }
        if (maxAltitudeMeters != null && maxAltitudeMeters.isFinite()) {
            put("maxAltitudeMeters", maxAltitudeMeters)
        }
        put("totalClimbMeters", totalClimbMeters)
        put("totalDescentMeters", totalDescentMeters)
        put("gSampleCount", gSampleCount)
        put("altSampleCount", altSampleCount)
        put("lastUpdatedMs", lastUpdatedMs)
        if (tripStartMs > 0L) {
            put("tripStartMs", tripStartMs)
        }
    }

    fun toBucket(existingProfile: List<Float> = emptyList()): TelemetryGaugeBucket = TelemetryGaugeBucket(
        peakCombinedG = peakCombinedG,
        peakLateralG = max(peakLateralG, max(peakLeftG, peakRightG)),
        peakLeftG = peakLeftG,
        peakRightG = peakRightG,
        peakAccelG = peakAccelG,
        peakBrakeG = peakBrakeG,
        startAltitudeMeters = startAltitudeMeters,
        latestAltitudeMeters = latestAltitudeMeters,
        minAltitudeMeters = minAltitudeMeters,
        maxAltitudeMeters = maxAltitudeMeters,
        totalClimbMeters = totalClimbMeters,
        totalDescentMeters = totalDescentMeters,
        elevationProfileMeters = existingProfile,
        gSampleCount = gSampleCount,
        altSampleCount = altSampleCount,
        lastUpdatedMs = lastUpdatedMs
    )

    companion object {
        fun fromBucket(
            slot: TelemetryTripMode,
            bucket: TelemetryGaugeBucket,
            tripStartMs: Long = 0L
        ): TelemetryTripPeakMetadata = TelemetryTripPeakMetadata(
            tripSlot = slot,
            peakAccelG = bucket.peakAccelG,
            peakBrakeG = bucket.peakBrakeG,
            peakLeftG = bucket.peakLeftG,
            peakRightG = bucket.peakRightG,
            peakCombinedG = bucket.peakCombinedG,
            peakLateralG = max(bucket.peakLateralG, max(bucket.peakLeftG, bucket.peakRightG)),
            startAltitudeMeters = bucket.startAltitudeMeters,
            latestAltitudeMeters = bucket.latestAltitudeMeters,
            minAltitudeMeters = bucket.minAltitudeMeters,
            maxAltitudeMeters = bucket.maxAltitudeMeters,
            totalClimbMeters = bucket.totalClimbMeters,
            totalDescentMeters = bucket.totalDescentMeters,
            gSampleCount = bucket.gSampleCount,
            altSampleCount = bucket.altSampleCount,
            lastUpdatedMs = bucket.lastUpdatedMs,
            tripStartMs = tripStartMs.coerceAtLeast(0L)
        )

        fun fromJsonObject(slot: TelemetryTripMode, obj: JSONObject?): TelemetryTripPeakMetadata {
            if (obj == null) return TelemetryTripPeakMetadata(tripSlot = slot)
            val peakLat = obj.optDouble("peakLateralG", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val peakLeft = obj.optDouble("peakLeftG", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val peakRight = obj.optDouble("peakRightG", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            return TelemetryTripPeakMetadata(
                tripSlot = slot,
                peakAccelG = obj.optDouble("peakAccelG", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                peakBrakeG = obj.optDouble("peakBrakeG", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                peakLeftG = peakLeft,
                peakRightG = peakRight,
                peakCombinedG = obj.optDouble("peakCombinedG", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                peakLateralG = max(peakLat, max(peakLeft, peakRight)),
                startAltitudeMeters = obj.optDouble("startAltitudeMeters").takeIf {
                    obj.has("startAltitudeMeters") && !obj.isNull("startAltitudeMeters") && it.isFinite()
                },
                latestAltitudeMeters = obj.optDouble("latestAltitudeMeters").takeIf {
                    obj.has("latestAltitudeMeters") && !obj.isNull("latestAltitudeMeters") && it.isFinite()
                },
                minAltitudeMeters = obj.optDouble("minAltitudeMeters").takeIf {
                    obj.has("minAltitudeMeters") && !obj.isNull("minAltitudeMeters") && it.isFinite()
                },
                maxAltitudeMeters = obj.optDouble("maxAltitudeMeters").takeIf {
                    obj.has("maxAltitudeMeters") && !obj.isNull("maxAltitudeMeters") && it.isFinite()
                },
                totalClimbMeters = obj.optDouble("totalClimbMeters", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                totalDescentMeters = obj.optDouble("totalDescentMeters", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                gSampleCount = obj.optInt("gSampleCount", 0).coerceAtLeast(0),
                altSampleCount = obj.optInt("altSampleCount", 0).coerceAtLeast(0),
                lastUpdatedMs = obj.optLong("lastUpdatedMs", 0L).coerceAtLeast(0L),
                tripStartMs = obj.optLong("tripStartMs", 0L).coerceAtLeast(0L)
            )
        }
    }
}

/**
 * Chronological boundaries mapping retained telemetry samples to active (`TRIP_1`), previous
 * completed (`TRIP_2`), and older archived (`LIVE`) trip windows across rollovers and restarts.
 */
data class TelemetryTripSlotWindows(
    val trip1StartMs: Long = 0L,
    val trip2StartMs: Long = 0L,
    val trip2EndMs: Long = 0L,
    val pendingRollover: Boolean = false
) {
    val hasActiveWindows: Boolean
        get() = trip1StartMs > 0L || (trip2StartMs > 0L && trip2EndMs >= trip2StartMs)

    fun resolveTripSlot(sampleTimestampMs: Long, storedSlot: TelemetryTripMode): TelemetryTripMode {
        if (!hasActiveWindows) return storedSlot
        if (trip1StartMs > 0L && sampleTimestampMs >= trip1StartMs) {
            return TelemetryTripMode.TRIP_1
        }
        if (trip2StartMs > 0L && trip2EndMs >= trip2StartMs &&
            sampleTimestampMs in trip2StartMs..trip2EndMs
        ) {
            return TelemetryTripMode.TRIP_2
        }
        return TelemetryTripMode.LIVE
    }

    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("trip1StartMs", trip1StartMs.coerceAtLeast(0L))
        put("trip2StartMs", trip2StartMs.coerceAtLeast(0L))
        put("trip2EndMs", trip2EndMs.coerceAtLeast(0L))
        put("pendingRollover", pendingRollover)
    }

    companion object {
        fun fromJsonObject(obj: JSONObject?): TelemetryTripSlotWindows {
            if (obj == null) return TelemetryTripSlotWindows()
            return TelemetryTripSlotWindows(
                trip1StartMs = obj.optLong("trip1StartMs", 0L).coerceAtLeast(0L),
                trip2StartMs = obj.optLong("trip2StartMs", 0L).coerceAtLeast(0L),
                trip2EndMs = obj.optLong("trip2EndMs", 0L).coerceAtLeast(0L),
                pendingRollover = obj.optBoolean("pendingRollover", false)
            )
        }
    }
}

data class TelemetryTripPeakState(
    val trip1: TelemetryTripPeakMetadata = TelemetryTripPeakMetadata(TelemetryTripMode.TRIP_1),
    val trip2: TelemetryTripPeakMetadata = TelemetryTripPeakMetadata(TelemetryTripMode.TRIP_2),
    val windows: TelemetryTripSlotWindows = TelemetryTripSlotWindows()
)

enum class TelemetryExportScope(
    val label: String,
    val fileSlug: String
) {
    ALL("All", "all"),
    LAST_24H("Last 24h", "last24h"),
    LIVE("Live", "live"),
    TRIP_1("Trip 1", "trip1"),
    TRIP_2("Trip 2", "trip2");

    fun matches(slot: TelemetryTripMode): Boolean = when (this) {
        ALL, LAST_24H -> true
        LIVE -> slot == TelemetryTripMode.LIVE
        TRIP_1 -> slot == TelemetryTripMode.TRIP_1
        TRIP_2 -> slot == TelemetryTripMode.TRIP_2
    }

    fun matchesSample(
        sample: TelemetryLogSample,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = when (this) {
        ALL -> true
        LAST_24H -> isWithinLast24Hours(sample.timestamp, nowMs)
        LIVE -> sample.tripSlot == TelemetryTripMode.LIVE
        TRIP_1 -> sample.tripSlot == TelemetryTripMode.TRIP_1
        TRIP_2 -> sample.tripSlot == TelemetryTripMode.TRIP_2
    }

    companion object {
        const val LAST_24H_WINDOW_MS: Long = 86_400_000L

        fun isWithinLast24Hours(sampleTimestampMs: Long, nowMs: Long): Boolean {
            val windowStartMs = (nowMs - LAST_24H_WINDOW_MS).coerceAtLeast(0L)
            return sampleTimestampMs in windowStartMs..nowMs
        }
    }
}

enum class TelemetryExportFormat(
    val extension: String,
    val mimeType: String,
    val label: String
) {
    CSV(extension = "csv", mimeType = "text/csv", label = "CSV"),
    JSON(extension = "json", mimeType = "application/json", label = "JSON")
}

/**
 * Snapshot of current app-private telemetry log disk footprint against the strict 25 MB FIFO cap.
 */
data class TelemetryLogStorageStats(
    val usedBytes: Long = 0L,
    val maxBytes: Long = TelemetryLogRepository.MAX_STORAGE_BYTES,
    val segmentCount: Int = 0,
    val sampleCount: Long = 0L,
    val prunedSegmentCount: Int = 0,
    val lastPrunedAtMs: Long = 0L
) {
    val usageFraction: Float
        get() = if (maxBytes <= 0L) 0f else (usedBytes.toFloat() / maxBytes.toFloat()).coerceIn(0f, 1f)

    fun formatUsedSpace(): String {
        return when {
            usedBytes >= 1_048_576L -> String.format(Locale.US, "%.2f MB", usedBytes / 1_048_576.0)
            usedBytes >= 1_024L -> String.format(Locale.US, "%.1f KB", usedBytes / 1_024.0)
            else -> "$usedBytes B"
        }
    }

    fun formatMaxSpace(): String = String.format(Locale.US, "%.0f MB", maxBytes / 1_048_576.0)

    fun formatCompactSummary(): String =
        "${formatUsedSpace()} / ${formatMaxSpace()} • $sampleCount samples"
}

/**
 * App-private rotating segment store for ~2-second downsampled telemetry records and exact
 * Trip 1 / Trip 2 peak-hold metadata.
 *
 * Guarantees:
 * - Zero legacy storage permissions: stores exclusively under `context.filesDir/telemetry_logs`.
 * - Non-blocking live recording: `enqueueSample` dispatches onto a dedicated single-thread I/O
 *   executor so 50 Hz sensor callbacks and 60 fps gauge rendering never stall on disk I/O.
 * - Strict `25 MB` FIFO (oldest-first) cap: rotates compact `.jsonl` segment files and deletes the
 *   oldest segments first whenever total retained bytes exceed [maxStorageBytes].
 * - Exact Trip 1 / Trip 2 peak-hold persistence: mirrors max accel, max braking, max left G, and
 *   max right G in `trip_peaks_meta.json` using atomic temp-file replacement.
 */
class TelemetryLogRepository(
    private val baseDir: File,
    val maxStorageBytes: Long = MAX_STORAGE_BYTES,
    val maxSegmentBytes: Long = DEFAULT_SEGMENT_BYTES,
    private val onStatsChanged: ((TelemetryLogStorageStats) -> Unit)? = null
) {
    constructor(
        context: Context,
        onStatsChanged: ((TelemetryLogStorageStats) -> Unit)? = null
    ) : this(
        baseDir = File(context.applicationContext.filesDir, LOG_SUBDIR),
        onStatsChanged = onStatsChanged
    )

    private val ioLock = Any()
    private val segmentSeq = AtomicLong(0L)
    private val writerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "RadarHudTelemetryLogWriter").apply { isDaemon = true }
    }

    @Volatile
    private var cachedStats: TelemetryLogStorageStats = TelemetryLogStorageStats(maxBytes = maxStorageBytes)
    private var totalPrunedSegments: Int = 0
    private var lastPrunedAtMs: Long = 0L
    private var cachedSampleCount: Long = -1L

    /**
     * Non-blocking fire-and-forget enqueue for live 2-second downsampled telemetry samples.
     */
    fun enqueueSample(sample: TelemetryLogSample) {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        runCatching {
            writerExecutor.execute {
                runCatching { appendSampleSync(sample) }
            }
        }
    }

    /**
     * Non-blocking fire-and-forget persistence of exact Trip 1 and Trip 2 peak-hold metadata
     * plus chronological trip-slot boundaries.
     */
    fun enqueueTripPeakMetadata(
        trip1: TelemetryGaugeBucket,
        trip2: TelemetryGaugeBucket,
        windows: TelemetryTripSlotWindows? = null
    ) {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        val meta1 = TelemetryTripPeakMetadata.fromBucket(
            slot = TelemetryTripMode.TRIP_1,
            bucket = trip1,
            tripStartMs = windows?.trip1StartMs ?: 0L
        )
        val meta2 = TelemetryTripPeakMetadata.fromBucket(
            slot = TelemetryTripMode.TRIP_2,
            bucket = trip2,
            tripStartMs = windows?.trip2StartMs ?: 0L
        )
        runCatching {
            writerExecutor.execute {
                runCatching { saveTripPeakMetadataSync(meta1, meta2, windows) }
            }
        }
    }

    /**
     * Waits for all queued async writes to drain (used during graceful shutdown or before export).
     */
    fun flushPendingWrites() {
        val future: Future<*>? = runCatching { writerExecutor.submit {} }.getOrNull()
        runCatching { future?.get() }
    }

    fun shutdown() {
        flushPendingWrites()
        runCatching { writerExecutor.shutdown() }
    }

    /**
     * Appends a single ~2-second downsampled sample synchronously, rotating segments and enforcing
     * the strict oldest-first FIFO storage cap.
     */
    fun appendSampleSync(sample: TelemetryLogSample): TelemetryLogStorageStats =
        appendSamplesSync(listOf(sample))

    /**
     * Appends a batch of ~2-second downsampled samples synchronously with strict FIFO pruning.
     */
    fun appendSamplesSync(samples: List<TelemetryLogSample>): TelemetryLogStorageStats {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return cachedStats
        }
        if (samples.isEmpty()) return refreshStatsSync()
        val stats = synchronized(ioLock) {
            ensureDir()
            if (cachedSampleCount < 0L) {
                cachedSampleCount = countAllSegmentLinesLocked()
            }

            var activeSegment = resolveWritableSegmentLocked(samples.first().timestamp)
            var activeLength = activeSegment.length()

            var out = FileOutputStream(activeSegment, true)
            try {
                for (sample in samples) {
                    val bytes = (sample.toJsonLine() + "\n").toByteArray(Charsets.UTF_8)
                    if (activeLength > 0L && activeLength + bytes.size > maxSegmentBytes) {
                        out.flush()
                        out.close()
                        activeSegment = createNewSegmentFileLocked(sample.timestamp)
                        activeLength = 0L
                        out = FileOutputStream(activeSegment, true)
                    }
                    out.write(bytes)
                    activeLength += bytes.size
                    cachedSampleCount++
                }
                out.flush()
            } finally {
                runCatching { out.close() }
            }

            enforceFifoCapLocked(System.currentTimeMillis())
            computeStatsLocked()
        }
        publishStats(stats)
        return stats
    }

    /**
     * Atomically writes exact Trip 1 & Trip 2 peak-hold metadata sidecar (`trip_peaks_meta.json`)
     * along with chronological trip-slot boundaries for accurate `TRIP_1` / `TRIP_2` rollover exports.
     */
    fun saveTripPeakMetadataSync(
        trip1: TelemetryTripPeakMetadata,
        trip2: TelemetryTripPeakMetadata,
        windows: TelemetryTripSlotWindows? = null
    ) {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        val stats = synchronized(ioLock) {
            ensureDir()
            val effectiveWindows = windows ?: loadTripPeakStateLocked().windows
            val root = JSONObject().apply {
                put("schemaVersion", 2)
                put("updatedAtMs", System.currentTimeMillis())
                put("trip1", trip1.toJsonObject())
                put("trip2", trip2.toJsonObject())
                put("windows", effectiveWindows.toJsonObject())
            }
            val metaFile = File(baseDir, META_FILE_NAME)
            val tmpFile = File(baseDir, "$META_FILE_NAME.tmp")
            tmpFile.writeText(root.toString(), Charsets.UTF_8)
            if (!tmpFile.renameTo(metaFile)) {
                metaFile.writeText(root.toString(), Charsets.UTF_8)
                runCatching { tmpFile.delete() }
            }
            enforceFifoCapLocked(System.currentTimeMillis())
            computeStatsLocked()
        }
        publishStats(stats)
    }

    /**
     * Loads persisted Trip 1 / Trip 2 peak-hold metadata alongside chronological trip-slot windows.
     */
    fun loadTripPeakStateSync(): TelemetryTripPeakState = synchronized(ioLock) {
        loadTripPeakStateLocked()
    }

    /**
     * Loads persisted exact Trip 1 and Trip 2 peak-hold metadata from `trip_peaks_meta.json`.
     */
    fun loadTripPeakMetadataSync(): Pair<TelemetryTripPeakMetadata, TelemetryTripPeakMetadata> {
        val state = loadTripPeakStateSync()
        return state.trip1 to state.trip2
    }

    private fun loadTripPeakStateLocked(): TelemetryTripPeakState {
        val metaFile = File(baseDir, META_FILE_NAME)
        if (!metaFile.exists() || metaFile.length() <= 0L) {
            return TelemetryTripPeakState()
        }
        return runCatching {
            val root = JSONObject(metaFile.readText(Charsets.UTF_8))
            val t1 = TelemetryTripPeakMetadata.fromJsonObject(
                TelemetryTripMode.TRIP_1,
                root.optJSONObject("trip1")
            )
            val t2 = TelemetryTripPeakMetadata.fromJsonObject(
                TelemetryTripMode.TRIP_2,
                root.optJSONObject("trip2")
            )
            val windows = TelemetryTripSlotWindows.fromJsonObject(root.optJSONObject("windows"))
            TelemetryTripPeakState(trip1 = t1, trip2 = t2, windows = windows)
        }.getOrDefault(TelemetryTripPeakState())
    }

    /**
     * Reads all retained ~2-second telemetry samples in chronological order matching [scope],
     * remapping sample `tripSlot` values cleanly against persisted `TRIP_1` / `TRIP_2` rollover
     * windows when active.
     */
    fun readSamplesSync(
        scope: TelemetryExportScope = TelemetryExportScope.ALL,
        nowMs: Long = System.currentTimeMillis()
    ): List<TelemetryLogSample> {
        flushPendingWrites()
        return synchronized(ioLock) {
            val segments = listSegmentsOldestFirstLocked()
            if (segments.isEmpty()) return@synchronized emptyList()
            val windows = loadTripPeakStateLocked().windows
            val results = ArrayList<TelemetryLogSample>(256)
            for (segment in segments) {
                runCatching {
                    BufferedReader(InputStreamReader(FileInputStream(segment), Charsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            val parsed = TelemetryLogSample.fromJsonLine(line)
                            if (parsed != null) {
                                val resolvedSlot = windows.resolveTripSlot(parsed.timestamp, parsed.tripSlot)
                                val normalizedSample = if (resolvedSlot != parsed.tripSlot) {
                                    parsed.copy(tripSlot = resolvedSlot)
                                } else {
                                    parsed
                                }
                                val include = when {
                                    scope == TelemetryExportScope.LAST_24H ->
                                        TelemetryExportScope.isWithinLast24Hours(normalizedSample.timestamp, nowMs)
                                    scope == TelemetryExportScope.LIVE &&
                                        windows.hasActiveWindows &&
                                        windows.trip1StartMs > 0L -> {
                                        resolvedSlot == TelemetryTripMode.TRIP_1
                                    }
                                    else -> scope.matches(resolvedSlot)
                                }
                                if (include) {
                                    results.add(
                                        if (scope == TelemetryExportScope.LIVE &&
                                            windows.hasActiveWindows &&
                                            windows.trip1StartMs > 0L
                                        ) {
                                            normalizedSample.copy(tripSlot = TelemetryTripMode.LIVE)
                                        } else {
                                            normalizedSample
                                        }
                                    )
                                }
                            }
                            line = reader.readLine()
                        }
                    }
                }
            }
            results
        }
    }

    fun getCachedStats(): TelemetryLogStorageStats = cachedStats

    fun refreshStatsSync(): TelemetryLogStorageStats {
        val stats = synchronized(ioLock) {
            if (!baseDir.exists()) {
                cachedSampleCount = 0L
                TelemetryLogStorageStats(
                    usedBytes = 0L,
                    maxBytes = maxStorageBytes,
                    segmentCount = 0,
                    sampleCount = 0L,
                    prunedSegmentCount = totalPrunedSegments,
                    lastPrunedAtMs = lastPrunedAtMs
                )
            } else {
                if (cachedSampleCount < 0L) {
                    cachedSampleCount = countAllSegmentLinesLocked()
                }
                computeStatsLocked()
            }
        }
        publishStats(stats)
        return stats
    }

    fun listSegmentFilesSync(): List<File> = synchronized(ioLock) {
        listSegmentsOldestFirstLocked()
    }

    private fun ensureDir() {
        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
    }

    private fun listSegmentsOldestFirstLocked(): List<File> {
        val files = baseDir.listFiles { file ->
            file.isFile && file.name.startsWith(SEGMENT_PREFIX) && file.name.endsWith(SEGMENT_SUFFIX)
        } ?: return emptyList()
        return files.sortedBy { it.name }
    }

    private fun resolveWritableSegmentLocked(timestampMs: Long): File {
        val existing = listSegmentsOldestFirstLocked()
        val newest = existing.lastOrNull()
        if (newest != null && newest.length() < maxSegmentBytes) {
            return newest
        }
        return createNewSegmentFileLocked(timestampMs)
    }

    private fun createNewSegmentFileLocked(timestampMs: Long): File {
        val safeTs = timestampMs.coerceAtLeast(0L)
        val seq = segmentSeq.incrementAndGet() % 10_000L
        var candidate = File(
            baseDir,
            String.format(Locale.US, "%s%016d_%04d%s", SEGMENT_PREFIX, safeTs, seq, SEGMENT_SUFFIX)
        )
        var collisionBump = 0
        while (candidate.exists() && collisionBump < 1_000) {
            collisionBump++
            val bumpedSeq = (seq + collisionBump) % 10_000L
            candidate = File(
                baseDir,
                String.format(Locale.US, "%s%016d_%04d%s", SEGMENT_PREFIX, safeTs, bumpedSeq, SEGMENT_SUFFIX)
            )
        }
        return candidate
    }

    /**
     * Enforces the strict oldest-first FIFO storage cap (`maxStorageBytes`, default 25 MB).
     * Deletes oldest `.jsonl` segments first; if a single remaining segment still exceeds the cap,
     * trims oldest lines from its head so retained disk usage never breaches the cap.
     */
    private fun enforceFifoCapLocked(nowMs: Long) {
        val metaBytes = File(baseDir, META_FILE_NAME).takeIf { it.exists() }?.length() ?: 0L
        val segments = listSegmentsOldestFirstLocked().toMutableList()
        var totalBytes = metaBytes + segments.sumOf { it.length() }
        if (totalBytes <= maxStorageBytes) return

        var prunedAny = false
        while (totalBytes > maxStorageBytes && segments.size > 1) {
            val oldest = segments.removeAt(0)
            val oldestLen = oldest.length()
            val removedLines = countLinesInFile(oldest)
            if (oldest.delete()) {
                totalBytes -= oldestLen
                cachedSampleCount = (cachedSampleCount - removedLines).coerceAtLeast(0L)
                totalPrunedSegments++
                prunedAny = true
            } else {
                break
            }
        }

        // Single-segment overflow safety: drop oldest lines from head so cap holds strictly
        val remaining = segments.firstOrNull()
        if (totalBytes > maxStorageBytes && remaining != null) {
            val allowedForSegment = (maxStorageBytes - metaBytes).coerceAtLeast(0L)
            trimOldestLinesLocked(remaining, allowedForSegment)
            cachedSampleCount = countAllSegmentLinesLocked()
            totalPrunedSegments++
            prunedAny = true
        }

        if (prunedAny) {
            lastPrunedAtMs = nowMs
        }
    }

    private fun trimOldestLinesLocked(segment: File, maxBytesForSegment: Long) {
        val lines = runCatching { segment.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
        if (lines.isEmpty()) return
        val keptReversed = ArrayList<String>(lines.size)
        var accBytes = 0L
        for (i in lines.lastIndex downTo 0) {
            val line = lines[i]
            val lineBytes = line.toByteArray(Charsets.UTF_8).size + 1L
            if (accBytes + lineBytes > maxBytesForSegment && keptReversed.isNotEmpty()) {
                break
            }
            if (lineBytes <= maxBytesForSegment) {
                keptReversed.add(line)
                accBytes += lineBytes
            }
        }
        keptReversed.reverse()
        val tmp = File(baseDir, "${segment.name}.trim")
        FileOutputStream(tmp, false).use { fos ->
            for (line in keptReversed) {
                fos.write((line + "\n").toByteArray(Charsets.UTF_8))
            }
            fos.flush()
        }
        if (!tmp.renameTo(segment)) {
            segment.writeText(
                if (keptReversed.isEmpty()) "" else keptReversed.joinToString("\n") + "\n",
                Charsets.UTF_8
            )
            runCatching { tmp.delete() }
        }
    }

    private fun computeStatsLocked(): TelemetryLogStorageStats {
        val segments = listSegmentsOldestFirstLocked()
        val metaBytes = File(baseDir, META_FILE_NAME).takeIf { it.exists() }?.length() ?: 0L
        val used = metaBytes + segments.sumOf { it.length() }
        val count = if (cachedSampleCount >= 0L) cachedSampleCount else countAllSegmentLinesLocked().also {
            cachedSampleCount = it
        }
        return TelemetryLogStorageStats(
            usedBytes = used,
            maxBytes = maxStorageBytes,
            segmentCount = segments.size,
            sampleCount = count,
            prunedSegmentCount = totalPrunedSegments,
            lastPrunedAtMs = lastPrunedAtMs
        )
    }

    private fun countAllSegmentLinesLocked(): Long {
        var total = 0L
        for (segment in listSegmentsOldestFirstLocked()) {
            total += countLinesInFile(segment)
        }
        return total
    }

    private fun countLinesInFile(file: File): Long {
        if (!file.exists() || file.length() <= 0L) return 0L
        return runCatching {
            var lines = 0L
            BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8)).use { reader ->
                while (reader.readLine() != null) {
                    lines++
                }
            }
            lines
        }.getOrDefault(0L)
    }

    private fun publishStats(stats: TelemetryLogStorageStats) {
        cachedStats = stats
        onStatsChanged?.invoke(stats)
    }

    companion object {
        const val LOG_SUBDIR: String = "telemetry_logs"
        const val MAX_STORAGE_BYTES: Long = 25L * 1024L * 1024L // 25 MB strict FIFO cap
        const val DEFAULT_SEGMENT_BYTES: Long = 256L * 1024L    // 256 KB per rotating segment
        const val DOWNSAMPLE_INTERVAL_MS: Long = 2_000L
        const val LAST_24H_WINDOW_MS: Long = TelemetryExportScope.LAST_24H_WINDOW_MS
        private const val SEGMENT_PREFIX = "seg_"
        private const val SEGMENT_SUFFIX = ".jsonl"
        private const val META_FILE_NAME = "trip_peaks_meta.json"

        /**
         * Pure-JVM scope filter preserving input chronological order.
         * For [TelemetryExportScope.LAST_24H], retains samples within `[nowMs - 86_400_000L, nowMs]`.
         */
        fun filterSamplesByScope(
            samples: List<TelemetryLogSample>,
            scope: TelemetryExportScope,
            nowMs: Long = System.currentTimeMillis()
        ): List<TelemetryLogSample> = samples.filter { scope.matchesSample(it, nowMs) }

        /**
         * Pure-JVM export filter + sort helper: filters [samples] for [scope] (including the exact
         * `[nowMs - 86_400_000L, nowMs]` window for [TelemetryExportScope.LAST_24H]) and returns
         * samples ordered **newest-first** (descending by `timestamp`).
         */
        fun filterAndSortSamplesForExport(
            samples: List<TelemetryLogSample>,
            scope: TelemetryExportScope = TelemetryExportScope.ALL,
            nowMs: Long = System.currentTimeMillis()
        ): List<TelemetryLogSample> =
            samples.filter { scope.matchesSample(it, nowMs) }
                .sortedByDescending { it.timestamp }

        /**
         * Pure-JVM max-preserving merge for two [TelemetryTripPeakMetadata] records of the same
         * trip slot so an empty or partial restart snapshot never flattens persisted climb/descent
         * or 4-way G-force peaks, while honoring strictly newer explicit resets (`tripStartMs`).
         */
        fun mergeTripPeakMetadata(
            primary: TelemetryTripPeakMetadata,
            secondary: TelemetryTripPeakMetadata
        ): TelemetryTripPeakMetadata {
            if (secondary.tripStartMs > 0L && primary.lastUpdatedMs in 1L until secondary.tripStartMs) {
                return secondary
            }
            if (primary.tripStartMs > 0L && secondary.lastUpdatedMs in 1L until primary.tripStartMs) {
                return primary
            }
            if (!primary.hasData && !secondary.hasData) {
                return if (secondary.tripStartMs > primary.tripStartMs) secondary else primary
            }
            if (!primary.hasData) return secondary
            if (!secondary.hasData) return primary

            val mergedLeft = max(primary.peakLeftG, secondary.peakLeftG)
            val mergedRight = max(primary.peakRightG, secondary.peakRightG)
            val mergedLateral = max(max(primary.peakLateralG, secondary.peakLateralG), max(mergedLeft, mergedRight))
            return primary.copy(
                peakAccelG = max(primary.peakAccelG, secondary.peakAccelG),
                peakBrakeG = max(primary.peakBrakeG, secondary.peakBrakeG),
                peakLeftG = mergedLeft,
                peakRightG = mergedRight,
                peakCombinedG = max(primary.peakCombinedG, secondary.peakCombinedG),
                peakLateralG = mergedLateral,
                startAltitudeMeters = primary.startAltitudeMeters ?: secondary.startAltitudeMeters,
                latestAltitudeMeters = if (secondary.lastUpdatedMs > primary.lastUpdatedMs) {
                    secondary.latestAltitudeMeters ?: primary.latestAltitudeMeters
                } else {
                    primary.latestAltitudeMeters ?: secondary.latestAltitudeMeters
                },
                minAltitudeMeters = listOfNotNull(primary.minAltitudeMeters, secondary.minAltitudeMeters).minOrNull(),
                maxAltitudeMeters = listOfNotNull(primary.maxAltitudeMeters, secondary.maxAltitudeMeters).maxOrNull(),
                totalClimbMeters = max(primary.totalClimbMeters, secondary.totalClimbMeters),
                totalDescentMeters = max(primary.totalDescentMeters, secondary.totalDescentMeters),
                gSampleCount = max(primary.gSampleCount, secondary.gSampleCount),
                altSampleCount = max(primary.altSampleCount, secondary.altSampleCount),
                lastUpdatedMs = max(primary.lastUpdatedMs, secondary.lastUpdatedMs),
                tripStartMs = when {
                    primary.tripStartMs > 0L && secondary.tripStartMs > 0L ->
                        max(primary.tripStartMs, secondary.tripStartMs)
                    primary.tripStartMs > 0L -> primary.tripStartMs
                    else -> secondary.tripStartMs
                }
            )
        }
    }
}
