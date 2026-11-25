package com.example.auto

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.overlays.MachEHeadlightController
import com.example.state.ClusterTbtMode
import com.example.state.MachEHeadlightMode
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Dedicated 3-row Android Auto screen (strictly <= 6 rows) controlling:
 * 1. Blue Mach-E Icon Headlight Mode (Sunrise / Sunset vs Auto Android Auto Dark Mode)
 * 2. Sunrise / Sunset Offset (0–100 min, default 60 min)
 * 3. Instrument Cluster Turn-by-Turn Mode (Smart Hybrid Gated vs Always On)
 */
class CarClusterAndHeadlightSettingsScreen(carContext: CarContext) : Screen(carContext) {

    companion object {
        internal val OFFSET_PRESETS_MINUTES: List<Int> = listOf(0, 15, 30, 45, 60, 75, 90, 100)

        internal fun nextOffsetPreset(currentMinutes: Int): Int {
            val clamped = currentMinutes.coerceIn(
                MachEHeadlightController.MIN_OFFSET_MINUTES,
                MachEHeadlightController.MAX_OFFSET_MINUTES
            )
            return OFFSET_PRESETS_MINUTES.firstOrNull { it > clamped } ?: OFFSET_PRESETS_MINUTES.first()
        }
    }

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsStore = SettingsStore(carContext.applicationContext)

    private var settings: RadarHudSettings = RadarAppState.settings.value

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                screenScope.cancel()
            }
        })

        screenScope.launch {
            RadarAppState.settings.collect { updated ->
                if (updated != settings) {
                    settings = updated
                    invalidate()
                }
            }
        }
    }

    private fun persistSettings(updated: RadarHudSettings, toastMessage: String) {
        settings = updated
        RadarAppState.updateSettings(updated)
        screenScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveSettings(updated) }
        }
        CarToast.makeText(carContext, toastMessage, CarToast.LENGTH_SHORT).show()
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val current = settings
        val location = RadarAppState.currentLocation.value
        val headlightsNowOn = MachEHeadlightController.shouldEnableHeadlights(
            mode = current.machEHeadlightMode,
            offsetMinutes = current.headlightSolarOffsetMinutes,
            location = location,
            carIsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
            persistedLatitude = current.lastValidGpsLat,
            persistedLongitude = current.lastValidGpsLng
        )
        val headlightsStateLabel = if (headlightsNowOn) "Headlights ON" else "Daytime (No Headlights)"

        val modeSubtitle = when (current.machEHeadlightMode) {
            MachEHeadlightMode.SUNRISE_SUNSET ->
                "Active: Sunrise / Sunset • $headlightsStateLabel"
            MachEHeadlightMode.AUTO_CAR_DARK_MODE ->
                "Requires Android Auto Day/Night set to Automatic, not Always Dark"
        }

        val validLive = location?.takeIf { MachEHeadlightController.isValidGpsFix(it) }
        val solarSummary = MachEHeadlightController.formatDaytimeWindowSummary(
            latitude = validLive?.latitude,
            longitude = validLive?.longitude,
            offsetMinutes = current.headlightSolarOffsetMinutes,
            persistedLatitude = current.lastValidGpsLat,
            persistedLongitude = current.lastValidGpsLng
        )
        val offsetSubtitle = if (current.machEHeadlightMode == MachEHeadlightMode.SUNRISE_SUNSET) {
            "Current: ${current.headlightSolarOffsetMinutes} min • $solarSummary"
        } else {
            "Current: ${current.headlightSolarOffsetMinutes} min (applies in Sunrise / Sunset mode)"
        }

        val clusterSubtitle = when (current.clusterTbtMode) {
            ClusterTbtMode.SMART_HYBRID_GATED ->
                "Active: Smart Hybrid Gated (3.0 mi / 120s hwy • 750 ft / 25s surface)"
            ClusterTbtMode.ALWAYS_ON ->
                "Active: Always On (continuous instrument cluster TBT)"
        }

        val listBuilder = ItemList.Builder()
            // Row 1: Mach-E Headlight Mode selector
            .addItem(
                Row.Builder()
                    .setTitle("Mach-E Headlight Mode: ${current.machEHeadlightMode.shortLabel}")
                    .addText(modeSubtitle)
                    .setOnClickListener {
                        val nextMode = current.machEHeadlightMode.next()
                        persistSettings(
                            current.copy(machEHeadlightMode = nextMode),
                            "Mach-E Headlights: ${nextMode.label}"
                        )
                    }
                    .build()
            )
            // Row 2: Sunrise / Sunset Offset cycle (0–100 min)
            .addItem(
                Row.Builder()
                    .setTitle("Sunrise / Sunset Offset: ${current.headlightSolarOffsetMinutes} min")
                    .addText(offsetSubtitle)
                    .setOnClickListener {
                        val nextOffset = nextOffsetPreset(current.headlightSolarOffsetMinutes)
                        persistSettings(
                            current.copy(headlightSolarOffsetMinutes = nextOffset),
                            "Sunrise / Sunset Offset: $nextOffset min"
                        )
                    }
                    .build()
            )
            // Row 3: Instrument Cluster TBT Mode toggle
            .addItem(
                Row.Builder()
                    .setTitle("Cluster TBT Mode: ${current.clusterTbtMode.shortLabel}")
                    .addText(clusterSubtitle)
                    .setOnClickListener {
                        val nextClusterMode = current.clusterTbtMode.next()
                        persistSettings(
                            current.copy(clusterTbtMode = nextClusterMode),
                            "Cluster TBT: ${nextClusterMode.label}"
                        )
                    }
                    .build()
            )

        return ListTemplate.Builder()
            .setTitle("Headlights & Cluster TBT")
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}
