package com.example.auto

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Dedicated 5-row Android Auto screen (strictly <= 6 rows) controlling:
 * 1. 7-Day Map Breadcrumbs trail layer toggle
 * 2. Clear 7-Day Breadcrumb Trail action
 * 3. Altitude in Top-Right Status Pill toggle
 * 4. Speed Camera Alerts toggle
 * 5. Red-Light Camera Alerts toggle
 */
class CarHudAndCameraSettingsScreen(carContext: CarContext) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsStore = SettingsStore(carContext.applicationContext)

    private var settings: RadarHudSettings = RadarAppState.settings.value
    private var breadcrumbCount: Int = RadarAppState.breadcrumbSegmentCount.value
    private var cameraCount: Int = RadarAppState.trafficCameras.value.size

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
        screenScope.launch {
            RadarAppState.breadcrumbSegmentCount.collect { count ->
                if (count != breadcrumbCount) {
                    breadcrumbCount = count
                    invalidate()
                }
            }
        }
        screenScope.launch {
            RadarAppState.trafficCameras.collect { cams ->
                if (cams.size != cameraCount) {
                    cameraCount = cams.size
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
        val listBuilder = ItemList.Builder()
            // Row 1: 7-Day Map Breadcrumbs toggle
            .addItem(
                Row.Builder()
                    .setTitle("7-Day Map Breadcrumbs")
                    .addText("Cyan-to-amber repeat route trails ($breadcrumbCount segments)")
                    .setToggle(
                        Toggle.Builder { checked ->
                            persistSettings(
                                current.copy(showBreadcrumbs7Day = checked),
                                "7-Day Breadcrumbs: ${if (checked) "ON" else "OFF"}"
                            )
                        }.setChecked(current.showBreadcrumbs7Day).build()
                    )
                    .build()
            )
            // Row 2: Clear 7-Day Breadcrumb Trail
            .addItem(
                Row.Builder()
                    .setTitle("Clear 7-Day Trail")
                    .addText("Erase all recorded breadcrumb history from map")
                    .setOnClickListener {
                        RadarAppState.requestClearBreadcrumbs7Day()
                        CarToast.makeText(carContext, "7-Day Breadcrumb Trail cleared", CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )
            // Row 3: Show Altitude in Top-Right Status Pill
            .addItem(
                Row.Builder()
                    .setTitle("Altitude in Status Pill")
                    .addText("Display current elevation alongside average speed")
                    .setToggle(
                        Toggle.Builder { checked ->
                            persistSettings(
                                current.copy(showAltitudeInStatusPill = checked),
                                "Status Pill Altitude: ${if (checked) "ON" else "OFF"}"
                            )
                        }.setChecked(current.showAltitudeInStatusPill).build()
                    )
                    .build()
            )
            // Row 4: Speed Camera Alerts
            .addItem(
                Row.Builder()
                    .setTitle("Speed Camera Alerts")
                    .addText("OSM + SABRE cached speed cameras ($cameraCount nearby)")
                    .setToggle(
                        Toggle.Builder { checked ->
                            persistSettings(
                                current.copy(speedCameraAlertsEnabled = checked),
                                "Speed Camera Alerts: ${if (checked) "ON" else "OFF"}"
                            )
                        }.setChecked(current.speedCameraAlertsEnabled).build()
                    )
                    .build()
            )
            // Row 5: Red-Light Camera Alerts
            .addItem(
                Row.Builder()
                    .setTitle("Red-Light Camera Alerts")
                    .addText("Intersection enforcement cameras on map & audio")
                    .setToggle(
                        Toggle.Builder { checked ->
                            persistSettings(
                                current.copy(redLightCameraAlertsEnabled = checked),
                                "Red-Light Camera Alerts: ${if (checked) "ON" else "OFF"}"
                            )
                        }.setChecked(current.redLightCameraAlertsEnabled).build()
                    )
                    .build()
            )
            // Row 6: Mach-E Headlight Mode & Instrument Cluster TBT
            .addItem(
                Row.Builder()
                    .setTitle("Headlights & Cluster TBT")
                    .addText(
                        "Mach-E: ${current.machEHeadlightMode.shortLabel} (${current.headlightSolarOffsetMinutes}m) • " +
                            "Cluster: ${current.clusterTbtMode.shortLabel}"
                    )
                    .setBrowsable(true)
                    .setOnClickListener {
                        screenManager.push(CarClusterAndHeadlightSettingsScreen(carContext))
                    }
                    .build()
            )

        return ListTemplate.Builder()
            .setTitle("HUD, Trails & Cameras")
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}
