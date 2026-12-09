package com.example.service

import android.content.Context
import android.util.Log
import com.example.state.RadarAppState
import com.example.state.UnidenConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Persisted entry in the 3-slot uncaught crash and navigation/HUD boundary exception ring buffer.
 */
data class CrashRingEntry(
    val timestampMs: Long,
    val source: String,
    val threadName: String,
    val activeRouteStepIndex: Int,
    val activeRouteStepCount: Int,
    val lastHudState: String,
    val exceptionSummary: String,
    val stackTrace: String
)

/**
 * Lightweight persisted 3-slot ring buffer stored in app-private storage (`filesDir`) that
 * captures uncaught thread crashes and caught navigation/HUD boundary exceptions alongside
 * active route step progress and the latest HUD state snapshot.
 */
object CrashRingBuffer {

    private const val TAG = "CrashRingBuffer"
    const val MAX_SLOTS: Int = 3
    private const val FILE_NAME = "radarhud_crash_ring_buffer.json"
    private const val MAX_STACK_TRACE_CHARS = 6_000

    private val lock = Any()
    private val installed = AtomicBoolean(false)

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var previousUncaughtHandler: Thread.UncaughtExceptionHandler? = null

    private val _entries = MutableStateFlow<List<CrashRingEntry>>(emptyList())
    val entries: StateFlow<List<CrashRingEntry>> = _entries.asStateFlow()

    /**
     * Initializes app-private persistence, hydrates previously stored crash slots, and installs
     * the global [Thread.UncaughtExceptionHandler] chain once per process.
     */
    fun install(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(lock) {
            val file = File(appContext.filesDir, FILE_NAME)
            storageFile = file
            _entries.value = loadFromDiskLocked(file)
        }
        if (installed.compareAndSet(false, true)) {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            previousUncaughtHandler = previous
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    recordInternal(
                        source = "UNCAUGHT_THREAD",
                        throwable = throwable,
                        threadName = thread.name,
                        extraContext = null
                    )
                }
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    /**
     * Records a caught navigation, Android Auto cluster, or HUD boundary exception into the
     * 3-slot persisted ring buffer without rethrowing.
     */
    fun recordBoundaryException(
        source: String,
        throwable: Throwable,
        extraContext: String? = null
    ) {
        runCatching {
            recordInternal(
                source = source,
                throwable = throwable,
                threadName = Thread.currentThread().name,
                extraContext = extraContext
            )
        }.onFailure { err ->
            Log.w(TAG, "Failed to record boundary exception: ${err.message}")
        }
    }

    /**
     * Clears all stored entries from memory and app-private storage.
     */
    fun clear() {
        synchronized(lock) {
            _entries.value = emptyList()
            storageFile?.let { file ->
                runCatching {
                    if (file.exists()) {
                        file.delete()
                    }
                }
            }
        }
    }

    /**
     * Formats all captured ring-buffer entries into a clipboard-ready diagnostic report.
     */
    fun formatCrashLogReport(snapshot: List<CrashRingEntry> = _entries.value): String {
        val tsFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        if (snapshot.isEmpty()) {
            return "=== RadarHUD Crash & Boundary Exception Ring Buffer (0/$MAX_SLOTS) ===\nNo crashes or boundary exceptions recorded."
        }
        return buildString {
            appendLine("=== RadarHUD Crash & Boundary Exception Ring Buffer (${snapshot.size}/$MAX_SLOTS) ===")
            snapshot.forEachIndexed { idx, entry ->
                val stepText = if (entry.activeRouteStepCount > 0) {
                    "${entry.activeRouteStepIndex + 1}/${entry.activeRouteStepCount}"
                } else {
                    "0/0 (Free-Drive)"
                }
                appendLine()
                appendLine("--- Slot #${idx + 1} [${entry.source}] ---")
                appendLine("Timestamp: ${tsFormatter.format(Date(entry.timestampMs))}")
                appendLine("Thread: ${entry.threadName}")
                appendLine("Route Step: $stepText")
                appendLine("Last HUD State: ${entry.lastHudState}")
                appendLine("Exception: ${entry.exceptionSummary}")
                appendLine("Stack Trace:")
                appendLine(entry.stackTrace)
            }
        }.trimEnd().let { ApiKeyVault.redactSecrets(it) }
    }

    private fun recordInternal(
        source: String,
        throwable: Throwable,
        threadName: String,
        extraContext: String?
    ) {
        val nowMs = System.currentTimeMillis()
        val plan = runCatching { RadarAppState.activeRoutePlan.value }.getOrNull()
        val stepCount = plan?.steps?.size ?: 0
        val stepIndex = if (stepCount > 0) {
            runCatching { RadarAppState.activeRouteStepIndex.value }.getOrDefault(0).coerceIn(0, stepCount - 1)
        } else {
            0
        }
        val hudState = ApiKeyVault.redactSecrets(buildHudStateSummary(extraContext))
        val summary = ApiKeyVault.redactSecrets(
            "${throwable::class.java.simpleName}: ${throwable.message.orEmpty().ifBlank { "no message" }}"
        )
        val stackText = ApiKeyVault.redactSecrets(formatStackTrace(throwable))

        val entry = CrashRingEntry(
            timestampMs = nowMs,
            source = source.ifBlank { "EXCEPTION" },
            threadName = threadName.ifBlank { "unknown" },
            activeRouteStepIndex = stepIndex,
            activeRouteStepCount = stepCount,
            lastHudState = hudState,
            exceptionSummary = summary,
            stackTrace = stackText
        )

        synchronized(lock) {
            val next = (listOf(entry) + _entries.value).take(MAX_SLOTS)
            _entries.value = next
            storageFile?.let { file -> persistToDiskLocked(file, next) }
        }
    }

    internal fun buildHudStateSummary(extraContext: String? = null): String {
        return runCatching {
            val dest = RadarAppState.activeDestination.value?.name
            val step = RadarAppState.navStepPreview.value
            val road = RadarAppState.currentRoadName.value
                ?: RadarAppState.freeDriveLocationInfo.value.streetName.takeIf { it.isNotBlank() }
                ?: "Unknown Road"
            val speedMph = RadarAppState.currentSpeedMph.value.roundToInt()
            val r8Label = when (val conn = RadarAppState.unidenConnectionState.value) {
                is UnidenConnectionState.Connected -> conn.deviceName
                is UnidenConnectionState.Connecting -> "Connecting"
                is UnidenConnectionState.Scanning -> "Scanning"
                is UnidenConnectionState.PairingRequired -> "PairReq"
                is UnidenConnectionState.Error -> "Error"
                UnidenConnectionState.Disconnected -> "NO R8"
            }
            val replayFlag = if (SelfModeDriveReplayEngine.isSyntheticReplayActive()) "REPLAY" else "LIVE"
            val modePart = if (dest != null) {
                val cue = step?.instruction?.take(36)?.ifBlank { step.roadName } ?: "Routing"
                val recalc = if (step?.isRecalculating == true) " [RECALC]" else ""
                "NAV($dest | $cue$recalc)"
            } else {
                "FREE-DRIVE"
            }
            val extraPart = extraContext?.trim()?.takeIf { it.isNotEmpty() }?.let { " | $it" }.orEmpty()
            "$replayFlag | $modePart | Road=$road | ${speedMph}mph | R8=$r8Label$extraPart"
        }.getOrElse {
            extraContext?.takeIf { it.isNotBlank() } ?: "HUD snapshot unavailable"
        }
    }

    private fun formatStackTrace(throwable: Throwable): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val raw = sw.toString().trim()
        return if (raw.length > MAX_STACK_TRACE_CHARS) {
            raw.take(MAX_STACK_TRACE_CHARS) + "\n... [truncated]"
        } else {
            raw
        }
    }

    private fun persistToDiskLocked(file: File, entries: List<CrashRingEntry>) {
        runCatching {
            val arr = JSONArray()
            entries.forEach { entry ->
                arr.put(
                    JSONObject().apply {
                        put("timestampMs", entry.timestampMs)
                        put("source", entry.source)
                        put("threadName", entry.threadName)
                        put("activeRouteStepIndex", entry.activeRouteStepIndex)
                        put("activeRouteStepCount", entry.activeRouteStepCount)
                        put("lastHudState", entry.lastHudState)
                        put("exceptionSummary", entry.exceptionSummary)
                        put("stackTrace", entry.stackTrace)
                    }
                )
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString())
                tmp.delete()
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed persisting crash ring buffer: ${err.message}")
        }
    }

    private fun loadFromDiskLocked(file: File): List<CrashRingEntry> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val raw = file.readText().trim()
            if (raw.isEmpty()) return emptyList()
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        CrashRingEntry(
                            timestampMs = obj.optLong("timestampMs", 0L),
                            source = obj.optString("source", "EXCEPTION"),
                            threadName = obj.optString("threadName", "unknown"),
                            activeRouteStepIndex = obj.optInt("activeRouteStepIndex", 0),
                            activeRouteStepCount = obj.optInt("activeRouteStepCount", 0),
                            lastHudState = obj.optString("lastHudState", ""),
                            exceptionSummary = obj.optString("exceptionSummary", ""),
                            stackTrace = obj.optString("stackTrace", "")
                        )
                    )
                }
            }.take(MAX_SLOTS)
        }.getOrDefault(emptyList())
    }
}
