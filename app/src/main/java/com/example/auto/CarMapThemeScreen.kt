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
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.service.MapsConfig
import com.example.service.NavigatorHolder
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android Auto 1-tap TomTom Map Style, Route Preferences & Layer Switcher.
 * Lets drivers switch between Auto, TomTom Night, TomTom Day, and Satellite Hybrid,
 * manage Route POIs, and toggle Orbis Live Traffic, Avoid Tolls, Avoid Highways,
 * Heading-Up, R8 RF Heatmap, and SABRE Trap Heatmap directly from the car display.
 */
class CarMapThemeScreen(carContext: CarContext) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsStore = SettingsStore(carContext.applicationContext)

    private var currentSettings: RadarHudSettings = RadarAppState.settings.value
    private var overlaysOnly: Boolean = false

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                screenScope.cancel()
            }
        })

        screenScope.launch {
            RadarAppState.settings.collect { updated ->
                if (updated != currentSettings) {
                    currentSettings = updated
                    invalidate()
                }
            }
        }
    }

    internal fun selectMapTheme(theme: MapViewTheme) {
        val nextStyleMode = when (theme) {
            MapViewTheme.AUTO_ADAPTIVE -> MapStyleMode.AUTO
            MapViewTheme.STEALTH_DARK -> MapStyleMode.DARK
            MapViewTheme.DAYLIGHT_CRISP -> MapStyleMode.LIGHT
            else -> currentSettings.mapStyleMode
        }
        val updated = currentSettings.copy(
            mapViewTheme = theme,
            mapStyleMode = nextStyleMode
        )
        persistSettings(updated, "Map Theme: ${theme.shortLabel}")
    }

    internal fun cycleToNextTheme(): MapViewTheme {
        val all = MapViewTheme.PRIMARY_THEMES
        val currentNormalized = currentSettings.mapViewTheme.normalizedForTomTom()
        val idx = all.indexOf(currentNormalized).coerceAtLeast(0)
        val next = all[(idx + 1) % all.size]
        selectMapTheme(next)
        return next
    }

    internal fun toggleLayer(
        label: String,
        transform: (RadarHudSettings) -> RadarHudSettings,
        isEnabledAfter: (RadarHudSettings) -> Boolean
    ) {
        val updated = transform(currentSettings)
        val stateLabel = if (isEnabledAfter(updated)) "ON" else "OFF"
        persistSettings(updated, "$label: $stateLabel")
    }

    internal fun toggleRoutePreference(
        label: String,
        transform: (RadarHudSettings) -> RadarHudSettings,
        isEnabledAfter: (RadarHudSettings) -> Boolean
    ) {
        val updated = transform(currentSettings)
        val stateLabel = if (isEnabledAfter(updated)) "ON" else "OFF"
        persistSettings(updated, "$label: $stateLabel")
        NavigatorHolder.recalculateForRoutePreferences()
    }

    private fun persistSettings(updated: RadarHudSettings, toastMessage: String) {
        currentSettings = updated
        RadarAppState.updateSettings(updated)
        screenScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveSettings(updated) }
        }
        CarToast.makeText(carContext, toastMessage, CarToast.LENGTH_SHORT).show()
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val settings = currentSettings
        val templateBuilder = ListTemplate.Builder()
            .setTitle(if (overlaysOnly) "Map Overlays" else "Maps & Layers")
            .setHeaderAction(Action.BACK)

        // ListTemplate ActionStrip: max 2 actions, max 1 labeled button
        val cycleIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_map_layers)
        ).build()
        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(if (overlaysOnly) "HUD & Cams" else "Overlays")
                    .setOnClickListener {
                        if (overlaysOnly) {
                            screenManager.push(CarHudAndCameraSettingsScreen(carContext))
                        } else {
                            overlaysOnly = true
                            invalidate()
                        }
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(cycleIcon)
                    .setOnClickListener {
                        if (overlaysOnly) {
                            overlaysOnly = false
                            invalidate()
                        } else {
                            cycleToNextTheme()
                        }
                    }
                    .build()
            )
            .build()
        templateBuilder.setActionStrip(actionStrip)

        if (overlaysOnly) {
            val tomTomConfigured = MapsConfig.hasConfiguredTomTomKey()
            val trafficSubtitle = if (tomTomConfigured) {
                "TomTom Orbis live flow, incidents & ETA delays"
            } else {
                "Add a TomTom key in Settings → API Keys & Integrations to enable Orbis traffic"
            }
            val overlayListBuilder = ItemList.Builder()
                .addItem(
                    Row.Builder()
                        .setTitle("Map Orientation: ${if (settings.mapHeadingUp) "Heading-Up" else "North-Up"}")
                        .addText(
                            if (settings.mapHeadingUp) {
                                "Map rotates in direction of travel • Tap for North-Up"
                            } else {
                                "Map locked North-Up • Tap for Heading-Up"
                            }
                        )
                        .setOnClickListener {
                            val updated = currentSettings.copy(mapHeadingUp = !currentSettings.mapHeadingUp)
                            persistSettings(
                                updated,
                                if (updated.mapHeadingUp) "Map Orientation: Heading-Up" else "Map Orientation: North-Up"
                            )
                        }
                        .build()
                )
                .addItem(
                    Row.Builder()
                        .setTitle("Orbis Live Traffic: ${if (settings.showTrafficLayer) "ON" else "OFF"}")
                        .addText(trafficSubtitle)
                        .setOnClickListener {
                            toggleLayer(
                                label = "Orbis Live Traffic",
                                transform = { it.copy(showTrafficLayer = !it.showTrafficLayer) },
                                isEnabledAfter = { it.showTrafficLayer }
                            )
                        }
                        .build()
                )
                .addItem(
                    Row.Builder()
                        .setTitle("Speed Auto-Zoom: ${if (settings.speedAutoZoomEnabled) "ON" else "OFF"}")
                        .addText("Zoom in at low speed, zoom out on highway • Pauses on manual zoom")
                        .setOnClickListener {
                            toggleLayer(
                                label = "Speed Auto-Zoom",
                                transform = { it.copy(speedAutoZoomEnabled = !it.speedAutoZoomEnabled) },
                                isEnabledAfter = { it.speedAutoZoomEnabled }
                            )
                        }
                        .build()
                )
                .addItem(
                    Row.Builder()
                        .setTitle(
                            "Route Avoids: " + when {
                                settings.avoidTolls && settings.avoidHighways -> "Tolls & Highways"
                                settings.avoidTolls -> "Tolls Only"
                                settings.avoidHighways -> "Highways Only"
                                else -> "None"
                            }
                        )
                        .addText("Tap to cycle None / Tolls / Highways / Both")
                        .setOnClickListener {
                            val (nextTolls, nextHwys, desc) = when {
                                !currentSettings.avoidTolls && !currentSettings.avoidHighways ->
                                    Triple(true, false, "Avoid Tolls")
                                currentSettings.avoidTolls && !currentSettings.avoidHighways ->
                                    Triple(false, true, "Avoid Highways")
                                !currentSettings.avoidTolls && currentSettings.avoidHighways ->
                                    Triple(true, true, "Avoid Tolls & Highways")
                                else -> Triple(false, false, "Route Avoids: None")
                            }
                            val updated = currentSettings.copy(
                                avoidTolls = nextTolls,
                                avoidHighways = nextHwys
                            )
                            persistSettings(updated, desc)
                            NavigatorHolder.recalculateForRoutePreferences()
                        }
                        .build()
                )
                .addItem(
                    Row.Builder()
                        .setTitle("R8 RF Heatmap: ${if (settings.showHeatmapLayer) "ON" else "OFF"}")
                        .addText("Historical Ka/K/Laser hotspot zones")
                        .setOnClickListener {
                            toggleLayer(
                                label = "R8 RF Heatmap",
                                transform = { it.copy(showHeatmapLayer = !it.showHeatmapLayer) },
                                isEnabledAfter = { it.showHeatmapLayer }
                            )
                        }
                        .build()
                )
                .addItem(
                    Row.Builder()
                        .setTitle("SABRE Trap Heatmap: ${if (settings.showSabreHeatmapLayer) "ON" else "OFF"}")
                        .addText("Recurring police & speed trap corridors")
                        .setOnClickListener {
                            toggleLayer(
                                label = "SABRE Trap Heatmap",
                                transform = { it.copy(showSabreHeatmapLayer = !it.showSabreHeatmapLayer) },
                                isEnabledAfter = { it.showSabreHeatmapLayer }
                            )
                        }
                        .build()
                )
            templateBuilder.setSingleList(overlayListBuilder.build())
        } else {
            val themeListBuilder = ItemList.Builder()
            val activeNormalized = settings.mapViewTheme.normalizedForTomTom()
            // Rows 1..4: 4 TomTom Map Display styles (Auto, TomTom Night, TomTom Day, Satellite Hybrid)
            MapViewTheme.PRIMARY_THEMES.forEach { theme ->
                val isSelected = activeNormalized == theme
                val title = if (isSelected) "${theme.label} • Active" else theme.label
                themeListBuilder.addItem(
                    Row.Builder()
                        .setTitle(title)
                        .addText(theme.description)
                        .setOnClickListener {
                            selectMapTheme(theme)
                        }
                        .build()
                )
            }
            // Row 5: Route POIs (EV, Gas, Food, Banks, Coffee, Rest) & Pit-Stop Picker
            val enabledPois = settings.enabledPoiCategories
            val activeStop = RadarAppState.activePitStop.value
            val poiSubtitle = when {
                activeStop != null -> "Pit-stop active: ${activeStop.name} • Tap to manage"
                enabledPois.isNotEmpty() -> enabledPois.joinToString(", ") { it.shortLabel }
                else -> "EV Charging, Gas, Food, Banks, Coffee, Rest"
            }
            themeListBuilder.addItem(
                Row.Builder()
                    .setTitle("Route POIs (${enabledPois.size} active)")
                    .addText(poiSubtitle)
                    .setBrowsable(true)
                    .setOnClickListener {
                        screenManager.push(CarPoiScreen(carContext))
                    }
                    .build()
            )
            // Row 6: Orbis Traffic, Avoid Tolls/Highways & Tactical Overlays
            val avoidTags = listOfNotNull(
                "No Tolls".takeIf { settings.avoidTolls },
                "No Hwys".takeIf { settings.avoidHighways }
            ).joinToString(" • ")
            val overlaySummary = buildString {
                append("Traffic ${if (settings.showTrafficLayer) "ON" else "OFF"}")
                append(" • ")
                append(if (settings.mapHeadingUp) "Heading-Up" else "North-Up")
                if (avoidTags.isNotBlank()) append(" • $avoidTags")
            }
            themeListBuilder.addItem(
                Row.Builder()
                    .setTitle("Traffic, Routing & Overlays")
                    .addText(overlaySummary)
                    .setBrowsable(true)
                    .setOnClickListener {
                        overlaysOnly = true
                        invalidate()
                    }
                    .build()
            )
            templateBuilder.setSingleList(themeListBuilder.build())
        }

        return templateBuilder.build()
    }
}
