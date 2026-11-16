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

        // Configure osmdroid using app-private cacheDir (requires zero external storage permissions)
        runCatching {
            val osmConfig = Configuration.getInstance()
            osmConfig.userAgentValue = "$packageName/${BuildConfig.VERSION_NAME}"
            val osmBase = File(cacheDir, "osmdroid").apply { mkdirs() }
            val tileCache = File(osmBase, "tiles").apply { mkdirs() }
            osmConfig.osmdroidBasePath = osmBase
            osmConfig.osmdroidTileCache = tileCache
            osmConfig.expirationOverrideDuration = 7L * 24L * 60L * 60L * 1000L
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

        NavigatorHolder.initializeInBackground(this)
    }
}
