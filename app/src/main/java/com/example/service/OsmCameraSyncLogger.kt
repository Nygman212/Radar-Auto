package com.example.service

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.TrafficCameraDbStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Snapshot of the disk-backed rolling OSM camera sync log size and entry count.
 */
data class OsmCameraSyncLogStats(
    val entryCount: Int = 0,
    val sizeBytes: Long = 0L,
    val exists: Boolean = false
) {
    fun formattedSizeKb(): String = String.format(Locale.US, "%.1f KB", sizeBytes / 1024.0)

    fun formatCompactStatus(): String {
        val unit = if (entryCount == 1) "entry" else "entries"
        return "$entryCount $unit • ${formattedSizeKb()}"
    }
}

/**
 * Disk-backed rolling UTF-8 activity logger for OpenStreetMap Overpass camera syncs.
 *
 * Persists single-line timestamped records at `filesDir/camera_logs/osm_camera_sync.log` with a
 * strict `1 MB` FIFO byte cap. All URLs, headers, and error details are scrubbed via
 * [ApiKeyVault.redactSecrets] and credential stripping so raw API keys and Bearer tokens are
 * never written to disk or exported.
 */
object OsmCameraSyncLogger {

    const val LOG_SUBDIR: String = "camera_logs"
    const val LOG_FILE_NAME: String = "osm_camera_sync.log"
    const val MAX_LOG_BYTES: Long = 1L * 1024L * 1024L
    const val EXPORTS_SUBDIR: String = "exports"
    const val LOG_MIME_TYPE: String = "text/plain"

    private const val LOG_TAG: String = "OsmCameraSyncLogger"
    private const val REDACTED_TOKEN: String = "[REDACTED]"
    private const val URL_USERINFO_SENTINEL: String = "RADARHUD_REDACTED_USERINFO"
    private val URL_USERINFO_REGEX = Regex("""(https?://)([^/@\s]+)@""", RegexOption.IGNORE_CASE)
    private val EXTRA_BEARER_REGEX = Regex("""(?i)(Bearer\s+)[^\s,;\]"]+""")
    private val EXTRA_QUERY_SECRET_REGEX =
        Regex("""(?i)([?&](?:api_?key|key|token|access_token|secret|password|auth)=)[^&\s"'<>]+""")
    private val LINE_BREAK_REGEX = Regex("""[\r\n]+""")

    private val ioLock = Any()

    @Volatile
    private var cachedAppContext: Context? = null

    @Volatile
    private var hasHydratedFromDisk: Boolean = false

    @Volatile
    private var lastObservedFileLength: Long = -1L

    @Volatile
    private var lastObservedFileModifiedMs: Long = -1L

    private val _stats = MutableStateFlow(OsmCameraSyncLogStats())
    val stats: StateFlow<OsmCameraSyncLogStats> = _stats.asStateFlow()

    fun cachedApplicationContext(): Context? = cachedAppContext

    /**
     * Captures the application [Context] in memory without performing disk I/O (safe on main thread).
     */
    fun bindApplicationContext(context: Context): Context = rememberAppContext(context)

    /**
     * Resolves the best available non-null application [Context], falling back to the cached
     * context when callers omit a local [Context] parameter.
     */
    fun resolveContext(context: Context?): Context? {
        return context?.let { rememberAppContext(it) } ?: cachedAppContext
    }

    private fun rememberAppContext(context: Context): Context {
        val appCtx = context.applicationContext ?: context
        cachedAppContext = appCtx
        return appCtx
    }

    private fun logStorageFailure(operation: String, err: Throwable) {
        val detail = sanitizeSingleLine(err.message.orEmpty()).ifBlank { "I/O error" }
        runCatching {
            Log.w(LOG_TAG, "OSM camera sync log $operation failed (${err.javaClass.simpleName}): $detail", err)
        }
        runCatching {
            RadarAppState.appendLog(
                "CAM-LOG",
                "OSM sync log $operation failed (${err.javaClass.simpleName}): $detail",
                isWarning = true
            )
        }
    }

    fun getLogFile(context: Context): File {
        val appCtx = rememberAppContext(context)
        val dir = File(appCtx.filesDir, LOG_SUBDIR)
        return File(dir, LOG_FILE_NAME)
    }

    fun init(context: Context): OsmCameraSyncLogStats = refreshStats(rememberAppContext(context))

    /**
     * Hydrates persisted sync log stats from disk if not yet hydrated on this process launch
     * or if the underlying log file's size/timestamp has changed on disk.
     */
    fun ensureInitialized(context: Context): OsmCameraSyncLogStats {
        val appCtx = rememberAppContext(context)
        synchronized(ioLock) {
            val file = getLogFile(appCtx)
            val diskExists = file.exists() && file.isFile
            val diskLen = if (diskExists) file.length().coerceAtLeast(0L) else 0L
            val diskMtime = if (diskExists) file.lastModified() else 0L
            if (hasHydratedFromDisk &&
                diskLen == lastObservedFileLength &&
                diskMtime == lastObservedFileModifiedMs
            ) {
                return _stats.value
            }
            val computed = computeStatsLocked(file)
            updateObservedDiskStateLocked(file, computed)
            return computed
        }
    }

    fun refreshStats(context: Context): OsmCameraSyncLogStats {
        val appCtx = rememberAppContext(context)
        synchronized(ioLock) {
            val file = getLogFile(appCtx)
            val computed = computeStatsLocked(file)
            updateObservedDiskStateLocked(file, computed)
            return computed
        }
    }

    private fun updateObservedDiskStateLocked(file: File, stats: OsmCameraSyncLogStats) {
        val diskExists = file.exists() && file.isFile
        lastObservedFileLength = if (diskExists) file.length().coerceAtLeast(0L) else 0L
        lastObservedFileModifiedMs = if (diskExists) file.lastModified() else 0L
        hasHydratedFromDisk = true
        _stats.value = stats
    }

    /**
     * Redacts embedded URL credentials (`user:pass@`), query secrets, and any active API keys
     * or Bearer tokens so logged URLs never leak sensitive data.
     */
    fun redactUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = trimmed.toHttpUrlOrNull()
        val credentialScrubbed = if (parsed != null && (parsed.username.isNotEmpty() || parsed.password.isNotEmpty())) {
            parsed.newBuilder()
                .username(URL_USERINFO_SENTINEL)
                .password("")
                .build()
                .toString()
                .replace("$URL_USERINFO_SENTINEL@", "$REDACTED_TOKEN@")
        } else {
            URL_USERINFO_REGEX.replace(trimmed, "$1$REDACTED_TOKEN@")
        }
        return sanitizeSingleLine(credentialScrubbed)
    }

    internal fun sanitizeSingleLine(raw: String): String {
        if (raw.isEmpty()) return ""
        val collapsed = LINE_BREAK_REGEX.replace(raw, " ").trim()
        val userinfoRedacted = URL_USERINFO_REGEX.replace(collapsed, "$1$REDACTED_TOKEN@")
        val vaultRedacted = ApiKeyVault.redactSecrets(userinfoRedacted)
        val bearerRedacted = EXTRA_BEARER_REGEX.replace(vaultRedacted, "$1$REDACTED_TOKEN")
        return EXTRA_QUERY_SECRET_REGEX.replace(bearerRedacted, "$1$REDACTED_TOKEN")
    }

    fun logSyncStart(
        context: Context,
        isWeeklyAutoRefresh: Boolean,
        radiusMiles: Int,
        centerSourceLabel: String,
        isCustomEndpoint: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val trigger = if (isWeeklyAutoRefresh) "WEEKLY_WIFI" else "MANUAL"
        val safeRadius = RadarHudSettings.normalizeCameraDownloadRadiusMi(radiusMiles)
        val source = sanitizeSingleLine(centerSourceLabel.ifBlank { "Unknown" })
        val endpointMode = if (isCustomEndpoint) "CUSTOM" else "DEFAULT_ROTATION"
        appendEntry(
            context = context,
            message = "START trigger=$trigger radius=${safeRadius}mi source=$source endpoint=$endpointMode",
            nowMs = nowMs
        )
    }

    fun logServerAttempt(
        context: Context,
        label: String,
        url: String,
        latencyMs: Long,
        httpStatusCode: Int?,
        failureReason: String?,
        overpassRemark: String?,
        succeeded: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val safeLabel = sanitizeSingleLine(label.ifBlank { "Server" })
        val safeUrl = redactUrl(url)
        val safeLatency = latencyMs.coerceAtLeast(0L)
        val statusPart = httpStatusCode?.let { "HTTP_$it" } ?: if (succeeded) "HTTP_200" else "NO_HTTP"
        val details = buildString {
            append("ATTEMPT server=$safeLabel url=$safeUrl latency=${safeLatency}ms status=$statusPart")
            if (succeeded) {
                append(" result=OK")
            } else {
                val safeErr = sanitizeSingleLine(failureReason.orEmpty()).ifBlank { "Failed" }
                append(" error=$safeErr")
            }
            val safeRemark = sanitizeSingleLine(overpassRemark.orEmpty())
            if (safeRemark.isNotBlank()) {
                append(" remark=\"${safeRemark.take(160)}\"")
            }
        }
        appendEntry(context = context, message = details, nowMs = nowMs)
    }

    fun logFailover(
        context: Context,
        fromLabel: String,
        toLabel: String,
        reason: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val safeFrom = sanitizeSingleLine(fromLabel)
        val safeTo = sanitizeSingleLine(toLabel)
        val safeReason = sanitizeSingleLine(reason).ifBlank { "Error" }
        appendEntry(
            context = context,
            message = "FAILOVER from=$safeFrom to=$safeTo reason=$safeReason",
            nowMs = nowMs
        )
    }

    fun logSyncSuccess(
        context: Context,
        speedCount: Int,
        redLightCount: Int,
        combinedCount: Int,
        totalCount: Int,
        mirrorLabel: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val safeLabel = sanitizeSingleLine(mirrorLabel.ifBlank { OverpassCameraClient.PRIMARY_LABEL })
        val comboSuffix = if (combinedCount > 0) " (Combo=$combinedCount)" else ""
        appendEntry(
            context = context,
            message = "SUCCESS: SC=$speedCount RLC=$redLightCount Total=$totalCount via $safeLabel$comboSuffix",
            nowMs = nowMs
        )
    }

    fun logSyncFailure(
        context: Context,
        cachedCount: Int,
        failureSummary: String?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val safeSummary = sanitizeSingleLine(failureSummary.orEmpty())
        val suffix = if (safeSummary.isNotBlank()) " ($safeSummary)" else ""
        appendEntry(
            context = context,
            message = "FAILED: kept $cachedCount cached cameras$suffix",
            nowMs = nowMs
        )
    }

    fun appendEntry(
        context: Context,
        message: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanMsg = sanitizeSingleLine(message)
        if (cleanMsg.isBlank()) return
        val timestamp = formatTimestamp(nowMs)
        val line = "[$timestamp] $cleanMsg\n"

        val appCtx = rememberAppContext(context)
        synchronized(ioLock) {
            runCatching {
                val file = getLogFile(appCtx)
                file.parentFile?.let { parent ->
                    if (!parent.exists()) {
                        parent.mkdirs()
                    }
                }
                FileOutputStream(file, true).use { fos ->
                    fos.write(line.toByteArray(Charsets.UTF_8))
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                enforceFifoCapLocked(file)
                val computed = computeStatsLocked(file)
                updateObservedDiskStateLocked(file, computed)
            }.onFailure { err ->
                logStorageFailure("append", err)
            }
        }
    }

    fun readLogContent(context: Context): String {
        synchronized(ioLock) {
            val file = getLogFile(context)
            if (!file.exists() || !file.isFile) return ""
            return runCatching {
                ApiKeyVault.redactSecrets(file.readText(Charsets.UTF_8))
            }.onFailure { err ->
                logStorageFailure("read", err)
            }.getOrDefault("")
        }
    }

    /**
     * Generates a timestamped `.txt` export file inside the existing `FileProvider` `exports/`
     * cache directory with a compact diagnostic header summary followed by the redacted rolling
     * sync log entries.
     */
    fun exportLogFile(
        context: Context,
        dbStatus: TrafficCameraDbStatus = RadarAppState.trafficCameraDbStatus.value,
        overpassEndpointUrl: String = RadarAppState.settings.value.overpassEndpointUrl,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val appCtx = rememberAppContext(context)
        val logStats: OsmCameraSyncLogStats
        val rawBody: String
        synchronized(ioLock) {
            val file = getLogFile(appCtx)
            logStats = computeStatsLocked(file)
            updateObservedDiskStateLocked(file, logStats)
            rawBody = if (file.exists() && file.isFile) {
                runCatching { file.readText(Charsets.UTF_8) }
                    .onFailure { err -> logStorageFailure("exportRead", err) }
                    .getOrDefault("")
            } else {
                ""
            }
        }

        val normalizedCustom = OverpassCameraClient.normalizeCustomEndpointUrl(overpassEndpointUrl)
        val endpointLabel = if (normalizedCustom != null) {
            "Custom (${redactUrl(normalizedCustom)})"
        } else {
            "Default (${OverpassCameraClient.OVERPASS_MIRRORS.joinToString(" -> ") { OverpassCameraClient.extractEndpointHost(it) ?: it }})"
        }
        val radiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(dbStatus.cameraDownloadRadiusMi)
        val lastUpdatedLabel = if (dbStatus.lastUpdatedMs > 0L) {
            formatTimestamp(dbStatus.lastUpdatedMs)
        } else {
            "Never"
        }

        val exportText = buildString {
            appendLine("=== RadarHUD OSM Camera Sync Activity Log ===")
            appendLine("Generated: ${formatTimestamp(nowMs)}")
            appendLine("App Version: v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
            appendLine("Endpoint: $endpointLabel")
            appendLine("Download Radius: ${radiusMi} mi | Weekly Wi-Fi: ${if (dbStatus.cameraWeeklyWifiAutoRefreshEnabled) "ON" else "OFF"}")
            appendLine("Cached Cameras: SC=${dbStatus.speedCameraCount} RLC=${dbStatus.redLightCameraCount} Combo=${dbStatus.combinedCameraCount} Total=${dbStatus.totalCameraCount} (Last Updated: $lastUpdatedLabel)")
            appendLine("Sync Log Stats: ${logStats.formatCompactStatus()} (Cap: 1.0 MB FIFO)")
            appendLine("---------------------------------------------")
            if (rawBody.isBlank()) {
                appendLine("(No OSM camera sync entries recorded yet.)")
            } else {
                append(rawBody)
                if (!rawBody.endsWith('\n')) {
                    appendLine()
                }
            }
        }.let { EXTRA_BEARER_REGEX.replace(ApiKeyVault.redactSecrets(it), "$1$REDACTED_TOKEN") }

        val exportDir = File(appCtx.cacheDir, EXPORTS_SUBDIR)
        if (!exportDir.exists()) {
            exportDir.mkdirs()
        }
        val stamp = formatFileStamp(nowMs)
        val outFile = File(exportDir, "osm_camera_sync_${stamp}.txt")
        FileOutputStream(outFile, false).use { fos ->
            fos.write(exportText.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        return outFile
    }

    /**
     * Builds an `Intent.ACTION_SEND` (`text/plain`) share chooser backed by the existing
     * `${applicationId}.fileprovider` authority.
     */
    fun buildShareLogIntent(context: Context, file: File): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = LOG_MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(LOG_MIME_TYPE))
            putExtra(Intent.EXTRA_SUBJECT, "RadarHUD OSM Camera Sync Log (${file.name})")
            clipData = ClipData(file.name, arrayOf(LOG_MIME_TYPE), ClipData.Item(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share OSM Camera Sync Log").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * Deletes ONLY the rolling OSM sync log file (`osm_camera_sync.log`).
     * Never clears cached OSM/WzSabre cameras or `lastUpdatedMs`.
     */
    fun clearLog(context: Context): OsmCameraSyncLogStats {
        synchronized(ioLock) {
            val file = getLogFile(context)
            runCatching {
                if (file.exists() && !file.delete()) {
                    logStorageFailure("clear", IllegalStateException("File.delete() returned false"))
                }
            }.onFailure { err ->
                logStorageFailure("clear", err)
            }
            val cleared = OsmCameraSyncLogStats(entryCount = 0, sizeBytes = 0L, exists = false)
            updateObservedDiskStateLocked(file, cleared)
            return cleared
        }
    }

    private fun writeBytesDurablyLocked(target: File, data: ByteArray) {
        FileOutputStream(target, false).use { fos ->
            fos.write(data)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
    }

    private fun enforceFifoCapLocked(file: File) {
        if (!file.exists() || file.length() <= MAX_LOG_BYTES) return
        val bytes = runCatching { file.readBytes() }
            .onFailure { err -> logStorageFailure("fifoRead", err) }
            .getOrNull() ?: return
        if (bytes.size <= MAX_LOG_BYTES) return
        val excess = bytes.size - MAX_LOG_BYTES.toInt()
        var cutIndex = excess
        while (cutIndex < bytes.size && bytes[cutIndex] != '\n'.code.toByte()) {
            cutIndex++
        }
        val startOffset = if (cutIndex < bytes.size) cutIndex + 1 else excess
        val remaining = if (startOffset in 0 until bytes.size) {
            bytes.copyOfRange(startOffset, bytes.size)
        } else {
            ByteArray(0)
        }
        val tempFile = File(file.parentFile, "$LOG_FILE_NAME.tmp")
        runCatching {
            writeBytesDurablyLocked(tempFile, remaining)
            if (!tempFile.renameTo(file)) {
                writeBytesDurablyLocked(file, remaining)
                tempFile.delete()
            }
        }.onFailure { err ->
            logStorageFailure("fifoTruncate", err)
            runCatching { tempFile.delete() }.onFailure { delErr ->
                logStorageFailure("fifoTempCleanup", delErr)
            }
            runCatching { writeBytesDurablyLocked(file, remaining) }.onFailure { fallbackErr ->
                logStorageFailure("fifoFallbackWrite", fallbackErr)
            }
        }
    }

    private fun computeStatsLocked(file: File): OsmCameraSyncLogStats {
        if (!file.exists() || !file.isFile) {
            return OsmCameraSyncLogStats(entryCount = 0, sizeBytes = 0L, exists = false)
        }
        val sizeBytes = file.length().coerceAtLeast(0L)
        if (sizeBytes == 0L) {
            return OsmCameraSyncLogStats(entryCount = 0, sizeBytes = 0L, exists = true)
        }
        val lineCount = runCatching {
            file.bufferedReader(Charsets.UTF_8).useLines { seq ->
                seq.count { it.isNotBlank() }
            }
        }.onFailure { err ->
            logStorageFailure("computeStats", err)
        }.getOrDefault(0)
        return OsmCameraSyncLogStats(
            entryCount = lineCount,
            sizeBytes = sizeBytes,
            exists = true
        )
    }

    private fun formatTimestamp(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(epochMs))

    private fun formatFileStamp(epochMs: Long): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(epochMs))
}
