package com.example.service

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.drawable.Drawable
import com.example.state.DEFAULT_MAP_TILE_CACHE_MAX_MB
import com.example.state.RadarAppState
import com.example.state.SettingsStore
import com.example.state.sanitizeMapTileCacheMaxMb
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
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.ExpirableBitmapDrawable
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.modules.IFilesystemCache
import org.osmdroid.tileprovider.modules.MapTileDownloader
import org.osmdroid.tileprovider.modules.MapTileFilesystemProvider
import org.osmdroid.tileprovider.modules.MapTileModuleProviderBase
import org.osmdroid.tileprovider.modules.MapTileSqlCacheProvider
import org.osmdroid.tileprovider.modules.SqlTileWriter
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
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
    const val CACHE_TRIM_RATIO: Double = 0.90
    const val DEFAULT_AVG_TILE_BYTES: Long = 18_500L

    /**
     * Pure-JVM helper computing the maximum tile cache byte budget for a sanitized `250–750 MB` cap.
     */
    fun computeCacheMaxBytes(capMb: Int): Long =
        sanitizeMapTileCacheMaxMb(capMb).toLong() * 1024L * 1024L

    /**
     * Pure-JVM helper computing the 90% trim target in bytes for a sanitized `250–750 MB` cap.
     */
    fun computeTrimTargetBytes(capMb: Int): Long =
        (sanitizeMapTileCacheMaxMb(capMb) * CACHE_TRIM_RATIO).toLong() * 1024L * 1024L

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

    fun isTomTomSource(sourceName: String?): Boolean =
        sourceName.orEmpty().trim().startsWith("TomTom", ignoreCase = true)

    /**
     * Builds a deterministic, collision-free tile cache namespace for non-TomTom tile providers
     * keyed by `(providerId, style, dayNightOrSatelliteMode)` which osmdroid pairs with `(z, x, y)`
     * in its 21-day SQLite tile cache, while keeping existing TomTom tile source names untouched.
     */
    fun buildNamespacedSourceName(
        providerId: String,
        style: String,
        dayNightOrSatelliteMode: String
    ): String {
        fun cleanToken(raw: String, fallback: String): String {
            val normalized = raw.trim()
                .lowercase(Locale.US)
                .replace(Regex("""[^a-z0-9]+"""), "_")
                .trim('_')
            return normalized.ifBlank { fallback }
        }
        val p = cleanToken(providerId, "provider")
        val s = cleanToken(style, "standard")
        val m = cleanToken(dayNightOrSatelliteMode, "day")
        return "${p}_${s}_${m}"
    }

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
 * satellite, and hybrid label tiles (explicitly overriding short TomTom HTTP `Cache-Control` /
 * `max-age` / `no-cache` expiration timestamps) while keeping live Traffic & Weather overlays
 * fresh (3-5 min). Instruments real disk cache hits (API calls saved) and network downloads.
 */
internal class DualTtlTileCacheWriter(
    private val delegate: IFilesystemCache,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onCacheHit: (String?) -> Unit = {},
    private val onNetworkSave: (String?, Long) -> Unit = { _, _ -> },
    private val allowDetachDelegate: Boolean = false,
    private val allowStaleStaticFallback: Boolean = false
) : IFilesystemCache {

    override fun saveFile(
        pTileSourceInfo: ITileSource?,
        pMapTileIndex: Long,
        pStream: InputStream?,
        pExpirationTime: Long?
    ): Boolean {
        if (pTileSourceInfo == null || pStream == null) return false
        val sourceName = pTileSourceInfo.name()
        val payload = runCatching { pStream.readBytes() }.getOrNull() ?: return false
        // Never overwrite or poison cached tiles with empty or HTTP error (HTML/JSON/XML) bodies
        if (payload.isEmpty() || looksLikeHttpErrorPayload(payload)) {
            return false
        }
        // Explicitly override any short HTTP Cache-Control / max-age / no-cache expiration time
        val enforcedExpiry = MapTileCachePolicy.computeExpirationMs(sourceName, clockMs())
        val saved = delegate.saveFile(
            pTileSourceInfo,
            pMapTileIndex,
            java.io.ByteArrayInputStream(payload),
            enforcedExpiry
        )
        if (saved) {
            onNetworkSave(sourceName, payload.size.toLong())
        }
        return saved
    }

    private fun looksLikeHttpErrorPayload(bytes: ByteArray): Boolean {
        if (bytes.size > 8_192) return false
        // PNG / JPEG / WebP / GIF magic headers are always valid image payloads
        if (bytes.size >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return false // PNG
            if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return false // JPEG
            if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) return false // RIFF/WebP
            if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) return false // GIF
        }
        var firstNonWs = -1
        for (i in bytes.indices) {
            val c = bytes[i].toInt() and 0xFF
            if (c != 0x20 && c != 0x09 && c != 0x0A && c != 0x0D) {
                firstNonWs = c
                break
            }
        }
        if (firstNonWs == '{'.code || firstNonWs == '<'.code) {
            val preview = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8).lowercase(Locale.US)
            if (preview.contains("error") ||
                preview.contains("unauthorized") ||
                preview.contains("forbidden") ||
                preview.contains("developer inactive") ||
                preview.contains("<html") ||
                preview.contains("<!doctype") ||
                preview.contains("faultstring")
            ) {
                return true
            }
        }
        return false
    }

    override fun exists(pTileSource: ITileSource?, pMapTileIndex: Long): Boolean {
        if (pTileSource == null) return false
        if (!delegate.exists(pTileSource, pMapTileIndex)) return false
        val exp = runCatching { delegate.getExpirationTimestamp(pTileSource, pMapTileIndex) }.getOrNull()
        if (exp != null && !MapTileCachePolicy.isTileFresh(exp, clockMs())) {
            return false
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

        // Static base/satellite/label tiles past their 21-day TTL refresh cleanly from network
        // when network access is available; for TomTom sources when no key is configured (or in
        // TILES 401/403 cooldown), continue serving existing cached tiles read-only so offline /
        // zero-key maps stay usable.
        val isStaticSource = !MapTileCachePolicy.isLiveOverlaySource(sourceName)
        val isTomTomSource = MapTileCachePolicy.isTomTomSource(sourceName)
        val canRefreshFromNetwork = if (isTomTomSource) {
            MapsConfig.canAttemptTomTomNetwork(
                MapsConfig.classifyTileSourceEndpointFamily(sourceName),
                now
            )
        } else {
            true
        }
        if (isStaticSource && exp != null && !isFresh) {
            if (!allowStaleStaticFallback || canRefreshFromNetwork) {
                return null
            }
        }

        val drawable = delegate.loadTile(pTileSource, pMapTileIndex)
        if (drawable != null && (isFresh || (isStaticSource && allowStaleStaticFallback && !canRefreshFromNetwork))) {
            // Ensure osmdroid never treats a fresh 21-day static tile (or offline cached tile) as EXPIRED and re-fetches it
            if (drawable is ExpirableBitmapDrawable) {
                ExpirableBitmapDrawable.setState(drawable, ExpirableBitmapDrawable.UP_TO_DATE)
            }
            onCacheHit(sourceName)
        }
        return drawable
    }
}

/**
 * Custom osmdroid disk-cache module provider that routes ALL disk reads through
 * [DualTtlTileCacheWriter] instead of osmdroid's default [MapTileSqlCacheProvider]
 * (which instantiates its own private [SqlTileWriter] and bypasses [DualTtlTileCacheWriter.loadTile]).
 */
internal class DualTtlDiskCacheModuleProvider(
    initialTileSource: ITileSource,
    private val cacheWriter: DualTtlTileCacheWriter
) : MapTileModuleProviderBase(
    Configuration.getInstance().tileFileSystemThreads.toInt().coerceAtLeast(2),
    Configuration.getInstance().tileFileSystemMaxQueueSize.toInt().coerceAtLeast(40)
) {
    @Volatile
    private var currentTileSource: ITileSource? = initialTileSource

    override fun getUsesDataConnection(): Boolean = false

    override fun getName(): String = "Dual-TTL SQLite Cache Provider"

    override fun getThreadGroupName(): String = "dualTtlDiskCache"

    override fun getTileLoader(): TileLoader = DiskTileLoader()

    override fun getMinimumZoomLevel(): Int = currentTileSource?.minimumZoomLevel ?: 0

    override fun getMaximumZoomLevel(): Int = currentTileSource?.maximumZoomLevel ?: 22

    override fun setTileSource(pTileSource: ITileSource?) {
        currentTileSource = pTileSource
    }

    private inner class DiskTileLoader : TileLoader() {
        override fun loadTile(pMapTileIndex: Long): Drawable? {
            val source = currentTileSource ?: return null
            return runCatching { cacheWriter.loadTile(source, pMapTileIndex) }.getOrNull()
        }
    }
}

/**
 * Non-destructive tile downloader replacing osmdroid's default [MapTileDownloader] inside
 * [DualTtlMapTileProvider].
 *
 * - Runs strictly AFTER [DualTtlDiskCacheModuleProvider], so every already-cached TomTom tile in
 *   disk cache is served immediately and NEVER purged or overwritten.
 * - On an uncached TomTom tile miss, attempts the TomTom HTTP request when not in 401/403 cooldown.
 * - If TomTom responds with HTTP 401 or 403 (entitlement error or quota limit), records the
 *   anti-spin cooldown via [MapsConfig.recordUnauthorizedResponse] and immediately falls back on
 *   that cache miss to a keyless tile URL (Esri World Imagery for Satellite/Hybrid; standard OSM
 *   for Day/Night), storing fallback tiles strictly under their own distinct fallback source names.
 */
internal class TomTomFallbackTileDownloader(
    initialTileSource: ITileSource,
    private val cacheWriter: DualTtlTileCacheWriter
) : MapTileModuleProviderBase(4, 40) {

    @Volatile
    private var currentTileSource: ITileSource? = initialTileSource

    override fun getUsesDataConnection(): Boolean = true

    override fun getName(): String = "TomTom Fallback Tile Downloader"

    override fun getThreadGroupName(): String = "tomtom-fallback-downloader"

    override fun getTileLoader(): TileLoader = FallbackTileLoader()

    override fun getMinimumZoomLevel(): Int = currentTileSource?.minimumZoomLevel ?: 0

    override fun getMaximumZoomLevel(): Int = currentTileSource?.maximumZoomLevel ?: 22

    override fun setTileSource(pTileSource: ITileSource?) {
        currentTileSource = pTileSource
    }

    private inner class FallbackTileLoader : TileLoader() {
        override fun loadTile(pMapTileIndex: Long): Drawable? {
            val source = currentTileSource as? OnlineTileSourceBase ?: return null
            val sourceName = source.name()
            val isTomTomSource = MapTileCachePolicy.isTomTomSource(sourceName)
            val endpointFamily = MapsConfig.classifyTileSourceEndpointFamily(sourceName)
            val fallbackSource = if (isTomTomSource) {
                com.example.auto.MapThemeResolver.resolveKeylessFallbackTileSource(sourceName)
            } else {
                null
            }

            if (isTomTomSource && MapsConfig.isInUnauthorizedCooldown(endpointFamily)) {
                return loadFromKeylessFallback(fallbackSource, pMapTileIndex)
            }

            val primaryUrl = runCatching { source.getTileURLString(pMapTileIndex) }.getOrNull().orEmpty()
            if (primaryUrl.isBlank()) {
                return loadFromKeylessFallback(fallbackSource, pMapTileIndex)
            }

            val primaryResult = fetchBytes(primaryUrl)
            return when {
                primaryResult.httpCode == HttpURLConnection.HTTP_UNAUTHORIZED ||
                    primaryResult.httpCode == HttpURLConnection.HTTP_FORBIDDEN -> {
                    if (isTomTomSource) {
                        MapsConfig.recordUnauthorizedResponse(endpointFamily)
                    }
                    loadFromKeylessFallback(fallbackSource, pMapTileIndex)
                }
                primaryResult.bytes != null && primaryResult.bytes.isNotEmpty() -> {
                    decodeAndCache(source, pMapTileIndex, primaryResult.bytes)
                }
                else -> null
            }
        }

        private fun loadFromKeylessFallback(
            fallbackSource: OnlineTileSourceBase?,
            pMapTileIndex: Long
        ): Drawable? {
            if (fallbackSource == null) return null
            // Check disk cache under the dedicated fallback source name first (TomTom cache stays pristine)
            runCatching { cacheWriter.loadTile(fallbackSource, pMapTileIndex) }
                .getOrNull()
                ?.let { return it }

            val fallbackUrl = runCatching { fallbackSource.getTileURLString(pMapTileIndex) }
                .getOrNull()
                .orEmpty()
            if (fallbackUrl.isBlank()) return null

            val fallbackResult = fetchBytes(fallbackUrl)
            val bytes = fallbackResult.bytes ?: return null
            if (bytes.isEmpty()) return null
            return decodeAndCache(fallbackSource, pMapTileIndex, bytes)
        }

        private fun decodeAndCache(
            source: OnlineTileSourceBase,
            pMapTileIndex: Long,
            bytes: ByteArray
        ): Drawable? {
            val drawable = runCatching {
                source.getDrawable(ByteArrayInputStream(bytes))
            }.getOrNull() ?: return null
            runCatching {
                cacheWriter.saveFile(source, pMapTileIndex, ByteArrayInputStream(bytes), null)
            }
            return drawable
        }
    }

    private data class TileFetchResult(
        val httpCode: Int,
        val bytes: ByteArray? = null
    )

    private fun fetchBytes(urlStr: String): TileFetchResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", MapsConfig.USER_AGENT)
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_OK) {
                val payload = conn.inputStream.use { it.readBytes() }
                TileFetchResult(httpCode = code, bytes = payload)
            } else {
                TileFetchResult(httpCode = code, bytes = null)
            }
        } catch (_: Exception) {
            TileFetchResult(httpCode = -1, bytes = null)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}

/**
 * [MapTileProviderBasic] subclass whose disk cache module is wired directly to our shared
 * [DualTtlTileCacheWriter] and whose network downloader uses [TomTomFallbackTileDownloader],
 * guaranteeing 21-day static disk serving, non-destructive 401/403 cache-miss fallback, and
 * accurate API/data savings telemetry on both Phone and Android Auto maps.
 */
internal class DualTtlMapTileProvider(
    context: Context,
    tileSource: ITileSource,
    cacheWriter: DualTtlTileCacheWriter
) : MapTileProviderBasic(context, tileSource, cacheWriter) {
    init {
        val diskModule = DualTtlDiskCacheModuleProvider(tileSource, cacheWriter)
        val fallbackDownloader = TomTomFallbackTileDownloader(tileSource, cacheWriter)
        var insertIndex = 0
        val iterator = mTileProviderList.listIterator()
        var currentIndex = 0
        var removedDefaultDiskProvider = false
        var replacedDownloader = false
        while (iterator.hasNext()) {
            val module = iterator.next()
            if (module is MapTileSqlCacheProvider || module is MapTileFilesystemProvider) {
                if (!removedDefaultDiskProvider) {
                    insertIndex = currentIndex
                    removedDefaultDiskProvider = true
                }
                runCatching { module.detach() }
                iterator.remove()
            } else if (module is MapTileDownloader) {
                runCatching { module.detach() }
                iterator.set(fallbackDownloader)
                replacedDownloader = true
                currentIndex++
            } else {
                currentIndex++
            }
        }
        val safeInsertIdx = if (removedDefaultDiskProvider) {
            insertIndex.coerceIn(0, mTileProviderList.size)
        } else {
            1.coerceAtMost(mTileProviderList.size)
        }
        mTileProviderList.add(safeInsertIdx, diskModule)
        if (!replacedDownloader) {
            mTileProviderList.add(fallbackDownloader)
        }
    }
}

/**
 * App-wide coordinator for the durable 21-day osmdroid SQLite tile cache shared across
 * Phone Navigate, Phone Heatmap, and Android Auto maps.
 */
object MapTileCacheManager {
    private const val LEGACY_PREFS_NAME = "radarhud_map_tile_cache_stats"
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
    private val activeMaxBytes = AtomicLong(MapTileCachePolicy.CACHE_MAX_BYTES)
    private val activeTrimBytes = AtomicLong(MapTileCachePolicy.computeTrimTargetBytes(DEFAULT_MAP_TILE_CACHE_MAX_MB))

    @Volatile
    private var applicationContextRef: Context? = null

    @Volatile
    private var settingsStore: SettingsStore? = null

    private val hydratedFromStore = AtomicBoolean(false)

    @Volatile
    private var sharedSqlWriter: SqlTileWriter? = null

    @Volatile
    private var sharedDualWriter: DualTtlTileCacheWriter? = null

    private var persistJob: Job? = null

    /**
     * Pure-JVM helper delegating to [MapTileCachePolicy.computeCacheMaxBytes].
     */
    fun computeCacheMaxBytes(capMb: Int): Long = MapTileCachePolicy.computeCacheMaxBytes(capMb)

    /**
     * Pure-JVM helper delegating to [MapTileCachePolicy.computeTrimTargetBytes].
     */
    fun computeTrimTargetBytes(capMb: Int): Long = MapTileCachePolicy.computeTrimTargetBytes(capMb)

    /**
     * Updates osmdroid's live filesystem tile cache max/trim limits and published stats
     * for the sanitized `250–750 MB` cap.
     */
    fun applyCacheLimitMb(capMb: Int) {
        val sanitizedMb = sanitizeMapTileCacheMaxMb(capMb)
        val maxBytes = MapTileCachePolicy.computeCacheMaxBytes(sanitizedMb)
        val trimBytes = MapTileCachePolicy.computeTrimTargetBytes(sanitizedMb)
        activeMaxBytes.set(maxBytes)
        activeTrimBytes.set(trimBytes)
        runCatching {
            val osmConfig = Configuration.getInstance()
            osmConfig.tileFileSystemCacheMaxBytes = maxBytes
            osmConfig.tileFileSystemCacheTrimBytes = trimBytes
        }
        _stats.update { it.copy(maxBytes = maxBytes) }
    }

    /**
     * Applies the sanitized `250–750 MB` cap and, when lowered below current on-disk cache usage,
     * performs oldest-first eviction on [Dispatchers.IO] down to [computeTrimTargetBytes].
     */
    suspend fun trimCacheToLimitOnIo(capMb: Int) {
        val sanitizedMb = sanitizeMapTileCacheMaxMb(capMb)
        applyCacheLimitMb(sanitizedMb)
        val maxBytes = MapTileCachePolicy.computeCacheMaxBytes(sanitizedMb)
        val trimTargetBytes = MapTileCachePolicy.computeTrimTargetBytes(sanitizedMb)

        withContext(Dispatchers.IO) {
            val appContext = applicationContextRef
            val currentUsedBytes = if (appContext != null) {
                measureDiskCache(appContext).first
            } else {
                maxOf(_stats.value.usedBytes, runCatching { sharedSqlWriter?.size ?: 0L }.getOrDefault(0L))
            }
            if (currentUsedBytes <= maxBytes) {
                if (appContext != null) {
                    refreshStatsInternal(appContext)
                }
                return@withContext
            }

            var remainingBytes = currentUsedBytes

            // 1. Evict stray filesystem tile files oldest-first by lastModified
            val tileDir = resolveActiveTileCacheDir(appContext)
            if (tileDir != null && tileDir.exists()) {
                val strayFiles = runCatching {
                    tileDir.walkTopDown()
                        .filter { it.isFile && !it.name.startsWith("cache.db") }
                        .sortedBy { it.lastModified() }
                        .toList()
                }.getOrDefault(emptyList())
                for (file in strayFiles) {
                    if (remainingBytes <= trimTargetBytes) break
                    val len = file.length().coerceAtLeast(0L)
                    if (runCatching { file.delete() }.getOrDefault(false)) {
                        remainingBytes = (remainingBytes - len).coerceAtLeast(0L)
                    }
                }
            }

            // 2. Ask osmdroid's SqlTileWriter to run its oldest-first cleanup against updated trimBytes
            if (remainingBytes > trimTargetBytes) {
                runCatching { getOrCreateSqlWriter().runCleanupOperation() }
                remainingBytes = if (appContext != null) {
                    measureDiskCache(appContext).first
                } else {
                    runCatching { sharedSqlWriter?.size ?: remainingBytes }.getOrDefault(remainingBytes)
                }
            }

            // 3. Enforce deterministic oldest-first SQLite eviction if cache.db still exceeds cap
            if (remainingBytes > maxBytes && tileDir != null) {
                val dbFile = File(tileDir, "cache.db")
                if (dbFile.exists() && dbFile.isFile) {
                    evictOldestSqliteTiles(dbFile, trimTargetBytes)
                }
            }

            if (appContext != null) {
                refreshStatsInternal(appContext)
            } else {
                val refreshedSize = runCatching { sharedSqlWriter?.size ?: remainingBytes }.getOrDefault(remainingBytes)
                _stats.update { it.copy(usedBytes = refreshedSize.coerceAtLeast(0L), maxBytes = maxBytes) }
            }
        }
    }

    private fun resolveActiveTileCacheDir(appContext: Context?): File? {
        if (appContext != null) {
            return File(resolveDurableOsmBaseDir(appContext), "tiles")
        }
        return runCatching { Configuration.getInstance().osmdroidTileCache }.getOrNull()
    }

    private fun evictOldestSqliteTiles(dbFile: File, trimTargetBytes: Long) {
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            var deletedAny = false
            val avgBytes = avgTileBytes.get().coerceIn(4_096L, 250_000L)
            var estimatedBytes = dbFile.length()
            var iterations = 0
            while (estimatedBytes > trimTargetBytes && iterations < 512) {
                iterations++
                val rowsRemoved = runCatching {
                    db.compileStatement(
                        "DELETE FROM tiles WHERE rowid IN (" +
                            "SELECT rowid FROM tiles ORDER BY COALESCE(expires, 0) ASC, rowid ASC LIMIT 256" +
                            ")"
                    ).use { stmt -> stmt.executeUpdateDelete() }
                }.getOrDefault(0)
                if (rowsRemoved <= 0) break
                deletedAny = true
                estimatedBytes = (estimatedBytes - rowsRemoved.toLong() * avgBytes).coerceAtLeast(0L)
            }
            if (deletedAny) {
                runCatching { db.execSQL("VACUUM") }
            }
        } catch (_: Exception) {
            // Non-fatal: osmdroid will continue managing cache.db on subsequent writes
        } finally {
            runCatching { db?.close() }
        }
    }

    fun resolveDurableOsmBaseDir(context: Context): File {
        val parent = runCatching { context.noBackupFilesDir }.getOrNull() ?: context.filesDir
        return File(parent, "osmdroid").apply { mkdirs() }
    }

    fun init(context: Context) {
        val appContext = context.applicationContext
        applicationContextRef = appContext
        applyCacheLimitMb(RadarAppState.settings.value.clampedMapTileCacheMaxMb)
        val store = settingsStore ?: synchronized(this) {
            settingsStore ?: SettingsStore(appContext).also { settingsStore = it }
        }

        // Hydrate persisted counters from DataStore (with one-time legacy SharedPreferences migration)
        if (hydratedFromStore.compareAndSet(false, true)) {
            scope.launch {
                runCatching {
                    val persisted = store.getMapTileCacheCounters()
                    val legacyPrefs = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
                    val legacyApi = legacyPrefs.getLong(KEY_API_CALLS_SAVED, 0L).coerceAtLeast(0L)
                    val legacyNet = legacyPrefs.getLong(KEY_NETWORK_FETCHES, 0L).coerceAtLeast(0L)
                    val legacyBytes = legacyPrefs.getLong(KEY_ESTIMATED_BYTES_SAVED, 0L).coerceAtLeast(0L)
                    val legacyAvg = legacyPrefs.getLong(
                        KEY_AVG_TILE_BYTES,
                        MapTileCachePolicy.DEFAULT_AVG_TILE_BYTES
                    ).coerceIn(4_096L, 250_000L)

                    val baseApi = maxOf(persisted.apiCallsSaved, legacyApi)
                    val baseNet = maxOf(persisted.networkFetches, legacyNet)
                    val baseBytes = maxOf(persisted.estimatedBytesSaved, legacyBytes)
                    val resolvedAvg = if (persisted.apiCallsSaved > 0L || persisted.networkFetches > 0L) {
                        persisted.avgTileBytes
                    } else {
                        legacyAvg
                    }

                    // Add persisted baseline onto any early hits already accumulated during cold start
                    if (baseApi > 0L) apiCallsSavedCount.addAndGet(baseApi)
                    if (baseNet > 0L) networkFetchesCount.addAndGet(baseNet)
                    if (baseBytes > 0L) estimatedBytesSavedCount.addAndGet(baseBytes)
                    avgTileBytes.set(resolvedAvg.coerceIn(4_096L, 250_000L))
                    publishCounters()

                    // Migrate legacy SharedPreferences counts into DataStore if needed
                    if (legacyApi > persisted.apiCallsSaved ||
                        legacyNet > persisted.networkFetches ||
                        legacyBytes > persisted.estimatedBytesSaved
                    ) {
                        persistCountersNow()
                    }
                }

                // Remove legacy cacheDir/osmdroid tiles in the background so device storage isn't doubled
                runCatching {
                    val legacyDir = File(appContext.cacheDir, "osmdroid")
                    if (legacyDir.exists() && legacyDir.absolutePath != resolveDurableOsmBaseDir(appContext).absolutePath) {
                        legacyDir.deleteRecursively()
                    }
                }
                refreshStatsInternal(appContext)
            }
        }
    }

    @Volatile
    internal var customBaseTileBitmapLoader: ((isDark: Boolean, zoom: Int, tileX: Int, tileY: Int) -> android.graphics.Bitmap?)? = null

    fun createTileProvider(
        context: Context,
        tileSource: ITileSource
    ): MapTileProviderBasic {
        val appContext = context.applicationContext
        applicationContextRef = appContext
        if (settingsStore == null) init(appContext)
        val writer = getOrCreateSharedWriter()
        return DualTtlMapTileProvider(appContext, tileSource, writer)
    }

    /**
     * Synchronously reads a cached static base map tile ([MapTileCachePolicy.TileCategory.STATIC_MAP]:
     * `"TomTomBasicNight"` or `"TomTomBasicMain"`) from the local 21-day SQLite disk cache without
     * performing any network requests and without loading live traffic, weather, heatmap, or geofence
     * overlays. Returns `null` when the tile is not yet cached on disk.
     */
    fun loadCachedBaseTileBitmap(
        isDark: Boolean,
        zoom: Int,
        tileX: Int,
        tileY: Int
    ): android.graphics.Bitmap? {
        customBaseTileBitmapLoader?.let { loader ->
            return loader(isDark, zoom, tileX, tileY)
        }
        val safeZoom = zoom.coerceIn(1, 20)
        val maxTileCoord = (1 shl safeZoom) - 1
        if (tileX !in 0..maxTileCoord || tileY !in 0..maxTileCoord) return null
        return runCatching {
            val writer = getOrCreateSharedWriter()
            val tileIndex = org.osmdroid.util.MapTileIndex.getTileIndex(safeZoom, tileX, tileY)
            val baseSource = com.example.auto.MapThemeResolver.tomTomBasicTileSource(
                isDark = isDark,
                apiKey = "local_cache_lookup"
            )
            // Enforce static map category only (never traffic or weather overlay tiles)
            if (MapTileCachePolicy.classifySource(baseSource.name()) == MapTileCachePolicy.TileCategory.STATIC_MAP) {
                val tomTomDrawable = writer.loadTile(baseSource, tileIndex)
                val tomTomBitmap = (tomTomDrawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled }
                if (tomTomBitmap != null) return@runCatching tomTomBitmap
            }
            // Fall back to namespaced local OSM static tile cache without network I/O
            val osmSource = com.example.auto.MapThemeResolver.osmFallbackTileSource(isDark = isDark)
            val osmDrawable = writer.loadTile(osmSource, tileIndex)
            (osmDrawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled }
        }.getOrNull()
    }

    /**
     * Returns `true` if cached TomTom static map tiles already exist in the local SQLite tile
     * cache so unconfigured/zero-key sessions can continue reading cached tiles without network
     * requests or overwriting existing cache files.
     */
    fun hasCachedStaticTiles(): Boolean {
        if (_stats.value.cachedTileCount > 0L) return true
        val writer = sharedSqlWriter ?: return false
        return runCatching {
            writer.getRowCount("TomTomBasicNight") > 0L ||
                writer.getRowCount("TomTomBasicMain") > 0L ||
                writer.getRowCount("TomTomSatelliteMain") > 0L
        }.getOrDefault(false)
    }

    fun refreshStatsAsync(context: Context) {
        val appContext = context.applicationContext
        applicationContextRef = appContext
        if (settingsStore == null) init(appContext)
        scope.launch {
            refreshStatsInternal(appContext)
        }
    }

    fun clearCacheAsync(context: Context) {
        val appContext = context.applicationContext
        applicationContextRef = appContext
        if (settingsStore == null) init(appContext)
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

            persistCountersNow()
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

    fun flushCountersAsync() {
        if (settingsStore == null) return
        scope.launch {
            persistCountersNow()
        }
    }

    internal suspend fun persistCountersNow() {
        val store = settingsStore ?: return
        runCatching {
            store.saveMapTileCacheCounters(
                SettingsStore.PersistedMapTileCacheCounters(
                    apiCallsSaved = apiCallsSavedCount.get(),
                    networkFetches = networkFetchesCount.get(),
                    estimatedBytesSaved = estimatedBytesSavedCount.get(),
                    avgTileBytes = avgTileBytes.get()
                )
            )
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
                allowDetachDelegate = false,
                allowStaleStaticFallback = true
            ).also { sharedDualWriter = it }
        }
    }

    private fun refreshStatsInternal(context: Context) {
        val (used, count) = measureDiskCache(context)
        _stats.update {
            it.copy(
                usedBytes = used,
                maxBytes = activeMaxBytes.get(),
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
            delay(800L)
            persistCountersNow()
        }
    }

    internal fun resetForTesting(statsOverride: MapTileCacheStats = MapTileCacheStats()) {
        persistJob?.cancel()
        persistJob = null
        customBaseTileBitmapLoader = null
        applicationContextRef = null
        hydratedFromStore.set(false)
        settingsStore = null
        apiCallsSavedCount.set(statsOverride.apiCallsSaved)
        networkFetchesCount.set(statsOverride.networkFetches)
        estimatedBytesSavedCount.set(statsOverride.estimatedBytesSaved)
        avgTileBytes.set(MapTileCachePolicy.DEFAULT_AVG_TILE_BYTES)
        activeMaxBytes.set(statsOverride.maxBytes)
        activeTrimBytes.set(MapTileCachePolicy.computeTrimTargetBytes(DEFAULT_MAP_TILE_CACHE_MAX_MB))
        _stats.value = statsOverride
    }
}
