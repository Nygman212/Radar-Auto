package com.example.service

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import com.example.state.RadarAppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.modules.IFilesystemCache
import org.osmdroid.tileprovider.modules.SqlTileWriter
import org.osmdroid.tileprovider.tilesource.ITileSource
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Dual-TTL caching rules separating durable static base/satellite/label tiles (21 days)
 * from real-time situational overlays (3-5 minutes).
 */
object MapTileCachePolicy {
    const val STATIC_TILE_TTL_DAYS: Int = 21
    const val STATIC_TILE_TTL_MS: Long = STATIC_TILE_TTL_DAYS * 24L * 60L * 60L * 1000L
    const val TRAFFIC_TILE_TTL_MS: Long = 3L * 60L * 1000L
    const val WEATHER_TILE_TTL_MS: Long = 5L * 60L * 1000L

    const val CACHE_MAX_BYTES: Long = 500L * 1024L * 1024L
    const val CACHE_TRIM_BYTES: Long = 400L * 1024L * 1024L
    const val DEFAULT_AVG_TILE_BYTES: Long = 18_500L

    enum class TileCategory {
        STATIC_MAP,
        LIVE_TRAFFIC,
        LIVE_WEATHER
    }

    fun classifySource(sourceName: String?): TileCategory {
        val name = sourceName.orEmpty().lowercase(Locale.US)
        return when {
            name.contains("traffic") || name.contains("incident") -> TileCategory.LIVE_TRAFFIC
            name.contains("nexrad") || name.contains("weather") -> TileCategory.LIVE_WEATHER
            else -> TileCategory.STATIC_MAP
        }
    }

    fun isLiveOverlaySource(sourceName: String?): Boolean =
        classifySource(sourceName) != TileCategory.STATIC_MAP

    fun ttlMillisForSource(sourceName: String?): Long = when (classifySource(sourceName)) {
        TileCategory.STATIC_MAP -> STATIC_TILE_TTL_MS
        TileCategory.LIVE_TRAFFIC -> TRAFFIC_TILE_TTL_MS
        TileCategory.LIVE_WEATHER -> WEATHER_TILE_TTL_MS
    }

    fun computeExpirationMs(
        sourceName: String?,
        nowMs: Long = System.currentTimeMillis()
    ): Long = nowMs + ttlMillisForSource(sourceName)

    fun isTileFresh(
        expirationMs: Long?,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (expirationMs == null || expirationMs <= 0L) return true
        return expirationMs >= nowMs
    }
}

data class MapTileCacheStats(
    val usedBytes: Long = 0L,
    val maxBytes: Long = MapTileCachePolicy.CACHE_MAX_BYTES,
    val cachedTileCount: Long = 0L,
    val apiCallsSaved: Long = 0L,
    val networkFetches: Long = 0L,
    val estimatedBytesSaved: Long = 0L,
    val retentionDays: Int = MapTileCachePolicy.STATIC_TILE_TTL_DAYS,
    val isClearing: Boolean = false,
    val lastStatusMessage: String? = null
) {
    val hitRatePercent: Int
        get() {
            val total = apiCallsSaved + networkFetches
            if (total <= 0L) return 0
            return ((apiCallsSaved * 100L) / total).toInt().coerceIn(0, 100)
        }

    val usedFraction: Float
        get() {
            if (maxBytes <= 0L) return 0f
            return (usedBytes.toDouble() / maxBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        }

    fun formattedUsedMb(): String = formatMegabytes(usedBytes)
    fun formattedMaxMb(): String = "${maxBytes / (1024L * 1024L)} MB"
    fun formattedDataSaved(): String = formatDataVolume(estimatedBytesSaved)

    companion object {
        fun formatMegabytes(bytes: Long): String {
            val mb = bytes.coerceAtLeast(0L) / (1024.0 * 1024.0)
            return String.format(Locale.US, "%.1f MB", mb)
        }

        fun formatDataVolume(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", safe / 1024.0)
                safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
                else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
            }
        }
    }
}

/**
 * Source-aware [IFilesystemCache] wrapper enforcing 21-day expiration on static TomTom base,
 * satellite, and hybrid label tiles while keeping live Traffic & Weather overlays fresh (3-5 min).
 * Also instruments real disk cache hits (API calls saved) and network downloads.
 */
internal class DualTtlTileCacheWriter(
    private val delegate: IFilesystemCache,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onCacheHit: (String?) -> Unit = {},
    private val onNetworkSave: (String?, Long) -> Unit = { _, _ -> },
    private val allowDetachDelegate: Boolean = false
) : IFilesystemCache {

    override fun saveFile(
        pTileSourceInfo: ITileSource?,
        pMapTileIndex: Long,
        pStream: InputStream?,
        pExpirationTime: Long?
    ): Boolean {
        if (pTileSourceInfo == null || pStream == null) return false
        val sourceName = pTileSourceInfo.name()
        val enforcedExpiry = MapTileCachePolicy.computeExpirationMs(sourceName, clockMs())
        val countingStream = CountingInputStream(pStream)
        val saved = delegate.saveFile(pTileSourceInfo, pMapTileIndex, countingStream, enforcedExpiry)
        if (saved) {
            onNetworkSave(sourceName, countingStream.bytesRead)
        }
        return saved
    }

    override fun exists(pTileSource: ITileSource?, pMapTileIndex: Long): Boolean {
        if (pTileSource == null) return false
        if (!delegate.exists(pTileSource, pMapTileIndex)) return false
        if (MapTileCachePolicy.isLiveOverlaySource(pTileSource.name())) {
            val exp = delegate.getExpirationTimestamp(pTileSource, pMapTileIndex)
            if (exp != null && !MapTileCachePolicy.isTileFresh(exp, clockMs())) {
                return false
            }
        }
        return true
    }

    override fun onDetach() {
        if (allowDetachDelegate) {
            delegate.onDetach()
        }
    }

    override fun remove(tileSource: ITileSource?, pMapTileIndex: Long): Boolean {
        return delegate.remove(tileSource, pMapTileIndex)
    }

    override fun getExpirationTimestamp(pTileSource: ITileSource?, pMapTileIndex: Long): Long? {
        return delegate.getExpirationTimestamp(pTileSource, pMapTileIndex)
    }

    override fun loadTile(pTileSource: ITileSource?, pMapTileIndex: Long): Drawable? {
        if (pTileSource == null) return null
        val sourceName = pTileSource.name()
        val now = clockMs()
        val exp = runCatching { delegate.getExpirationTimestamp(pTileSource, pMapTileIndex) }.getOrNull()
        val isFresh = MapTileCachePolicy.isTileFresh(exp, now)

        // Force live traffic & weather overlays to refresh immediately once their 3-5 min TTL lapses
        if (MapTileCachePolicy.isLiveOverlaySource(sourceName) && exp != null && !isFresh) {
            return null
        }

        val drawable = delegate.loadTile(pTileSource, pMapTileIndex)
        if (drawable != null && isFresh) {
            onCacheHit(sourceName)
        }
        return drawable
    }

    private class CountingInputStream(source: InputStream) : FilterInputStream(source) {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val value = super.read()
            if (value != -1) bytesRead += 1L
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) bytesRead += count.toLong()
            return count
        }
    }
}

/**
 * App-wide coordinator for the durable 21-day osmdroid SQLite tile cache shared across
 * Phone Navigate, Phone Heatmap, and Android Auto maps.
 */
object MapTileCacheManager {
    private const val PREFS_NAME = "radarhud_map_tile_cache_stats"
    private const val KEY_API_CALLS_SAVED = "api_calls_saved"
    private const val KEY_NETWORK_FETCHES = "network_fetches"
    private const val KEY_ESTIMATED_BYTES_SAVED = "estimated_bytes_saved"
    private const val KEY_AVG_TILE_BYTES = "avg_tile_bytes"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _stats = MutableStateFlow(MapTileCacheStats())
    val stats: StateFlow<MapTileCacheStats> = _stats.asStateFlow()

    private val apiCallsSavedCount = AtomicLong(0L)
    private val networkFetchesCount = AtomicLong(0L)
    private val estimatedBytesSavedCount = AtomicLong(0L)
    private val avgTileBytes = AtomicLong(MapTileCachePolicy.DEFAULT_AVG_TILE_BYTES)

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var sharedSqlWriter: SqlTileWriter? = null

    @Volatile
    private var sharedDualWriter: DualTtlTileCacheWriter? = null

    private var persistJob: Job? = null

    fun resolveDurableOsmBaseDir(context: Context): File {
        val parent = runCatching { context.noBackupFilesDir }.getOrNull() ?: context.filesDir
        return File(parent, "osmdroid").apply { mkdirs() }
    }

    fun init(context: Context) {
        val appContext = context.applicationContext
        if (prefs == null) {
            val p = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = p
            apiCallsSavedCount.set(p.getLong(KEY_API_CALLS_SAVED, 0L).coerceAtLeast(0L))
            networkFetchesCount.set(p.getLong(KEY_NETWORK_FETCHES, 0L).coerceAtLeast(0L))
            estimatedBytesSavedCount.set(p.getLong(KEY_ESTIMATED_BYTES_SAVED, 0L).coerceAtLeast(0L))
            avgTileBytes.set(
                p.getLong(KEY_AVG_TILE_BYTES, MapTileCachePolicy.DEFAULT_AVG_TILE_BYTES)
                    .coerceIn(4_096L, 250_000L)
            )
            publishCounters()
        }

        // Remove legacy cacheDir/osmdroid tiles in the background so device storage isn't doubled
        scope.launch {
            runCatching {
                val legacyDir = File(appContext.cacheDir, "osmdroid")
                if (legacyDir.exists() && legacyDir.absolutePath != resolveDurableOsmBaseDir(appContext).absolutePath) {
                    legacyDir.deleteRecursively()
                }
            }
            refreshStatsInternal(appContext)
        }
    }

    fun createTileProvider(
        context: Context,
        tileSource: ITileSource
    ): MapTileProviderBasic {
        val appContext = context.applicationContext
        if (prefs == null) init(appContext)
        val writer = getOrCreateSharedWriter()
        return MapTileProviderBasic(appContext, tileSource, writer)
    }

    fun refreshStatsAsync(context: Context) {
        val appContext = context.applicationContext
        if (prefs == null) init(appContext)
        scope.launch {
            refreshStatsInternal(appContext)
        }
    }

    fun clearCacheAsync(context: Context) {
        val appContext = context.applicationContext
        if (prefs == null) init(appContext)
        _stats.update { it.copy(isClearing = true, lastStatusMessage = null) }
        scope.launch {
            val purged = runCatching {
                val writer = getOrCreateSqlWriter()
                val ok = writer.purgeCache()
                // Also remove any stray tile files inside the durable tiles folder
                val tileDir = File(resolveDurableOsmBaseDir(appContext), "tiles")
                tileDir.listFiles()?.forEach { file ->
                    if (!file.name.startsWith("cache.db")) {
                        runCatching { file.deleteRecursively() }
                    }
                }
                ok
            }.getOrDefault(false)

            val (used, count) = measureDiskCache(appContext)
            _stats.update {
                it.copy(
                    usedBytes = used,
                    cachedTileCount = count,
                    isClearing = false,
                    lastStatusMessage = if (purged) "Map tile cache cleared" else "Cache reset complete"
                )
            }
            RadarAppState.appendLog("MAP CACHE", "Cleared 21-day map tile cache")
        }
    }

    internal fun recordCacheHit() {
        apiCallsSavedCount.incrementAndGet()
        estimatedBytesSavedCount.addAndGet(avgTileBytes.get())
        publishCounters()
        schedulePersistCounters()
    }

    internal fun recordNetworkFetch(bytesRead: Long) {
        networkFetchesCount.incrementAndGet()
        if (bytesRead in 1_024L..512_000L) {
            val prev = avgTileBytes.get()
            val blended = ((prev * 7L) + bytesRead) / 8L
            avgTileBytes.set(blended.coerceIn(4_096L, 250_000L))
        }
        publishCounters()
        schedulePersistCounters()
    }

    private fun getOrCreateSqlWriter(): SqlTileWriter {
        sharedSqlWriter?.let { return it }
        return synchronized(this) {
            sharedSqlWriter ?: SqlTileWriter().also { sharedSqlWriter = it }
        }
    }

    private fun getOrCreateSharedWriter(): DualTtlTileCacheWriter {
        sharedDualWriter?.let { return it }
        return synchronized(this) {
            sharedDualWriter ?: DualTtlTileCacheWriter(
                delegate = getOrCreateSqlWriter(),
                onCacheHit = { recordCacheHit() },
                onNetworkSave = { _, bytes -> recordNetworkFetch(bytes) },
                allowDetachDelegate = false
            ).also { sharedDualWriter = it }
        }
    }

    private fun refreshStatsInternal(context: Context) {
        val (used, count) = measureDiskCache(context)
        _stats.update {
            it.copy(
                usedBytes = used,
                maxBytes = MapTileCachePolicy.CACHE_MAX_BYTES,
                cachedTileCount = count,
                apiCallsSaved = apiCallsSavedCount.get(),
                networkFetches = networkFetchesCount.get(),
                estimatedBytesSaved = estimatedBytesSavedCount.get(),
                retentionDays = MapTileCachePolicy.STATIC_TILE_TTL_DAYS
            )
        }
    }

    private fun measureDiskCache(context: Context): Pair<Long, Long> {
        val sqlSize = runCatching { getOrCreateSqlWriter().size }.getOrDefault(0L).coerceAtLeast(0L)
        val tileCount = runCatching { getOrCreateSqlWriter().getRowCount(null) }.getOrDefault(0L).coerceAtLeast(0L)
        val folderBytes = runCatching {
            val tileDir = File(resolveDurableOsmBaseDir(context), "tiles")
            tileDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L).coerceAtLeast(0L)
        return maxOf(sqlSize, folderBytes) to tileCount
    }

    private fun publishCounters() {
        _stats.update {
            it.copy(
                apiCallsSaved = apiCallsSavedCount.get(),
                networkFetches = networkFetchesCount.get(),
                estimatedBytesSaved = estimatedBytesSavedCount.get()
            )
        }
    }

    private fun schedulePersistCounters() {
        if (persistJob?.isActive == true) return
        persistJob = scope.launch {
            delay(4_000L)
            prefs?.edit()
                ?.putLong(KEY_API_CALLS_SAVED, apiCallsSavedCount.get())
                ?.putLong(KEY_NETWORK_FETCHES, networkFetchesCount.get())
                ?.putLong(KEY_ESTIMATED_BYTES_SAVED, estimatedBytesSavedCount.get())
                ?.putLong(KEY_AVG_TILE_BYTES, avgTileBytes.get())
                ?.apply()
        }
    }

    internal fun resetForTesting(statsOverride: MapTileCacheStats = MapTileCacheStats()) {
        persistJob?.cancel()
        persistJob = null
        apiCallsSavedCount.set(statsOverride.apiCallsSaved)
        networkFetchesCount.set(statsOverride.networkFetches)
        estimatedBytesSavedCount.set(statsOverride.estimatedBytesSaved)
        avgTileBytes.set(MapTileCachePolicy.DEFAULT_AVG_TILE_BYTES)
        _stats.value = statsOverride
    }
}
