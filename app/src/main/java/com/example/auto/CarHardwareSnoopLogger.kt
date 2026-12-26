package com.example.auto

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.Uri
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.hardware.common.CarUnit
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.info.Accelerometer
import androidx.car.app.hardware.info.CarHardwareLocation
import androidx.car.app.hardware.info.Compass
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.hardware.info.EnergyProfile
import androidx.car.app.hardware.info.Gyroscope
import androidx.car.app.hardware.info.Mileage
import androidx.car.app.hardware.info.Model
import androidx.car.app.hardware.info.Speed
import androidx.car.app.hardware.info.TollCard
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.RadarAppState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * All Android Auto [androidx.car.app.hardware.info.CarInfo] and
 * [androidx.car.app.hardware.info.CarSensors] channels tracked by [CarHardwareSnoopLogger].
 */
enum class CarHardwareChannel(
    val wireTag: String,
    val displayName: String,
    val isHighRateImu: Boolean = false
) {
    MODEL("MODEL", "Model"),
    ENERGY_PROFILE("ENERGY_PROFILE", "EnergyProfile"),
    ENERGY_LEVEL("ENERGY_LEVEL", "EnergyLevel"),
    SPEED("SPEED", "Speed"),
    MILEAGE("MILEAGE", "Mileage"),
    TOLL_CARD("TOLL_CARD", "TollCard"),
    CAR_HARDWARE_LOCATION("CAR_LOC", "CarHardwareLocation"),
    ACCELEROMETER("ACCEL", "Accelerometer", isHighRateImu = true),
    GYROSCOPE("GYRO", "Gyroscope", isHighRateImu = true),
    COMPASS("COMPASS", "Compass", isHighRateImu = true)
}

/**
 * Normalized availability / status classification for a [CarHardwareChannel].
 */
enum class CarHardwareChannelStatus(val wireCode: String) {
    UNKNOWN("STATUS_UNKNOWN"),
    SUCCESS("STATUS_SUCCESS"),
    UNIMPLEMENTED("STATUS_UNIMPLEMENTED"),
    UNAVAILABLE("STATUS_UNAVAILABLE"),
    DENIED("DENIED"),
    ERROR("ERROR")
}

/**
 * Live diagnostic availability snapshot for a single [CarHardwareChannel].
 */
data class CarHardwareChannelSnapshot(
    val channel: CarHardwareChannel,
    val status: CarHardwareChannelStatus = CarHardwareChannelStatus.UNKNOWN,
    val lastValueSummary: String = "--",
    val lastUpdatedMs: Long = 0L,
    val sampleCount: Long = 0L,
    val throttledCount: Long = 0L,
    val lastError: String? = null
)

/**
 * Thread-safe, disk-backed 10 MB FIFO diagnostic snoop logger for Android Auto `CarHardwareManager`
 * (`CarInfo` + `CarSensors`) callbacks.
 *
 * Persistence architecture:
 * - Stored under `context.filesDir/car_hardware_logs/` so captures survive app restarts and
 *   vehicle disconnects.
 * - Uses a dual-segment FIFO ring (`car_hardware_snoop.log` active <= 5 MB +
 *   `car_hardware_snoop.log.1` rollover <= 5 MB) enforcing a strict `<= 10.0 MB` total disk cap.
 * - High-rate IMU channels (`Accelerometer`, `Gyroscope`, `Compass`) are rate-throttled per channel
 *   while immediately logging any status transition and reporting dropped sample counts.
 * - Exports stream chronologically (`.1` -> active) through an 8 KB `ByteArray` buffer directly
 *   from `InputStream -> OutputStream`, keeping export heap overhead strictly under 64 KB even at
 *   the full 10 MB cap.
 */
object CarHardwareSnoopLogger {

    private const val TAG = "CarHardwareSnoop"

    const val LOG_DIR_NAME: String = "car_hardware_logs"
    const val ACTIVE_LOG_FILE_NAME: String = "car_hardware_snoop.log"
    const val ROLLOVER_LOG_FILE_NAME: String = "car_hardware_snoop.log.1"
    const val EXPORTS_SUBDIR: String = "exports"
    const val LOG_MIME_TYPE: String = "text/plain"

    /** Strict per-segment cap (5 MB active + 5 MB `.1` rollover = 10.0 MB total cap). */
    const val SEGMENT_MAX_BYTES: Long = 5L * 1_048_576L
    const val MAX_TOTAL_BYTES: Long = SEGMENT_MAX_BYTES * 2L // 10.0 MB strict ceiling

    /** Fixed 8 KB copy buffer for O(1) heap streaming export (< 64 KB total export overhead). */
    const val STREAM_BUFFER_BYTES: Int = 8 * 1_024

    /** Default per-channel minimum interval for high-rate IMU callbacks (4 Hz max per channel). */
    const val DEFAULT_IMU_MIN_INTERVAL_MS: Long = 250L
    private const val MIN_IMU_INTERVAL_MS: Long = 50L

    private const val PERIODIC_FLUSH_LINE_THRESHOLD: Int = 16
    private const val PERIODIC_FLUSH_INTERVAL_MS: Long = 2_000L
    private const val MAX_PENDING_UNBOUND_LINES: Int = 512

    internal const val SNOOP_PREFS_NAME: String = "radarhud_car_hardware_snoop_prefs"
    internal const val PREF_KEY_HAS_EXPLICIT_CHOICE: String = "car_hardware_snoop_has_explicit_choice"
    internal const val PREF_KEY_EXPLICIT_ENABLED: String = "car_hardware_snoop_explicit_enabled"
    internal const val PREF_KEY_DIAGNOSTICS_UNLOCKED: String = "car_hardware_snoop_diagnostics_unlocked"

    const val PERMISSION_CAR_SPEED: String = "com.google.android.gms.permission.CAR_SPEED"
    const val PERMISSION_CAR_FUEL: String = "com.google.android.gms.permission.CAR_FUEL"
    const val PERMISSION_CAR_MILEAGE: String = "com.google.android.gms.permission.CAR_MILEAGE"

    private val TRACKED_PERMISSIONS: List<String> = listOf(
        PERMISSION_CAR_SPEED,
        PERMISSION_CAR_FUEL,
        PERMISSION_CAR_MILEAGE,
        Manifest.permission.ACCESS_FINE_LOCATION
    )

    private val FILE_TS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US).withZone(ZoneOffset.UTC)

    private val LINE_TS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).withZone(ZoneId.systemDefault())

    private val diskLock = Any()
    private val throttleLock = Any()
    private val pendingLines = ArrayDeque<ByteArray>()
    private var pendingBytesEstimate: Long = 0L

    private val diskExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "RadarHudCarHwSnoopDisk").apply { isDaemon = true }
    }

    private val lastImuLoggedAtMs = HashMap<CarHardwareChannel, Long>(4)
    private val lastImuStatus = HashMap<CarHardwareChannel, CarHardwareChannelStatus>(4)
    private val suppressedImuSamples = HashMap<CarHardwareChannel, Long>(4)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var logDir: File? = null

    @Volatile
    private var lastDiskFlushAtMs: Long = 0L

    @Volatile
    private var flushScheduled: Boolean = false

    @Volatile
    private var imuMinIntervalMs: Long = DEFAULT_IMU_MIN_INTERVAL_MS

    @Volatile
    private var lastLoggedViewportGeometryKey: String? = null

    private val sessionRecordCounter = AtomicLong(0L)

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _bufferUsedBytes = MutableStateFlow(0L)
    val bufferUsedBytes: StateFlow<Long> = _bufferUsedBytes.asStateFlow()

    private val _totalRecordsLogged = MutableStateFlow(0L)
    val totalRecordsLogged: StateFlow<Long> = _totalRecordsLogged.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    private val _lastDarkMode = MutableStateFlow<Boolean?>(null)
    val lastDarkMode: StateFlow<Boolean?> = _lastDarkMode.asStateFlow()

    private val _permissionStates = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val permissionStates: StateFlow<Map<String, Boolean>> = _permissionStates.asStateFlow()

    private val _channelStates = MutableStateFlow(defaultChannelStateMap())
    val channelStates: StateFlow<Map<CarHardwareChannel, CarHardwareChannelSnapshot>> =
        _channelStates.asStateFlow()

    private fun defaultChannelStateMap(): Map<CarHardwareChannel, CarHardwareChannelSnapshot> =
        CarHardwareChannel.entries.associateWith { channel ->
            CarHardwareChannelSnapshot(channel = channel)
        }

    /**
     * Pure-JVM resolver for effective CarHardware snoop state:
     * - Honors an explicit user toggle ([explicitUserChoice] != null) across restarts/updates.
     * - Otherwise defaults to `true` whenever [diagnosticsUnlocked] is `true`.
     */
    fun resolveEffectiveSnoopEnabled(
        explicitUserChoice: Boolean?,
        diagnosticsUnlocked: Boolean
    ): Boolean = explicitUserChoice ?: diagnosticsUnlocked

    private fun readPersistedExplicitChoice(ctx: Context): Boolean? {
        val prefs = ctx.getSharedPreferences(SNOOP_PREFS_NAME, Context.MODE_PRIVATE)
        return if (prefs.getBoolean(PREF_KEY_HAS_EXPLICIT_CHOICE, false)) {
            prefs.getBoolean(PREF_KEY_EXPLICIT_ENABLED, false)
        } else {
            null
        }
    }

    private fun readEffectiveDiagnosticsUnlocked(ctx: Context): Boolean {
        val prefs = ctx.getSharedPreferences(SNOOP_PREFS_NAME, Context.MODE_PRIVATE)
        val persistedUnlocked = prefs.getBoolean(PREF_KEY_DIAGNOSTICS_UNLOCKED, false)
        val liveUnlocked = runCatching {
            com.example.state.RadarAppState.settings.value.diagnosticsUnlocked
        }.getOrDefault(false)
        return persistedUnlocked || liveUnlocked
    }

    /**
     * Binds `context.filesDir/car_hardware_logs/`, restores persisted snoop enablement (defaulting
     * to `true` when Diagnostics is unlocked unless explicitly toggled OFF), enforces the 10 MB
     * segment ceiling on existing files, and refreshes live [bufferUsedBytes] and [permissionStates].
     */
    fun init(context: Context, initialEnabled: Boolean? = null) {
        val ctx = context.applicationContext ?: context
        appContext = ctx
        RadarAppState.bindAppContext(ctx)
        if (initialEnabled != null) {
            _enabled.value = initialEnabled
        } else {
            val explicitChoice = runCatching { readPersistedExplicitChoice(ctx) }.getOrNull()
            val diagnosticsUnlocked = runCatching { readEffectiveDiagnosticsUnlocked(ctx) }.getOrDefault(false)
            _enabled.value = resolveEffectiveSnoopEnabled(
                explicitUserChoice = explicitChoice,
                diagnosticsUnlocked = diagnosticsUnlocked
            )
        }
        val expectedDir = File(ctx.filesDir, LOG_DIR_NAME)
        synchronized(diskLock) {
            if (logDir?.absolutePath != expectedDir.absolutePath) {
                logDir = expectedDir
            }
            if (!expectedDir.exists()) {
                expectedDir.mkdirs()
            }
            enforceExistingSegmentCapsLocked(expectedDir)
            refreshBufferUsedBytesLocked(expectedDir)
        }
        _permissionStates.value = snapshotPermissions(ctx)
        if (pendingLines.isNotEmpty()) {
            scheduleFlushLockedOrAsync()
        }
    }

    fun isEnabled(): Boolean = _enabled.value

    fun setEnabled(enabled: Boolean) {
        _enabled.value = enabled
        if (!enabled) {
            scheduleFlushAsync()
        }
    }

    /**
     * Persists an explicit user ON/OFF toggle from Diagnostics so it survives process restarts
     * and app updates while immediately updating live capture state.
     */
    fun setUserEnabled(context: Context? = appContext, enabled: Boolean) {
        val ctx = (context ?: appContext)?.let { it.applicationContext ?: it }
        if (ctx != null) {
            appContext = ctx
            runCatching {
                ctx.getSharedPreferences(SNOOP_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(PREF_KEY_HAS_EXPLICIT_CHOICE, true)
                    .putBoolean(PREF_KEY_EXPLICIT_ENABLED, enabled)
                    .apply()
            }
        }
        setEnabled(enabled)
    }

    /**
     * Synchronizes `diagnosticsUnlocked` (and any DataStore-migrated explicit user choice) into
     * fast synchronous preferences and enables snoop logging by default when Diagnostics is
     * unlocked and no explicit OFF override was set by the user.
     */
    fun syncDiagnosticsUnlocked(
        context: Context? = appContext,
        diagnosticsUnlocked: Boolean,
        explicitUserChoiceFromStore: Boolean? = null
    ) {
        val ctx = (context ?: appContext)?.let { it.applicationContext ?: it }
        var explicitChoice: Boolean? = explicitUserChoiceFromStore
        if (ctx != null) {
            appContext = ctx
            runCatching {
                val prefs = ctx.getSharedPreferences(SNOOP_PREFS_NAME, Context.MODE_PRIVATE)
                val hasLocalExplicit = prefs.getBoolean(PREF_KEY_HAS_EXPLICIT_CHOICE, false)
                val editor = prefs.edit()
                    .putBoolean(PREF_KEY_DIAGNOSTICS_UNLOCKED, diagnosticsUnlocked)
                if (!hasLocalExplicit && explicitUserChoiceFromStore != null) {
                    editor.putBoolean(PREF_KEY_HAS_EXPLICIT_CHOICE, true)
                    editor.putBoolean(PREF_KEY_EXPLICIT_ENABLED, explicitUserChoiceFromStore)
                }
                editor.apply()
                explicitChoice = if (hasLocalExplicit) {
                    prefs.getBoolean(PREF_KEY_EXPLICIT_ENABLED, false)
                } else {
                    explicitUserChoiceFromStore
                }
            }
        }
        val effective = resolveEffectiveSnoopEnabled(
            explicitUserChoice = explicitChoice,
            diagnosticsUnlocked = diagnosticsUnlocked
        )
        if (_enabled.value != effective) {
            setEnabled(effective)
        }
    }

    fun toggleEnabled(): Boolean {
        val next = !_enabled.value
        setUserEnabled(appContext, next)
        return next
    }

    fun getImuThrottleIntervalMs(): Long = imuMinIntervalMs

    fun setImuThrottleIntervalMs(intervalMs: Long) {
        imuMinIntervalMs = intervalMs.coerceAtLeast(MIN_IMU_INTERVAL_MS)
    }

    fun getLogDirectory(context: Context? = null): File? {
        if (context != null) init(context)
        return synchronized(diskLock) { ensureLogDirLocked(context ?: appContext) }
    }

    fun getActiveLogFile(context: Context? = null): File? {
        val dir = getLogDirectory(context) ?: return null
        return File(dir, ACTIVE_LOG_FILE_NAME)
    }

    fun getRolloverLogFile(context: Context? = null): File? {
        val dir = getLogDirectory(context) ?: return null
        return File(dir, ROLLOVER_LOG_FILE_NAME)
    }

    fun hasPersistedData(context: Context? = null): Boolean {
        if (context != null) init(context)
        flushToDiskNow()
        return synchronized(diskLock) {
            val dir = ensureLogDirLocked(context ?: appContext) ?: return false
            totalDiskBytesLocked(dir) > 0L
        }
    }

    fun formatUsedSpace(bytes: Long = _bufferUsedBytes.value): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1_048_576L -> String.format(Locale.US, "%.2f MB", safe / 1_048_576.0)
            safe >= 1_024L -> String.format(Locale.US, "%.1f KB", safe / 1_024.0)
            else -> "$safe B"
        }
    }

    fun formatMaxSpace(): String =
        String.format(Locale.US, "%.0f MB", MAX_TOTAL_BYTES / 1_048_576.0)

    fun formatRingSummary(usedBytes: Long = _bufferUsedBytes.value): String {
        val clamped = usedBytes.coerceIn(0L, MAX_TOTAL_BYTES)
        val activeChannels = _channelStates.value.values.count {
            it.status == CarHardwareChannelStatus.SUCCESS
        }
        return "${formatUsedSpace(clamped)} / ${formatMaxSpace()} FIFO • $activeChannels/${CarHardwareChannel.entries.size} live"
    }

    /**
     * Checks grant state for Android Auto CarHardware permissions (`CAR_SPEED`, `CAR_FUEL`,
     * `CAR_MILEAGE`) and `ACCESS_FINE_LOCATION`.
     */
    fun snapshotPermissions(context: Context): Map<String, Boolean> {
        val result = LinkedHashMap<String, Boolean>(TRACKED_PERMISSIONS.size)
        for (perm in TRACKED_PERMISSIONS) {
            val granted = runCatching {
                ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            result[perm] = granted
        }
        return result
    }

    /**
     * Opens a new CarHardware snoop session directly from a [CarContext], capturing
     * `CarContext.isDarkMode`, `carAppApiLevel`, and current CarHardware permission states.
     */
    fun startSession(
        carContext: CarContext,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val isDark = runCatching { carContext.isDarkMode }.getOrDefault(false)
        val apiLevel = runCatching { carContext.carAppApiLevel }.getOrNull()
        return startSession(
            context = carContext,
            isDarkMode = isDark,
            carAppApiLevel = apiLevel,
            nowMs = nowMs
        )
    }

    /**
     * Opens a timestamped CarHardware snoop session and writes a structured session header
     * containing the session ID, dark/headlight mode, Car App API level, and permission grants.
     */
    fun startSession(
        context: Context,
        isDarkMode: Boolean,
        carAppApiLevel: Int? = null,
        extraPermissions: Map<String, Boolean> = emptyMap(),
        nowMs: Long = System.currentTimeMillis()
    ): String {
        init(context)
        val perms = LinkedHashMap(snapshotPermissions(context))
        perms.putAll(extraPermissions)
        _permissionStates.value = perms
        _lastDarkMode.value = isDarkMode

        val sessionId = UUID.randomUUID().toString().substring(0, 8).uppercase(Locale.US)
        _activeSessionId.value = sessionId
        sessionRecordCounter.set(0L)
        synchronized(throttleLock) {
            lastImuLoggedAtMs.clear()
            lastImuStatus.clear()
            suppressedImuSamples.clear()
            lastLoggedViewportGeometryKey = null
        }

        if (_enabled.value) {
            val permsText = perms.entries.joinToString(",") { (perm, granted) ->
                val shortName = perm.substringAfterLast('.')
                "$shortName=${if (granted) "GRANTED" else "DENIED"}"
            }
            val darkLabel = if (isDarkMode) "NIGHT" else "DAY"
            val apiLabel = carAppApiLevel?.toString() ?: "unknown"
            val header = buildString {
                append('[')
                append(formatTimestamp(nowMs))
                append("] === SESSION_START sid=")
                append(sessionId)
                append(" app=")
                append(BuildConfig.VERSION_NAME)
                append('(')
                append(BuildConfig.VERSION_CODE)
                append(") carApi=")
                append(apiLabel)
                append(" darkMode=")
                append(darkLabel)
                append(" perms=[")
                append(permsText)
                append("] imuThrottleMs=")
                append(imuMinIntervalMs)
                append(" ===")
            }
            enqueueRawLine(header, flushImmediately = true)
        }
        return sessionId
    }

    /**
     * Records a `CarContext.isDarkMode` / vehicle headlight configuration change inside the active
     * snoop session.
     */
    fun logDarkModeChanged(
        isDarkMode: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
        _lastDarkMode.value = isDarkMode
        if (!_enabled.value) return
        val sid = _activeSessionId.value ?: "NO_SESSION"
        val line = "[${formatTimestamp(nowMs)}] SID=$sid | THEME | STATUS_SUCCESS | darkMode=${if (isDarkMode) "NIGHT" else "DAY"}"
        enqueueRawLine(line, flushImmediately = true)
    }

    /**
     * Records an Android Auto surface/viewport geometry transition inside the snoop ring buffer,
     * deduplicating strictly by [AaViewportDiagnosticsSnapshot.geometryKey] per session and
     * executing all disk writes asynchronously off-Main via [diskExecutor] with zero vehicle names
     * or raw Bluetooth MAC identifiers.
     */
    fun recordViewportGeometry(
        snapshot: AaViewportDiagnosticsSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!snapshot.hasValidSurface) return
        val key = snapshot.geometryKey
        synchronized(throttleLock) {
            if (lastLoggedViewportGeometryKey == key) return
            lastLoggedViewportGeometryKey = key
        }
        if (_enabled.value) {
            val sid = _activeSessionId.value ?: "NO_SESSION"
            val line = "[${formatTimestamp(nowMs)}] SID=$sid | AA_VIEWPORT | STATUS_SUCCESS | ${snapshot.formatSnoopHeaderLine()}"
            enqueueRawLine(line, flushImmediately = false)
        }
    }

    /**
     * Closes the active snoop session with a structured timestamped footer and synchronously
     * flushes all buffered lines to disk so the capture survives vehicle disconnect.
     */
    fun endSession(
        reason: String = "DISCONNECT",
        isDarkMode: Boolean? = _lastDarkMode.value,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val sid = _activeSessionId.getAndSetNull() ?: return
        if (_enabled.value) {
            val darkLabel = when (isDarkMode) {
                true -> "NIGHT"
                false -> "DAY"
                null -> "UNKNOWN"
            }
            val cleanReason = sanitizeToken(reason)
            val footer = buildString {
                append('[')
                append(formatTimestamp(nowMs))
                append("] === SESSION_END sid=")
                append(sid)
                append(" reason=")
                append(cleanReason)
                append(" darkMode=")
                append(darkLabel)
                append(" sessionRecords=")
                append(sessionRecordCounter.get())
                append(" usedBytes=")
                append(_bufferUsedBytes.value)
                append(" ===")
            }
            enqueueRawLine(footer, flushImmediately = true)
        }
        flushToDiskNow()
    }

    // -------------------------------------------------------------------------
    // CarInfo & CarSensors Callback Recorders
    // -------------------------------------------------------------------------

    fun logModel(model: Model, nowMs: Long = System.currentTimeMillis()) {
        val mfg = model.manufacturer
        val name = model.name
        val year = model.year
        val status = resolveAggregateStatus(mfg.status, name.status, year.status)
        val summary = buildString {
            append("make=")
            append(formatCarValue(mfg) { sanitizeToken(it) })
            append(" model=")
            append(formatCarValue(name) { sanitizeToken(it) })
            append(" year=")
            append(formatCarValue(year) { it.toString() })
        }
        val hwTs = firstPositiveTimestamp(mfg.timestampMillis, name.timestampMillis, year.timestampMillis)
        recordChannelEvent(
            channel = CarHardwareChannel.MODEL,
            status = status,
            payloadSummary = summary,
            hardwareTimestampMs = hwTs,
            nowMs = nowMs,
            flushImmediately = true
        )
    }

    fun logEnergyProfile(profile: EnergyProfile, nowMs: Long = System.currentTimeMillis()) {
        val fuelTypes = profile.fuelTypes
        val evConnectors = profile.evConnectorTypes
        val status = resolveAggregateStatus(fuelTypes.status, evConnectors.status)
        val summary = buildString {
            append("fuelTypes=")
            append(formatCarValue(fuelTypes) { list ->
                list.joinToString(",", prefix = "[", postfix = "]") { formatFuelType(it) }
            })
            append(" evConnectors=")
            append(formatCarValue(evConnectors) { list ->
                list.joinToString(",", prefix = "[", postfix = "]") { formatEvConnectorType(it) }
            })
        }
        val hwTs = firstPositiveTimestamp(fuelTypes.timestampMillis, evConnectors.timestampMillis)
        recordChannelEvent(
            channel = CarHardwareChannel.ENERGY_PROFILE,
            status = status,
            payloadSummary = summary,
            hardwareTimestampMs = hwTs,
            nowMs = nowMs,
            flushImmediately = true
        )
    }

    fun logEnergyLevel(level: EnergyLevel, nowMs: Long = System.currentTimeMillis()) {
        val battery = level.batteryPercent
        val fuel = level.fuelPercent
        val low = level.energyIsLow
        val range = level.rangeRemainingMeters
        val distUnit = level.distanceDisplayUnit
        val fuelUnit = level.fuelVolumeDisplayUnit
        val status = resolveAggregateStatus(
            battery.status,
            fuel.status,
            range.status,
            low.status
        )
        val summary = buildString {
            append("battPct=")
            append(formatCarValue(battery) { formatFloat(it, 1) })
            append(" fuelPct=")
            append(formatCarValue(fuel) { formatFloat(it, 1) })
            append(" low=")
            append(formatCarValue(low) { it.toString() })
            append(" rangeM=")
            append(formatCarValue(range) { formatFloat(it, 1) })
            append(" distUnit=")
            append(formatCarValue(distUnit) { formatCarUnit(it) })
            append(" fuelUnit=")
            append(formatCarValue(fuelUnit) { formatCarUnit(it) })
        }
        val hwTs = firstPositiveTimestamp(
            battery.timestampMillis,
            fuel.timestampMillis,
            range.timestampMillis,
            low.timestampMillis
        )
        recordChannelEvent(
            channel = CarHardwareChannel.ENERGY_LEVEL,
            status = status,
            payloadSummary = summary,
            hardwareTimestampMs = hwTs,
            nowMs = nowMs
        )
    }

    fun logSpeed(speed: Speed, nowMs: Long = System.currentTimeMillis()) {
        val raw = speed.rawSpeedMetersPerSecond
        val display = speed.displaySpeedMetersPerSecond
        val unit = speed.speedDisplayUnit
        val status = resolveAggregateStatus(display.status, raw.status, unit.status)
        val summary = buildString {
            append("dispMps=")
            append(formatCarValue(display) { formatFloat(it, 2) })
            append(" rawMps=")
            append(formatCarValue(raw) { formatFloat(it, 2) })
            append(" unit=")
            append(formatCarValue(unit) { formatCarUnit(it) })
        }
        val hwTs = firstPositiveTimestamp(display.timestampMillis, raw.timestampMillis)
        recordChannelEvent(
            channel = CarHardwareChannel.SPEED,
            status = status,
            payloadSummary = summary,
            hardwareTimestampMs = hwTs,
            nowMs = nowMs
        )
    }

    fun logMileage(mileage: Mileage, nowMs: Long = System.currentTimeMillis()) {
        val odo = mileage.odometerMeters
        val unit = mileage.distanceDisplayUnit
        val status = resolveAggregateStatus(odo.status, unit.status)
        val summary = buildString {
            append("odoM=")
            append(formatCarValue(odo) { formatFloat(it, 1) })
            append(" unit=")
            append(formatCarValue(unit) { formatCarUnit(it) })
        }
        val hwTs = firstPositiveTimestamp(odo.timestampMillis, unit.timestampMillis)
        recordChannelEvent(
            channel = CarHardwareChannel.MILEAGE,
            status = status,
            payloadSummary = summary,
            hardwareTimestampMs = hwTs,
            nowMs = nowMs
        )
    }

    fun logTollCard(tollCard: TollCard, nowMs: Long = System.currentTimeMillis()) {
        val state = tollCard.cardState
        val status = toChannelStatus(state.status)
        val summary = "cardState=${formatCarValue(state) { formatTollCardState(it) }}"
        recordChannelEvent(
            channel = CarHardwareChannel.TOLL_CARD,
            status = status,
            payloadSummary = summary,
            hardwareTimestampMs = state.timestampMillis,
            nowMs = nowMs
        )
    }

    fun logCarHardwareLocation(
        carLocation: CarHardwareLocation,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val locVal = carLocation.location
        val status = toChannelStatus(locVal.status)
        val summary = "loc=${formatCarValue(locVal) { formatLocation(it) }}"
        recordChannelEvent(
            channel = CarHardwareChannel.CAR_HARDWARE_LOCATION,
            status = status,
            payloadSummary = summary,
            hardwareTimestampMs = locVal.timestampMillis,
            nowMs = nowMs
        )
    }

    fun logAccelerometer(
        accelerometer: Accelerometer,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val forces = accelerometer.forces
        val status = toChannelStatus(forces.status)
        val dropped = shouldThrottleImu(CarHardwareChannel.ACCELEROMETER, status, nowMs)
        if (dropped < 0L) {
            recordImuSuppressed(CarHardwareChannel.ACCELEROMETER, status, nowMs)
            return
        }
        val base = "forces=${formatCarValue(forces) { formatFloatVector(it) }}"
        val summary = if (dropped > 0L) "$base throttled=$dropped" else base
        recordChannelEvent(
            channel = CarHardwareChannel.ACCELEROMETER,
            status = status,
            payloadSummary = summary,
            hardwareTimestampMs = forces.timestampMillis,
            nowMs = nowMs
        )
    }

    fun logGyroscope(
        gyroscope: Gyroscope,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val rotations = gyroscope.rotations
        val status = toChannelStatus(rotations.status)
        val dropped = shouldThrottleImu(CarHardwareChannel.GYROSCOPE, status, nowMs)
        if (dropped < 0L) {
            recordImuSuppressed(CarHardwareChannel.GYROSCOPE, status, nowMs)
            return
        }
        val base = "rotations=${formatCarValue(rotations) { formatFloatVector(it) }}"
        val summary = if (dropped > 0L) "$base throttled=$dropped" else base
        recordChannelEvent(
            channel = CarHardwareChannel.GYROSCOPE,
            status = status,
            payloadSummary = summary,
            hardwareTimestampMs = rotations.timestampMillis,
            nowMs = nowMs
        )
    }

    fun logCompass(
        compass: Compass,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val orientations = compass.orientations
        val status = toChannelStatus(orientations.status)
        val dropped = shouldThrottleImu(CarHardwareChannel.COMPASS, status, nowMs)
        if (dropped < 0L) {
            recordImuSuppressed(CarHardwareChannel.COMPASS, status, nowMs)
            return
        }
        val base = "orientations=${formatCarValue(orientations) { formatFloatVector(it) }}"
        val summary = if (dropped > 0L) "$base throttled=$dropped" else base
        recordChannelEvent(
            channel = CarHardwareChannel.COMPASS,
            status = status,
            payloadSummary = summary,
            hardwareTimestampMs = orientations.timestampMillis,
            nowMs = nowMs
        )
    }

    /**
     * Records a registration or callback failure (e.g., `SecurityException` -> `DENIED`,
     * `UnsupportedOperationException` -> `STATUS_UNIMPLEMENTED`, `IllegalStateException` ->
     * `STATUS_UNAVAILABLE`) into both the live availability StateFlow and the persistent FIFO ring.
     */
    fun logChannelException(
        channel: CarHardwareChannel,
        throwable: Throwable,
        detail: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val status = when (throwable) {
            is SecurityException -> CarHardwareChannelStatus.DENIED
            is UnsupportedOperationException -> CarHardwareChannelStatus.UNIMPLEMENTED
            is IllegalStateException -> CarHardwareChannelStatus.UNAVAILABLE
            else -> CarHardwareChannelStatus.ERROR
        }
        val exName = throwable.javaClass.simpleName
        val exMsg = sanitizeToken(throwable.message ?: detail ?: status.wireCode)
        val payload = buildString {
            append("ex=")
            append(exName)
            if (status == CarHardwareChannelStatus.DENIED) {
                append("/DENIED")
            }
            append(" msg=")
            append(exMsg)
            if (!detail.isNullOrBlank() && detail != throwable.message) {
                append(" ctx=")
                append(sanitizeToken(detail))
            }
        }
        recordChannelEvent(
            channel = channel,
            status = status,
            payloadSummary = payload,
            hardwareTimestampMs = 0L,
            nowMs = nowMs,
            errorText = "$exName: $exMsg",
            flushImmediately = true
        )
    }

    /**
     * Records an explicit availability status line for any [CarHardwareChannel].
     */
    fun logChannelStatus(
        channel: CarHardwareChannel,
        status: CarHardwareChannelStatus,
        detail: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        recordChannelEvent(
            channel = channel,
            status = status,
            payloadSummary = sanitizeToken(detail),
            hardwareTimestampMs = 0L,
            nowMs = nowMs,
            errorText = if (status == CarHardwareChannelStatus.DENIED || status == CarHardwareChannelStatus.ERROR) {
                sanitizeToken(detail)
            } else {
                null
            },
            flushImmediately = status != CarHardwareChannelStatus.SUCCESS
        )
    }

    /**
     * Returns `-1L` if this IMU callback should be throttled, or `>= 0L` (number of previously
     * suppressed callbacks since the last logged sample) if it should be logged now.
     * Status transitions always bypass throttling so availability changes are captured immediately.
     */
    private fun shouldThrottleImu(
        channel: CarHardwareChannel,
        status: CarHardwareChannelStatus,
        nowMs: Long
    ): Long {
        synchronized(throttleLock) {
            val prevStatus = lastImuStatus[channel]
            val prevTs = lastImuLoggedAtMs[channel]
            val statusChanged = prevStatus != null && prevStatus != status
            if (prevTs == null || statusChanged || (nowMs - prevTs) >= imuMinIntervalMs) {
                val dropped = suppressedImuSamples.remove(channel) ?: 0L
                lastImuLoggedAtMs[channel] = nowMs
                lastImuStatus[channel] = status
                return dropped
            }
            suppressedImuSamples[channel] = (suppressedImuSamples[channel] ?: 0L) + 1L
            return -1L
        }
    }

    private fun recordImuSuppressed(
        channel: CarHardwareChannel,
        status: CarHardwareChannelStatus,
        nowMs: Long
    ) {
        _channelStates.update { current ->
            val existing = current[channel] ?: CarHardwareChannelSnapshot(channel)
            val updated = existing.copy(
                status = status,
                lastUpdatedMs = nowMs,
                throttledCount = existing.throttledCount + 1L
            )
            LinkedHashMap(current).apply { put(channel, updated) }
        }
    }

    private fun recordChannelEvent(
        channel: CarHardwareChannel,
        status: CarHardwareChannelStatus,
        payloadSummary: String,
        hardwareTimestampMs: Long,
        nowMs: Long,
        errorText: String? = null,
        flushImmediately: Boolean = false
    ) {
        _channelStates.update { current ->
            val existing = current[channel] ?: CarHardwareChannelSnapshot(channel)
            val updated = existing.copy(
                status = status,
                lastValueSummary = payloadSummary,
                lastUpdatedMs = nowMs,
                sampleCount = existing.sampleCount + 1L,
                lastError = errorText ?: if (status == CarHardwareChannelStatus.SUCCESS) null else existing.lastError
            )
            LinkedHashMap(current).apply { put(channel, updated) }
        }

        if (!_enabled.value) return

        val sid = _activeSessionId.value ?: "NO_SESSION"
        val line = buildString(160) {
            append('[')
            append(formatTimestamp(nowMs))
            append("] SID=")
            append(sid)
            append(" | ")
            append(channel.wireTag)
            append(" | ")
            append(status.wireCode)
            append(" | ")
            append(payloadSummary)
            if (hardwareTimestampMs > 0L) {
                append(" hwTs=")
                append(hardwareTimestampMs)
            }
        }
        sessionRecordCounter.incrementAndGet()
        _totalRecordsLogged.update { it + 1L }
        enqueueRawLine(line, flushImmediately = flushImmediately)
    }

    // -------------------------------------------------------------------------
    // Dual-Segment 10 MB FIFO Ring Disk Engine
    // -------------------------------------------------------------------------

    private fun enqueueRawLine(line: String, flushImmediately: Boolean) {
        val cleanLine = line.replace('\r', ' ').replace('\n', ' ')
        val bytesWithNewline = (cleanLine + "\n").toByteArray(Charsets.UTF_8)
        val safeBytes = if (bytesWithNewline.size.toLong() > SEGMENT_MAX_BYTES) {
            bytesWithNewline.copyOf(SEGMENT_MAX_BYTES.toInt() - 1) + byteArrayOf('\n'.code.toByte())
        } else {
            bytesWithNewline
        }

        val shouldScheduleFlush: Boolean
        synchronized(diskLock) {
            pendingLines.addLast(safeBytes)
            pendingBytesEstimate += safeBytes.size.toLong()
            if (logDir == null) {
                while (pendingLines.size > MAX_PENDING_UNBOUND_LINES) {
                    val removed = pendingLines.removeFirstOrNull()
                    if (removed != null) {
                        pendingBytesEstimate = (pendingBytesEstimate - removed.size.toLong()).coerceAtLeast(0L)
                    }
                }
            }
            val diskBytes = logDir?.let { totalDiskBytesLocked(it) } ?: 0L
            _bufferUsedBytes.value = (diskBytes + pendingBytesEstimate).coerceAtMost(MAX_TOTAL_BYTES)

            val nowMs = System.currentTimeMillis()
            val overdue = (nowMs - lastDiskFlushAtMs) >= PERIODIC_FLUSH_INTERVAL_MS
            val batchReady = pendingLines.size >= PERIODIC_FLUSH_LINE_THRESHOLD
            shouldScheduleFlush = (flushImmediately || batchReady || overdue) && !flushScheduled && logDir != null
            if (shouldScheduleFlush) {
                flushScheduled = true
            }
        }

        if (shouldScheduleFlush) {
            runCatching {
                diskExecutor.execute { flushPendingLinesToDiskInternal() }
            }.onFailure {
                synchronized(diskLock) { flushScheduled = false }
            }
        }
    }

    private fun scheduleFlushLockedOrAsync() {
        val shouldSchedule = synchronized(diskLock) {
            if (!flushScheduled && pendingLines.isNotEmpty() && logDir != null) {
                flushScheduled = true
                true
            } else {
                false
            }
        }
        if (shouldSchedule) {
            runCatching {
                diskExecutor.execute { flushPendingLinesToDiskInternal() }
            }.onFailure {
                synchronized(diskLock) { flushScheduled = false }
            }
        }
    }

    /**
     * Asynchronously drains buffered records onto [diskExecutor] without blocking or acquiring
     * [diskLock] on the caller thread (safe to call from `Dispatchers.Main` when toggling snoop
     * OFF or locking Diagnostics).
     */
    fun scheduleFlushAsync() {
        runCatching {
            diskExecutor.execute { flushToDiskNow() }
        }
    }

    /**
     * Synchronously drains all buffered records into the dual-segment 10 MB FIFO ring on disk.
     * Safe to invoke on vehicle disconnect, app backgrounding, or before streaming export.
     */
    fun flushToDiskNow() {
        flushPendingLinesToDiskInternal()
    }

    private fun flushPendingLinesToDiskInternal() {
        synchronized(diskLock) {
            flushScheduled = false
            val dir = ensureLogDirLocked() ?: return
            if (pendingLines.isEmpty()) {
                lastDiskFlushAtMs = System.currentTimeMillis()
                refreshBufferUsedBytesLocked(dir)
                return
            }

            val batch = ArrayList<ByteArray>(pendingLines.size)
            while (pendingLines.isNotEmpty()) {
                batch.add(pendingLines.removeFirst())
            }
            pendingBytesEstimate = 0L
            lastDiskFlushAtMs = System.currentTimeMillis()

            runCatching {
                if (!dir.exists()) dir.mkdirs()
                val activeFile = File(dir, ACTIVE_LOG_FILE_NAME)
                val rolloverFile = File(dir, ROLLOVER_LOG_FILE_NAME)
                var activeSize = if (activeFile.exists()) activeFile.length() else 0L

                var out = FileOutputStream(activeFile, true)
                try {
                    for (recordBytes in batch) {
                        val recLen = recordBytes.size.toLong()
                        if (activeSize + recLen > SEGMENT_MAX_BYTES) {
                            out.flush()
                            out.close()
                            rotateSegmentsLocked(activeFile, rolloverFile)
                            activeSize = 0L
                            out = FileOutputStream(activeFile, false)
                        }
                        out.write(recordBytes)
                        activeSize += recLen
                    }
                    out.flush()
                } finally {
                    runCatching { out.close() }
                }

                enforceExistingSegmentCapsLocked(dir)
                refreshBufferUsedBytesLocked(dir)
            }.onFailure { err ->
                Log.w(TAG, "Failed flushing CarHardware snoop log to disk: ${err.message}")
            }
        }
    }

    private fun rotateSegmentsLocked(activeFile: File, rolloverFile: File) {
        if (rolloverFile.exists()) {
            rolloverFile.delete()
        }
        if (activeFile.exists() && activeFile.length() > 0L) {
            if (!activeFile.renameTo(rolloverFile)) {
                // Fallback 8 KB stream copy if atomic rename fails across storage layers
                val copyBuf = ByteArray(STREAM_BUFFER_BYTES)
                FileInputStream(activeFile).use { input ->
                    FileOutputStream(rolloverFile, false).use { output ->
                        var read: Int
                        while (input.read(copyBuf).also { read = it } > 0) {
                            output.write(copyBuf, 0, read)
                        }
                        output.flush()
                    }
                }
                activeFile.delete()
            }
        }
    }

    private fun enforceExistingSegmentCapsLocked(dir: File) {
        val activeFile = File(dir, ACTIVE_LOG_FILE_NAME)
        val rolloverFile = File(dir, ROLLOVER_LOG_FILE_NAME)
        if (rolloverFile.exists() && rolloverFile.length() > SEGMENT_MAX_BYTES) {
            rolloverFile.delete()
        }
        if (activeFile.exists() && activeFile.length() > SEGMENT_MAX_BYTES) {
            // Trim oversized active file by keeping only the tail within SEGMENT_MAX_BYTES via 8 KB stream
            trimFileTailStreamingLocked(activeFile, SEGMENT_MAX_BYTES)
        }
        val total = totalDiskBytesLocked(dir)
        if (total > MAX_TOTAL_BYTES && rolloverFile.exists()) {
            rolloverFile.delete()
        }
    }

    private fun trimFileTailStreamingLocked(file: File, maxBytes: Long) {
        val len = file.length()
        if (len <= maxBytes) return
        val skipBytes = len - maxBytes
        val tmp = File(file.parentFile, "${file.name}.tmp")
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        runCatching {
            FileInputStream(file).use { input ->
                var remainingToSkip = skipBytes
                while (remainingToSkip > 0L) {
                    val skipped = input.skip(remainingToSkip)
                    if (skipped <= 0L) {
                        val read = input.read(buf, 0, minOf(buf.size.toLong(), remainingToSkip).toInt())
                        if (read <= 0) break
                        remainingToSkip -= read.toLong()
                    } else {
                        remainingToSkip -= skipped
                    }
                }
                FileOutputStream(tmp, false).use { output ->
                    var foundFirstNewline = false
                    var read: Int
                    while (input.read(buf).also { read = it } > 0) {
                        if (!foundFirstNewline) {
                            val nlIdx = findNewlineIndex(buf, read)
                            if (nlIdx >= 0) {
                                foundFirstNewline = true
                                val start = nlIdx + 1
                                if (start < read) {
                                    output.write(buf, start, read - start)
                                }
                            }
                        } else {
                            output.write(buf, 0, read)
                        }
                    }
                    output.flush()
                }
            }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }.onFailure {
            tmp.delete()
        }
    }

    private fun findNewlineIndex(buffer: ByteArray, length: Int): Int {
        val nl = '\n'.code.toByte()
        for (i in 0 until length) {
            if (buffer[i] == nl) return i
        }
        return -1
    }

    private fun ensureLogDirLocked(context: Context? = appContext): File? {
        logDir?.let { existing ->
            if (!existing.exists()) existing.mkdirs()
            return existing
        }
        val ctx = context ?: return null
        val dir = File(ctx.filesDir, LOG_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        logDir = dir
        return dir
    }

    private fun totalDiskBytesLocked(dir: File): Long {
        val active = File(dir, ACTIVE_LOG_FILE_NAME).takeIf { it.exists() }?.length() ?: 0L
        val rollover = File(dir, ROLLOVER_LOG_FILE_NAME).takeIf { it.exists() }?.length() ?: 0L
        return active + rollover
    }

    private fun refreshBufferUsedBytesLocked(dir: File) {
        _bufferUsedBytes.value = (totalDiskBytesLocked(dir) + pendingBytesEstimate)
            .coerceIn(0L, MAX_TOTAL_BYTES)
    }

    /**
     * Deletes all persisted FIFO ring segments (`active` + `.1` rollover) and clears pending
     * buffered lines and counters.
     */
    fun clearLog(context: Context? = null, resetChannelAvailability: Boolean = true) {
        if (context != null) {
            appContext = context.applicationContext ?: context
        }
        synchronized(diskLock) {
            pendingLines.clear()
            pendingBytesEstimate = 0L
            flushScheduled = false
            val dir = ensureLogDirLocked(context ?: appContext)
            if (dir != null && dir.exists()) {
                runCatching { File(dir, ACTIVE_LOG_FILE_NAME).takeIf { it.exists() }?.delete() }
                runCatching { File(dir, ROLLOVER_LOG_FILE_NAME).takeIf { it.exists() }?.delete() }
                dir.listFiles()?.forEach { child ->
                    if (child.name.endsWith(".tmp")) {
                        runCatching { child.delete() }
                    }
                }
            }
        }
        synchronized(throttleLock) {
            lastImuLoggedAtMs.clear()
            lastImuStatus.clear()
            suppressedImuSamples.clear()
            lastLoggedViewportGeometryKey = null
        }
        sessionRecordCounter.set(0L)
        _totalRecordsLogged.value = 0L
        _bufferUsedBytes.value = 0L
        if (resetChannelAvailability) {
            _channelStates.value = defaultChannelStateMap()
        }
    }

    // -------------------------------------------------------------------------
    // 8 KB-Buffered Streaming Export (O(1) Heap Overhead < 64 KB at 10 MB Cap)
    // -------------------------------------------------------------------------

    /**
     * Streams the persisted 10 MB FIFO ring chronologically (`.1` rollover -> active segment) into
     * [output] using a single fixed 8 KB `ByteArray` buffer without allocating `List<String>` or
     * concatenating a full UTF-16 `String`.
     *
     * @return Total UTF-8 bytes written to [output].
     */
    fun streamToOutputStream(
        context: Context,
        output: OutputStream,
        includeExportHeader: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        init(context)
        flushToDiskNow()

        var totalWritten = 0L
        val copyBuffer = ByteArray(STREAM_BUFFER_BYTES)

        synchronized(diskLock) {
            val dir = ensureLogDirLocked(context)
            val rolloverFile = dir?.let { File(it, ROLLOVER_LOG_FILE_NAME) }
            val activeFile = dir?.let { File(it, ACTIVE_LOG_FILE_NAME) }
            val diskBytes = dir?.let { totalDiskBytesLocked(it) } ?: 0L

            if (includeExportHeader) {
                val headerBytes = buildExportHeader(
                    nowMs = nowMs,
                    diskBytes = diskBytes
                ).toByteArray(Charsets.UTF_8)
                output.write(headerBytes)
                totalWritten += headerBytes.size.toLong()
            }

            var wroteAnySegment = false
            if (rolloverFile != null && rolloverFile.exists() && rolloverFile.length() > 0L) {
                totalWritten += streamFileInto(rolloverFile, output, copyBuffer)
                wroteAnySegment = true
            }
            if (activeFile != null && activeFile.exists() && activeFile.length() > 0L) {
                totalWritten += streamFileInto(activeFile, output, copyBuffer)
                wroteAnySegment = true
            }
            if (!wroteAnySegment) {
                val emptyNotice = "# No CarHardware telemetry records captured yet.\n".toByteArray(Charsets.UTF_8)
                output.write(emptyNotice)
                totalWritten += emptyNotice.size.toLong()
            }
            output.flush()
        }
        return totalWritten
    }

    private fun streamFileInto(
        source: File,
        destination: OutputStream,
        buffer: ByteArray
    ): Long {
        var copied = 0L
        FileInputStream(source).use { input ->
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } > 0) {
                destination.write(buffer, 0, bytesRead)
                copied += bytesRead.toLong()
            }
        }
        return copied
    }

    internal fun snapshotPendingLinesForTest(): List<String> =
        synchronized(diskLock) {
            pendingLines.map { String(it, Charsets.UTF_8).trimEnd('\n') }
        }

    internal fun buildExportHeader(
        nowMs: Long,
        diskBytes: Long = _bufferUsedBytes.value
    ): String {
        val availabilitySummary = _channelStates.value.values.joinToString(", ") { snap ->
            "${snap.channel.displayName}=${snap.status.wireCode}(n=${snap.sampleCount})"
        }
        val permsSummary = _permissionStates.value.entries.joinToString(", ") { (perm, granted) ->
            "${perm.substringAfterLast('.')}=${if (granted) "GRANTED" else "DENIED"}"
        }.ifBlank { "unchecked" }
        val darkLabel = when (_lastDarkMode.value) {
            true -> "NIGHT"
            false -> "DAY"
            null -> "UNKNOWN"
        }
        val viewportSnap = RadarAppState.aaViewportDiagnostics.value?.takeIf { it.hasValidSurface }
        return buildString(768) {
            append("# RadarHUD Android Auto CarHardware Snoop Log (10 MB Dual-Segment FIFO)\n")
            append("# ExportedAt: ${formatTimestamp(nowMs)} | App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
            append("# PersistedBytes: ${formatUsedSpace(diskBytes)} / ${formatMaxSpace()} ($diskBytes B) | SnoopEnabled: ${_enabled.value} | DarkMode: $darkLabel\n")
            append("# Permissions: $permsSummary\n")
            append("# Channels: $availabilitySummary\n")
            if (viewportSnap != null) {
                append("# AAViewport: ${viewportSnap.sourceBadge} ${viewportSnap.formatSnoopHeaderLine()}\n")
            }
            append("# -----------------------------------------------------------------------------\n")
        }
    }

    /**
     * Creates a timestamped `.txt` export in `context.cacheDir/exports/` by streaming `.1` ->
     * active segment through an 8 KB buffer (heap overhead < 64 KB even at the full 10 MB cap).
     */
    fun streamExportToFile(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        init(context)
        val exportsDir = File(context.cacheDir, EXPORTS_SUBDIR)
        if (!exportsDir.exists()) {
            exportsDir.mkdirs()
        }
        val stamp = FILE_TS_FORMATTER.format(Instant.ofEpochMilli(nowMs))
        val targetFile = File(exportsDir, "radarhud_car_hardware_snoop_${stamp}.txt")
        BufferedOutputStream(FileOutputStream(targetFile, false), STREAM_BUFFER_BYTES).use { out ->
            streamToOutputStream(
                context = context,
                output = out,
                includeExportHeader = true,
                nowMs = nowMs
            )
        }
        return targetFile
    }

    /**
     * Returns a direct `FileProvider` URI for the persisted active segment under
     * `filesDir/car_hardware_logs/` (configured in `res/xml/file_paths.xml`).
     */
    fun getDirectActiveLogFileProviderUri(context: Context): Uri? {
        init(context)
        flushToDiskNow()
        val file = getActiveLogFile(context) ?: return null
        if (!file.exists() || file.length() == 0L) return null
        val authority = "${context.packageName}.fileprovider"
        return FileProvider.getUriForFile(context, authority, file)
    }

    /**
     * Builds an `Intent.ACTION_SEND` chooser (`text/plain`) backed by `RadarHudFileProvider`
     * (`${applicationId}.fileprovider`) for sharing either a streamed export file from
     * `cacheDir/exports/` or a direct `filesDir/car_hardware_logs/` file.
     */
    fun buildShareExportIntent(
        context: Context,
        file: File
    ): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        return buildShareUriIntent(uri = uri, displayName = file.name)
    }

    fun buildShareUriIntent(
        uri: Uri,
        displayName: String = ACTIVE_LOG_FILE_NAME
    ): Intent {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = LOG_MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(LOG_MIME_TYPE))
            putExtra(Intent.EXTRA_SUBJECT, "RadarHUD CarHardware Snoop Log ($displayName)")
            clipData = ClipData(displayName, arrayOf(LOG_MIME_TYPE), ClipData.Item(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share CarHardware Snoop Log").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * Streams the full chronological ring buffer into `cacheDir/exports/` via an 8 KB buffer and
     * launches the Android Share Sheet (`Intent.ACTION_SEND`, `text/plain`).
     */
    fun shareExportLog(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val file = streamExportToFile(context = context, nowMs = nowMs)
        val shareIntent = buildShareExportIntent(context = context, file = file)
        context.startActivity(shareIntent)
        return file
    }

    // -------------------------------------------------------------------------
    // Formatting & CarValue Status Helpers
    // -------------------------------------------------------------------------

    fun formatCarValueStatus(status: Int): String = when (status) {
        CarValue.STATUS_SUCCESS -> "STATUS_SUCCESS"
        CarValue.STATUS_UNIMPLEMENTED -> "STATUS_UNIMPLEMENTED"
        CarValue.STATUS_UNAVAILABLE -> "STATUS_UNAVAILABLE"
        CarValue.STATUS_UNKNOWN -> "STATUS_UNKNOWN"
        else -> "STATUS_$status"
    }

    fun toChannelStatus(carValueStatus: Int): CarHardwareChannelStatus = when (carValueStatus) {
        CarValue.STATUS_SUCCESS -> CarHardwareChannelStatus.SUCCESS
        CarValue.STATUS_UNIMPLEMENTED -> CarHardwareChannelStatus.UNIMPLEMENTED
        CarValue.STATUS_UNAVAILABLE -> CarHardwareChannelStatus.UNAVAILABLE
        else -> CarHardwareChannelStatus.UNKNOWN
    }

    private fun resolveAggregateStatus(vararg statuses: Int): CarHardwareChannelStatus {
        if (statuses.any { it == CarValue.STATUS_SUCCESS }) return CarHardwareChannelStatus.SUCCESS
        if (statuses.any { it == CarValue.STATUS_UNAVAILABLE }) return CarHardwareChannelStatus.UNAVAILABLE
        if (statuses.any { it == CarValue.STATUS_UNIMPLEMENTED }) return CarHardwareChannelStatus.UNIMPLEMENTED
        return CarHardwareChannelStatus.UNKNOWN
    }

    private fun <T> formatCarValue(
        carValue: CarValue<T>,
        valueFormatter: (T) -> String
    ): String {
        val statusCode = formatCarValueStatus(carValue.status)
        val raw = carValue.value
        val formattedVal = if (raw != null) valueFormatter(raw) else "null"
        return "$formattedVal($statusCode)"
    }

    private fun formatFloat(value: Float, decimals: Int): String {
        if (!value.isFinite()) return value.toString()
        return String.format(Locale.US, "%.${decimals}f", value)
    }

    private fun formatFloatVector(values: List<Float>): String {
        if (values.isEmpty()) return "[]"
        return values.joinToString(",", prefix = "[", postfix = "]") { formatFloat(it, 3) }
    }

    private fun formatLocation(location: Location): String {
        val lat = String.format(Locale.US, "%.6f", location.latitude)
        val lng = String.format(Locale.US, "%.6f", location.longitude)
        val acc = if (location.hasAccuracy()) String.format(Locale.US, "%.1fm", location.accuracy) else "--"
        val spd = if (location.hasSpeed()) String.format(Locale.US, "%.2fmps", location.speed) else "--"
        val brg = if (location.hasBearing()) String.format(Locale.US, "%.1fdeg", location.bearing) else "--"
        return "$lat,$lng,acc=$acc,spd=$spd,brg=$brg"
    }

    private fun formatCarUnit(unit: Int): String = when (unit) {
        CarUnit.METER -> "M"
        CarUnit.KILOMETER -> "KM"
        CarUnit.MILE -> "MI"
        CarUnit.MILLIMETER -> "MM"
        CarUnit.METERS_PER_SEC -> "MPS"
        CarUnit.KILOMETERS_PER_HOUR -> "KPH"
        CarUnit.MILES_PER_HOUR -> "MPH"
        CarUnit.MILLILITER -> "ML"
        CarUnit.LITER -> "L"
        CarUnit.US_GALLON -> "US_GAL"
        CarUnit.IMPERIAL_GALLON -> "IMP_GAL"
        else -> "UNIT_$unit"
    }

    private fun formatTollCardState(state: Int): String = when (state) {
        TollCard.TOLLCARD_STATE_VALID -> "VALID"
        TollCard.TOLLCARD_STATE_INVALID -> "INVALID"
        TollCard.TOLLCARD_STATE_NOT_INSERTED -> "NOT_INSERTED"
        TollCard.TOLLCARD_STATE_UNKNOWN -> "UNKNOWN"
        else -> "STATE_$state"
    }

    private fun formatFuelType(fuelType: Int): String = when (fuelType) {
        EnergyProfile.FUEL_TYPE_UNLEADED -> "UNLEADED"
        EnergyProfile.FUEL_TYPE_LEADED -> "LEADED"
        EnergyProfile.FUEL_TYPE_DIESEL_1 -> "DIESEL_1"
        EnergyProfile.FUEL_TYPE_DIESEL_2 -> "DIESEL_2"
        EnergyProfile.FUEL_TYPE_BIODIESEL -> "BIODIESEL"
        EnergyProfile.FUEL_TYPE_E85 -> "E85"
        EnergyProfile.FUEL_TYPE_LPG -> "LPG"
        EnergyProfile.FUEL_TYPE_CNG -> "CNG"
        EnergyProfile.FUEL_TYPE_LNG -> "LNG"
        EnergyProfile.FUEL_TYPE_ELECTRIC -> "ELECTRIC"
        EnergyProfile.FUEL_TYPE_HYDROGEN -> "HYDROGEN"
        EnergyProfile.FUEL_TYPE_OTHER -> "OTHER"
        EnergyProfile.FUEL_TYPE_UNKNOWN -> "UNKNOWN"
        else -> "FUEL_$fuelType"
    }

    private fun formatEvConnectorType(connectorType: Int): String = when (connectorType) {
        EnergyProfile.EVCONNECTOR_TYPE_J1772 -> "J1772"
        EnergyProfile.EVCONNECTOR_TYPE_MENNEKES -> "MENNEKES"
        EnergyProfile.EVCONNECTOR_TYPE_CHADEMO -> "CHADEMO"
        EnergyProfile.EVCONNECTOR_TYPE_COMBO_1 -> "CCS1"
        EnergyProfile.EVCONNECTOR_TYPE_COMBO_2 -> "CCS2"
        EnergyProfile.EVCONNECTOR_TYPE_TESLA_ROADSTER -> "TESLA_ROADSTER"
        EnergyProfile.EVCONNECTOR_TYPE_TESLA_HPWC -> "TESLA_HPWC"
        EnergyProfile.EVCONNECTOR_TYPE_TESLA_SUPERCHARGER -> "TESLA_SC"
        EnergyProfile.EVCONNECTOR_TYPE_GBT -> "GBT"
        EnergyProfile.EVCONNECTOR_TYPE_GBT_DC -> "GBT_DC"
        EnergyProfile.EVCONNECTOR_TYPE_SCAME -> "SCAME"
        EnergyProfile.EVCONNECTOR_TYPE_OTHER -> "OTHER"
        EnergyProfile.EVCONNECTOR_TYPE_UNKNOWN -> "UNKNOWN"
        else -> "EVCONN_$connectorType"
    }

    private fun firstPositiveTimestamp(vararg timestamps: Long): Long =
        timestamps.firstOrNull { it > 0L } ?: 0L

    private fun formatTimestamp(epochMs: Long): String =
        LINE_TS_FORMATTER.format(Instant.ofEpochMilli(epochMs))

    private fun sanitizeToken(raw: String): String =
        raw.replace('\r', ' ')
            .replace('\n', ' ')
            .replace('|', '/')
            .trim()
            .ifEmpty { "--" }

    private fun MutableStateFlow<String?>.getAndSetNull(): String? {
        while (true) {
            val current = value
            if (compareAndSet(current, null)) {
                return current
            }
        }
    }
}
