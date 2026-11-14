package com.example

import android.app.Application
import android.util.Log
import com.example.service.MapsConfig
import com.example.state.RadarAppState
import com.example.state.SettingsStore
import com.google.android.libraries.places.api.Places
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class RadarHudApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()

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

        // Initialize Google Places SDK (New) with MAPS_API_KEY from Secrets/BuildConfig or manifest
        if (!MapsConfig.ensurePlacesInitialized(this)) {
            Log.w("RadarHudApp", "Places initialization pending valid MAPS_API_KEY")
        }
    }
}
