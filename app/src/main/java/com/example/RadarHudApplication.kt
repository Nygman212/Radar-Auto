package com.example

import android.app.Application
import android.content.Context
import com.example.service.NavigatorHolder
import com.example.state.RadarAppState
import com.example.state.SettingsStore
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
        // 21-day static tile retention, and bounded 500 MB / 400 MB LRU disk cache limits.
        runCatching {
            configureOsmDroidTileCache(this, Configuration.getInstance())
            com.example.service.MapTileCacheManager.init(this)
        }

        // Load persisted preferences, favorites, and recent destinations into shared state early
        val settingsStore = SettingsStore(this)
        val recentsStore = com.example.state.RecentDestinationsStore(this)
        val favoritesStore = com.example.state.FavoriteDestinationsStore(this)
        val settingsVersionBeforeLoad = RadarAppState.currentSettingsVersion()
        appScope.launch {
            runCatching {
                com.example.service.OsmCameraSyncLogger.init(this@RadarHudApplication)
            }
            runCatching {
                val saved = settingsStore.settingsFlow.first()
                RadarAppState.hydrateSettingsIfUnchanged(settingsVersionBeforeLoad, saved)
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
        const val OSM_TILE_EXPIRATION_MS = com.example.service.MapTileCachePolicy.STATIC_TILE_TTL_MS
        const val OSM_TILE_CACHE_MAX_BYTES = com.example.service.MapTileCachePolicy.CACHE_MAX_BYTES
        const val OSM_TILE_CACHE_TRIM_BYTES = com.example.service.MapTileCachePolicy.CACHE_TRIM_BYTES

        internal fun configureOsmDroidTileCache(
            context: Context,
            osmConfig: IConfigurationProvider
        ) {
            osmConfig.load(
                context,
                context.getSharedPreferences("osmdroid_prefs", Context.MODE_PRIVATE)
            )
            osmConfig.userAgentValue = com.example.service.MapsConfig.USER_AGENT
            val osmBase = com.example.service.MapTileCacheManager.resolveDurableOsmBaseDir(context)
            val tileCache = File(osmBase, "tiles").apply { mkdirs() }
            osmConfig.osmdroidBasePath = osmBase
            osmConfig.osmdroidTileCache = tileCache
            // Explicitly override short TomTom HTTP Cache-Control / max-age / no-cache headers
            osmConfig.expirationOverrideDuration = OSM_TILE_EXPIRATION_MS
            osmConfig.expirationExtendedDuration = 0L
            osmConfig.tileFileSystemCacheMaxBytes = OSM_TILE_CACHE_MAX_BYTES
            osmConfig.tileFileSystemCacheTrimBytes = OSM_TILE_CACHE_TRIM_BYTES
            osmConfig.tileDownloadThreads = 4.toShort()
            osmConfig.tileFileSystemThreads = 4.toShort()
        }
    }
}
