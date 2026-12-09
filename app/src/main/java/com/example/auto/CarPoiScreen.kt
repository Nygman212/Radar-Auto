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
import com.example.service.MapsConfig
import com.example.service.NavigatorHolder
import com.example.state.PoiCategory
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RoutePoi
import com.example.state.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android Auto Route POIs & Pit-Stop Picker strictly respecting Car App Library's 6-row cap:
 * - Categories mode (6 rows): Toggle EV Charging, Gas, Restaurants, Banks, Coffee, Rest/Parking.
 * - Stops Ahead mode (up to 6 rows): Tap any highlighted POI along the route to add it as an
 *   intermediate pit-stop waypoint (`origin -> pitStop -> destination`), or skip an active stop.
 */
class CarPoiScreen(carContext: CarContext) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsStore = SettingsStore(carContext.applicationContext)

    private var currentSettings: RadarHudSettings = RadarAppState.settings.value
    private var routePois: List<RoutePoi> = RadarAppState.routePois.value
    private var activePitStop: RoutePoi? = RadarAppState.activePitStop.value
    internal var showStopsList: Boolean = false
        private set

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
        screenScope.launch {
            RadarAppState.routePois.collect { updated ->
                if (updated != routePois) {
                    routePois = updated
                    if (showStopsList) invalidate()
                }
            }
        }
        screenScope.launch {
            RadarAppState.activePitStop.collect { stop ->
                if (stop != activePitStop) {
                    activePitStop = stop
                    invalidate()
                }
            }
        }
    }

    internal fun togglePoiCategory(category: PoiCategory, enabled: Boolean) {
        val nextSet = if (enabled) {
            currentSettings.enabledPoiCategories + category
        } else {
            currentSettings.enabledPoiCategories - category
        }
        val updated = currentSettings.copy(enabledPoiCategories = nextSet)
        currentSettings = updated
        RadarAppState.updateSettings(updated)
        if (nextSet.isEmpty()) {
            RadarAppState.updateRoutePois(emptyList())
        }
        screenScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveSettings(updated) }
        }
        val stateLabel = if (enabled) "ON" else "OFF"
        CarToast.makeText(carContext, "${category.shortLabel}: $stateLabel", CarToast.LENGTH_SHORT).show()
        invalidate()
    }

    internal fun clearAllPoiCategories() {
        val updated = currentSettings.copy(enabledPoiCategories = emptySet())
        currentSettings = updated
        RadarAppState.updateSettings(updated)
        RadarAppState.updateRoutePois(emptyList())
        screenScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveSettings(updated) }
        }
        CarToast.makeText(carContext, "Route POIs cleared", CarToast.LENGTH_SHORT).show()
        invalidate()
    }

    internal fun selectPitStop(poi: RoutePoi) {
        NavigatorHolder.setPitStopWaypoint(poi)
        val hasDest = RadarAppState.activeDestination.value != null
        val toastMsg = if (hasDest) {
            "Pit-stop added: ${poi.name}"
        } else {
            "Routing to ${poi.name}"
        }
        CarToast.makeText(carContext, toastMsg, CarToast.LENGTH_SHORT).show()
        screenManager.popToRoot()
    }

    override fun onGetTemplate(): Template {
        val enabledCategories = currentSettings.enabledPoiCategories
        val title = if (showStopsList) {
            "Stops Along Route (${routePois.size})"
        } else {
            "Route POIs (${enabledCategories.size} active)"
        }

        // ActionStrip: max 2 actions, max 1 labeled button
        val clearIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_stop_nav)
        ).build()
        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(if (showStopsList) "Categories" else "Stops Ahead")
                    .setOnClickListener {
                        showStopsList = !showStopsList
                        invalidate()
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(clearIcon)
                    .setOnClickListener {
                        if (showStopsList && activePitStop != null) {
                            NavigatorHolder.clearPitStopWaypoint()
                            CarToast.makeText(carContext, "Pit-stop removed", CarToast.LENGTH_SHORT).show()
                            invalidate()
                        } else {
                            clearAllPoiCategories()
                        }
                    }
                    .build()
            )
            .build()

        val listBuilder = ItemList.Builder()
        if (showStopsList) {
            val stop = activePitStop
            var remainingSlots = 6
            if (stop != null) {
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle("Skip Stop: ${stop.name}")
                        .addText("Active pit-stop (${stop.category.shortLabel}) • Tap to resume direct route")
                        .setOnClickListener {
                            NavigatorHolder.clearPitStopWaypoint()
                            CarToast.makeText(carContext, "Skipped ${stop.name}", CarToast.LENGTH_SHORT).show()
                            screenManager.popToRoot()
                        }
                        .build()
                )
                remainingSlots--
            }
            val displayedPois = routePois
                .filterNot { it.id == stop?.id }
                .take(remainingSlots)
            if (displayedPois.isEmpty() && stop == null) {
                val emptyText = when {
                    !MapsConfig.hasConfiguredTomTomKey() ->
                        "Add a TomTom key in Settings → API Keys & Integrations to highlight along-route POIs"
                    enabledCategories.isEmpty() ->
                        "Switch to Categories and toggle EV, Gas, Food, or Banks ON"
                    else ->
                        "Searching for nearby stops along your corridor..."
                }
                listBuilder.setNoItemsMessage(emptyText)
            } else {
                displayedPois.forEach { poi ->
                    val detailLine = listOf(
                        poi.category.shortLabel,
                        poi.formattedDetourLabel(),
                        poi.address.takeIf { it.isNotBlank() }
                    ).filterNotNull().joinToString(" • ")
                    listBuilder.addItem(
                        Row.Builder()
                            .setTitle(poi.name)
                            .addText(detailLine)
                            .setOnClickListener {
                                if (poi.category == PoiCategory.EV_CHARGING) {
                                    screenManager.push(CarEvChargerDetailScreen.fromRoutePoi(carContext, poi))
                                } else {
                                    selectPitStop(poi)
                                }
                            }
                            .build()
                    )
                }
            }
        } else {
            // Exactly 6 rows (1 per PoiCategory) — fits Android Auto's 6-row driving cap cleanly
            PoiCategory.entries.forEach { category ->
                val isEnabled = category in enabledCategories
                val countForCategory = routePois.count { it.category == category }
                val subtitle = when {
                    isEnabled && countForCategory > 0 && category == PoiCategory.EV_CHARGING ->
                        "$countForCategory charger(s) • Live stall availability"
                    isEnabled && countForCategory > 0 -> "$countForCategory stop(s) highlighted on map"
                    isEnabled && !MapsConfig.hasConfiguredTomTomKey() -> "Enabled • Add TomTom key in Settings → API Keys & Integrations"
                    isEnabled -> "Highlighted along route"
                    category == PoiCategory.EV_CHARGING -> "Off • Live open stalls & kW along route"
                    else -> "Off • Toggle to show on map"
                }
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(category.label)
                        .addText(subtitle)
                        .setToggle(
                            Toggle.Builder { isChecked ->
                                togglePoiCategory(category, isChecked)
                            }.setChecked(isEnabled).build()
                        )
                        .build()
                )
            }
        }

        return ListTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .setActionStrip(actionStrip)
            .setSingleList(listBuilder.build())
            .build()
    }
}
