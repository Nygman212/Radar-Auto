package com.example

import android.app.Application
import android.content.Context
import com.example.service.MapTileCacheManager
import com.example.service.MasterBackupManager
import com.example.service.NavigatorHolder
import com.example.state.DEFAULT_MAP_TILE_CACHE_MAX_MB
import com.example.state.RadarAppState
import com.example.state.SettingsStore
import com.example.state.sanitizeMapTileCacheMaxMb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.config.IConfigurationProvider
import java.io.File

class RadarHudApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        com.example.service.ApiKeyVault.ensureInitialized(this)
        com.example.service.CrashRingBuffer.install(this)
        com.example.service.SelfModeDriveReplayEngine.resetOnProcessStart()

        // Load osmdroid config FIRST, then enforce unique User-Agent, durable noBackupFilesDir,
        // 21-day static tile retention, and bounded 250-750 MB (default 500 MB) LRU disk cache limits.
        runCatching {
            val mirroredCapMb = readMirroredMapTileCacheLimitMb(this)
            configureOsmDroidTileCache(this, Configuration.getInstance(), mirroredCapMb)
            MapTileCacheManager.init(this)
            if (mirroredCapMb != null) {
                MapTileCacheManager.applyCacheLimitMb(mirroredCapMb)
            }
        }

        // Load persisted preferences, favorites, and recent destinations into shared state early
        val settingsStore = SettingsStore(this)
        val recentsStore = com.example.state.RecentDestinationsStore(this)
        val favoritesStore = com.example.state.FavoriteDestinationsStore(this)
        val settingsVersionBeforeLoad = RadarAppState.currentSettingsVersion()
        appScope.launch {
            runCatching {
                MasterBackupManager.sweepOrphanedRestoreStagesOnStartup(this@RadarHudApplication)
            }
            runCatching {
                com.example.service.OsmCameraSyncLogger.init(this@RadarHudApplication)
            }
            try {
                val saved = settingsStore.settingsFlow.first()
                RadarAppState.hydrateSettingsIfUnchanged(settingsVersionBeforeLoad, saved)
                val startupCapMb = sanitizeMapTileCacheMaxMb(saved.clampedMapTileCacheMaxMb)
                mirrorMapTileCacheLimitMb(this@RadarHudApplication, startupCapMb)
                MapTileCacheManager.applyCacheLimitMb(startupCapMb)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal startup hydration failure; defaults remain active.
            }
            runCatching {
                val favorites = favoritesStore.favoriteDestinationsFlow.first()
                RadarAppState.updateFavoriteDestinations(favorites)
            }
            runCatching {
                val recents = recentsStore.recentDestinationsFlow.first()
                RadarAppState.updateRecentDestinations(recents)
            }
            runCatching {
                com.example.theme.CockpitThemeRepository(this@RadarHudApplication, settingsStore).hydrate()
            }
        }
        NavigatorHolder.initializeInBackground(this)
    }

    override fun onTerminate() {
        appScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onTerminate()
    }

    companion object {
        private const val OSMDROID_PREFS_NAME = "osmdroid_prefs"
        private const val KEY_MIRRORED_MAP_TILE_CACHE_MAX_MB = "mirrored_map_tile_cache_max_mb"

        const val OSM_TILE_EXPIRATION_MS = com.example.service.MapTileCachePolicy.STATIC_TILE_TTL_MS
        const val OSM_TILE_CACHE_MAX_BYTES = com.example.service.MapTileCachePolicy.CACHE_MAX_BYTES
        const val OSM_TILE_CACHE_TRIM_BYTES = com.example.service.MapTileCachePolicy.CACHE_TRIM_BYTES

        internal fun readMirroredMapTileCacheLimitMb(context: Context): Int? {
            val prefs = context.getSharedPreferences(OSMDROID_PREFS_NAME, Context.MODE_PRIVATE)
            if (!prefs.contains(KEY_MIRRORED_MAP_TILE_CACHE_MAX_MB)) return null
            return sanitizeMapTileCacheMaxMb(
                prefs.getInt(KEY_MIRRORED_MAP_TILE_CACHE_MAX_MB, DEFAULT_MAP_TILE_CACHE_MAX_MB)
            )
        }

        internal fun mirrorMapTileCacheLimitMb(context: Context, capMb: Int): Int {
            val sanitized = sanitizeMapTileCacheMaxMb(capMb)
            runCatching {
                val editor = context.getSharedPreferences(OSMDROID_PREFS_NAME, Context.MODE_PRIVATE).edit()
                if (sanitized == DEFAULT_MAP_TILE_CACHE_MAX_MB) {
                    editor.remove(KEY_MIRRORED_MAP_TILE_CACHE_MAX_MB)
                } else {
                    editor.putInt(KEY_MIRRORED_MAP_TILE_CACHE_MAX_MB, sanitized)
                }
                editor.apply()
            }
            return sanitized
        }

        internal fun configureOsmDroidTileCache(
            context: Context,
            osmConfig: IConfigurationProvider,
            capMb: Int? = null
        ) {
            val prefs = context.getSharedPreferences(OSMDROID_PREFS_NAME, Context.MODE_PRIVATE)
            osmConfig.load(context, prefs)
            osmConfig.userAgentValue = com.example.service.MapsConfig.USER_AGENT
            val osmBase = MapTileCacheManager.resolveDurableOsmBaseDir(context)
            val tileCache = File(osmBase, "tiles").apply { mkdirs() }
            osmConfig.osmdroidBasePath = osmBase
            osmConfig.osmdroidTileCache = tileCache
            // Explicitly override short TomTom HTTP Cache-Control / max-age / no-cache headers
            osmConfig.expirationOverrideDuration = OSM_TILE_EXPIRATION_MS
            osmConfig.expirationExtendedDuration = 0L
            val effectiveCapMb = capMb?.let(::sanitizeMapTileCacheMaxMb)
                ?: readMirroredMapTileCacheLimitMb(context)
            if (effectiveCapMb != null) {
                osmConfig.tileFileSystemCacheMaxBytes = MapTileCacheManager.computeCacheMaxBytes(effectiveCapMb)
                osmConfig.tileFileSystemCacheTrimBytes = MapTileCacheManager.computeTrimTargetBytes(effectiveCapMb)
            } else {
                osmConfig.tileFileSystemCacheMaxBytes = OSM_TILE_CACHE_MAX_BYTES
                osmConfig.tileFileSystemCacheTrimBytes = OSM_TILE_CACHE_TRIM_BYTES
            }
            osmConfig.tileDownloadThreads = 4.toShort()
            osmConfig.tileFileSystemThreads = 4.toShort()
        }
    }
}
