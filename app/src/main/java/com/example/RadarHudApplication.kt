package com.example

import android.app.Application
import com.example.service.NavigatorHolder
import com.example.state.RadarAppState
import com.example.state.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import java.io.File

class RadarHudApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()

        // Load osmdroid config FIRST, then enforce unique User-Agent and app-private cacheDir
        runCatching {
            val osmConfig = Configuration.getInstance()
            osmConfig.load(this, getSharedPreferences("osmdroid_prefs", MODE_PRIVATE))
            osmConfig.userAgentValue = "$packageName/${BuildConfig.VERSION_NAME}"
            val osmBase = File(cacheDir, "osmdroid").apply { mkdirs() }
            val tileCache = File(osmBase, "tiles").apply { mkdirs() }
            osmConfig.osmdroidBasePath = osmBase
            osmConfig.osmdroidTileCache = tileCache
            osmConfig.expirationOverrideDuration = 7L * 24L * 60L * 60L * 1000L
            osmConfig.tileDownloadThreads = 4.toShort()
            osmConfig.tileFileSystemThreads = 4.toShort()
        }

        // Load persisted preferences and recent destinations into shared state early
        val settingsStore = SettingsStore(this)
        val recentsStore = com.example.state.RecentDestinationsStore(this)
        appScope.launch {
            runCatching {
                val saved = settingsStore.settingsFlow.first()
                RadarAppState.updateSettings(saved)
            }
            runCatching {
                val recents = recentsStore.recentDestinationsFlow.first()
                RadarAppState.updateRecentDestinations(recents)
            }
        }
        appScope.launch {
            runCatching {
                com.example.auto.MapThemeResolver.probeAndSelectBestTileProviderAsync()
            }
        }

        NavigatorHolder.initializeInBackground(this)
    }
}
