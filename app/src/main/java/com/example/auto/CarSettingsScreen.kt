package com.example.auto

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.service.RadarForegroundService
import com.example.state.AppThemeMode
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.SabreStatus
import com.example.state.SettingsStore
import com.example.state.UnidenConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Dedicated Android Auto Settings hub strictly respecting Car App Library host limits:
 * - Exactly 6 scannable rows (fits safely within Android Auto's 6-item driving list cap)
 * - 2-action ActionStrip (1 labeled Mute/Unmute button + 1 icon-only Radar Bands button)
 *
 * Covers:
 * 1. Day / Night / System theme mode (cycles & persists)
 * 2. Spoken TTS alerts toggle + Mute status
 * 3. Map style & radar overlays (opens CarMapThemeScreen)
 * 4. Auto-lockout & speed-mute thresholds (opens CarDrivingFiltersScreen)
 * 5. Uniden R8 BLE connection & scan trigger
 * 6. WZSabre / road alerts status & instant poll
 */
class CarSettingsScreen(carContext: CarContext) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsStore = SettingsStore(carContext.applicationContext)

    private var settings: RadarHudSettings = RadarAppState.settings.value
    private var unidenState: UnidenConnectionState = RadarAppState.unidenConnectionState.value
    private var sabreStatus: SabreStatus = RadarAppState.sabreStatus.value
    private var aheadCount: Int = RadarAppState.filteredSabreAlerts.value.size
    private var isMuted: Boolean = RadarAppState.r8Muted.value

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
        RadarAppState.unidenConnectionStateLiveData.observe(this) { state ->
            unidenState = state
            invalidate()
        }
        RadarAppState.filteredSabreAlertsLiveData.observe(this) { list ->
            aheadCount = list.size
            sabreStatus = RadarAppState.sabreStatus.value
            invalidate()
        }
        screenScope.launch {
            RadarAppState.r8Muted.collect { muted ->
                if (muted != isMuted) {
                    isMuted = muted
                    invalidate()
                }
            }
        }
    }

    internal fun cycleAppThemeMode(): AppThemeMode {
        val next = settings.appThemeMode.next()
        val syncedMapStyle = when (next) {
            AppThemeMode.DAY -> MapStyleMode.LIGHT
            AppThemeMode.NIGHT -> MapStyleMode.DARK
            AppThemeMode.SYSTEM -> MapStyleMode.AUTO
        }
        val syncedViewTheme = when {
            next == AppThemeMode.DAY && settings.mapViewTheme == MapViewTheme.STEALTH_DARK ->
                MapViewTheme.AUTO_ADAPTIVE
            next == AppThemeMode.NIGHT && settings.mapViewTheme == MapViewTheme.DAYLIGHT_CRISP ->
                MapViewTheme.AUTO_ADAPTIVE
            else -> settings.mapViewTheme
        }
        val updated = settings.copy(
            appThemeMode = next,
            mapStyleMode = syncedMapStyle,
            mapViewTheme = syncedViewTheme
        )
        persistSettings(updated, "Theme: ${next.label}")
        return next
    }

    internal fun toggleSpokenAlerts(enabled: Boolean) {
        val updated = settings.copy(ttsEnabled = enabled)
        persistSettings(updated, if (enabled) "Spoken Alerts: ON" else "Spoken Alerts: OFF")
    }

    private fun persistSettings(updated: RadarHudSettings, toast: String) {
        settings = updated
        RadarAppState.updateSettings(updated)
        screenScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveSettings(updated) }
        }
        CarToast.makeText(carContext, toast, CarToast.LENGTH_SHORT).show()
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val current = settings
        val overlaysCount = listOf(
            current.showTrafficLayer,
            current.showHeatmapLayer,
            current.showSabreHeatmapLayer,
            current.showWeatherRadarLayer,
            current.showAircraftLayer
        ).count { it }

        val r8Subtitle = when (val s = unidenState) {
            is UnidenConnectionState.Connected -> "Connected: ${s.deviceName} • Tap to rescan"
            is UnidenConnectionState.Scanning -> "Scanning nearby Uniden R8 BLE..."
            is UnidenConnectionState.Connecting -> "Connecting to ${s.deviceName}..."
            is UnidenConnectionState.Error -> "Link retry needed • Tap to scan"
            else -> "Standby • Tap to scan for Uniden R8"
        }

        val sabreSubtitle = when (sabreStatus) {
            SabreStatus.PLUGIN_ACTIVE -> "WZSabre Active • $aheadCount alerts ahead • Tap to refresh"
            SabreStatus.ERROR -> "WZSabre retry needed • Tap to poll now"
            SabreStatus.IDLE -> "Idle • Tap to poll WZSabre alerts"
        }

        val quietSummary = if (current.lowSpeedQuietMph > 0) {
            "Quiet <${current.lowSpeedQuietMph} mph"
        } else {
            "Quiet speed Off"
        }

        val listBuilder = ItemList.Builder()
            // Row 1: Day / Night / System Theme
            .addItem(
                Row.Builder()
                    .setTitle("App & Map Theme: ${current.appThemeMode.shortLabel}")
                    .addText("Tap to switch System / Day / Night")
                    .setOnClickListener {
                        cycleAppThemeMode()
                    }
                    .build()
            )
            // Row 2: Spoken Audio Alerts (Native Car Toggle)
            .addItem(
                Row.Builder()
                    .setTitle("Spoken Alerts (TTS)")
                    .addText("R8 Audio: ${if (isMuted) "MUTED" else "ACTIVE"} • Ducking ${if (current.audioDuckingEnabled) "ON" else "OFF"}")
                    .setToggle(
                        Toggle.Builder { isChecked ->
                            toggleSpokenAlerts(isChecked)
                        }.setChecked(current.ttsEnabled).build()
                    )
                    .build()
            )
            // Row 3: Map Style & Overlays (includes Heading-Up / North-Up toggle)
            .addItem(
                Row.Builder()
                    .setTitle("Map Style & Orientation")
                    .addText(
                        "${current.mapViewTheme.shortLabel} • ${if (current.mapHeadingUp) "Heading-Up" else "North-Up"} • $overlaysCount overlays"
                    )
                    .setBrowsable(true)
                    .setOnClickListener {
                        screenManager.push(CarMapThemeScreen(carContext))
                    }
                    .build()
            )
            // Row 4: Quiet, Silent Low-Level Alerts & Auto-Lockout
            .addItem(
                Row.Builder()
                    .setTitle("Quiet & Silent Alert Filters")
                    .addText(
                        buildString {
                            append(if (current.silentLowLevelAlerts) "Silent Low ON" else "Silent Low OFF")
                            val bands = listOfNotNull(
                                "X".takeIf { current.silentXBandAlerts },
                                "K".takeIf { current.silentKBandAlerts }
                            ).joinToString("/")
                            if (bands.isNotBlank()) append(" • Mute $bands")
                            append(" • $quietSummary")
                        }
                    )
                    .setBrowsable(true)
                    .setOnClickListener {
                        screenManager.push(CarDrivingFiltersScreen(carContext))
                    }
                    .build()
            )
            // Row 5: Uniden R8 BLE Scan / Link
            .addItem(
                Row.Builder()
                    .setTitle("Uniden R8 Radar")
                    .addText(r8Subtitle)
                    .setOnClickListener {
                        runCatching { RadarForegroundService.start(carContext.applicationContext) }
                        RadarAppState.startBleScan()
                        CarToast.makeText(carContext, "Scanning for Uniden R8...", CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )
            // Row 6: WZSabre Status & Road Alerts
            .addItem(
                Row.Builder()
                    .setTitle("WZSabre & Road Alerts")
                    .addText(sabreSubtitle)
                    .setOnClickListener {
                        runCatching { RadarForegroundService.start(carContext.applicationContext) }
                        RadarAppState.triggerSabrePollNow()
                        CarToast.makeText(carContext, "Refreshing WZSabre alerts...", CarToast.LENGTH_SHORT).show()
                    }
                    .build()
            )

        // ActionStrip: strictly max 2 actions, max 1 labeled button
        val searchIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_route_search)
        ).build()
        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(if (isMuted) "Unmute" else "Mute")
                    .setOnClickListener {
                        runCatching { RadarForegroundService.start(carContext.applicationContext) }
                        val fb = RadarAppState.sendR8Mute()
                        CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(searchIcon)
                    .setOnClickListener {
                        if (RadarAppState.isSimulationLoopActive.value) {
                            CarToast.makeText(
                                carContext,
                                "Route search locked during simulation loop",
                                CarToast.LENGTH_SHORT
                            ).show()
                            return@setOnClickListener
                        }
                        screenManager.push(DestinationSearchScreen(carContext))
                    }
                    .build()
            )
            .build()

        return ListTemplate.Builder()
            .setTitle("Settings")
            .setHeaderAction(Action.BACK)
            .setActionStrip(actionStrip)
            .setSingleList(listBuilder.build())
            .build()
    }
}
