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

        // Load osmdroid config FIRST, then enforce unique User-Agent, app-private cacheDir,
        // and bounded disk tile cache limits (150 MB max / 100 MB trim).
        runCatching {
            configureOsmDroidTileCache(this, Configuration.getInstance())
        }

        // Load persisted preferences, favorites, and recent destinations into shared state early
        val settingsStore = SettingsStore(this)
        val recentsStore = com.example.state.RecentDestinationsStore(this)
        val favoritesStore = com.example.state.FavoriteDestinationsStore(this)
        appScope.launch {
            runCatching {
                val saved = settingsStore.settingsFlow.first()
                RadarAppState.updateSettings(saved)
            }
            runCatching {
                val favorites = favoritesStore.favoriteDestinationsFlow.first()
                RadarAppState.updateFavoriteDestinations(favorites)
            }
            runCatching {
                val recents = recentsStore.recentDestinationsFlow.first()
                RadarAppState.updateRecentDestinations(recents)
            }
        }
        NavigatorHolder.initializeInBackground(this)
    }

    companion object {
        const val OSM_TILE_EXPIRATION_MS = 7L * 24L * 60L * 60L * 1000L
        const val OSM_TILE_CACHE_MAX_BYTES = 150L * 1024L * 1024L
        const val OSM_TILE_CACHE_TRIM_BYTES = 100L * 1024L * 1024L

        internal fun configureOsmDroidTileCache(
            context: Context,
            osmConfig: IConfigurationProvider
        ) {
            osmConfig.load(
                context,
                context.getSharedPreferences("osmdroid_prefs", Context.MODE_PRIVATE)
            )
            osmConfig.userAgentValue = com.example.service.MapsConfig.USER_AGENT
            val osmBase = File(context.cacheDir, "osmdroid").apply { mkdirs() }
            val tileCache = File(osmBase, "tiles").apply { mkdirs() }
            osmConfig.osmdroidBasePath = osmBase
            osmConfig.osmdroidTileCache = tileCache
            osmConfig.expirationOverrideDuration = OSM_TILE_EXPIRATION_MS
            osmConfig.tileFileSystemCacheMaxBytes = OSM_TILE_CACHE_MAX_BYTES
            osmConfig.tileFileSystemCacheTrimBytes = OSM_TILE_CACHE_TRIM_BYTES
            osmConfig.tileDownloadThreads = 4.toShort()
            osmConfig.tileFileSystemThreads = 4.toShort()
        }
    }
}
