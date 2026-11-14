package com.example.auto

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.net.Uri
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.service.RadarForegroundService
import com.example.state.RadarAppState
import com.example.state.RouteDestination

/**
 * Android Auto entry point for RadarHUD navigation templates, VirtualDisplay map projection,
 * and live Uniden R8 + SABRE telemetry screens.
 */
class RadarCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        return if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }
    }

    override fun onCreateSession(): Session = object : Session() {

        init {
            lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    RadarAppState.onCarConnected()
                    RadarAppState.onFinishCarAppRequested = {
                        runCatching { carContext.finishCarApp() }
                    }
                    RadarAppState.appendLog("AUTO", "Android Auto session initialized")
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    RadarAppState.onFinishCarAppRequested = null
                    RadarAppState.appendLog("AUTO", "Android Auto session ended")
                    RadarAppState.onCarDisconnected()
                }
            })
        }

        override fun onCreateScreen(intent: Intent): Screen {
            RadarAppState.onCarConnected()
            RadarAppState.updateCarDarkMode(carContext.isDarkMode)
            RadarForegroundService.start(carContext)
            handleNavigationIntent(intent)
            return RadarNavScreen(carContext)
        }

        override fun onNewIntent(intent: Intent) {
            super.onNewIntent(intent)
            RadarForegroundService.start(carContext)
            handleNavigationIntent(intent)
        }

        override fun onCarConfigurationChanged(newConfiguration: Configuration) {
            super.onCarConfigurationChanged(newConfiguration)
            val isDark = carContext.isDarkMode
            RadarAppState.updateCarDarkMode(isDark)
            RadarAppState.appendLog(
                "AUTO THEME",
                "Vehicle dark/headlight state changed: ${if (isDark) "NIGHT" else "DAY"}"
            )
        }

        private fun handleNavigationIntent(intent: Intent?) {
            val uri: Uri = intent?.data ?: return
            if (uri.scheme == "geo") {
                val coords = uri.schemeSpecificPart.substringBefore("?").split(",")
                val lat = coords.getOrNull(0)?.toDoubleOrNull()
                val lng = coords.getOrNull(1)?.toDoubleOrNull()
                val query = uri.getQueryParameter("q")?.trim().orEmpty()
                if (lat != null && lng != null && (lat != 0.0 || lng != 0.0)) {
                    val label = query.ifBlank { "Auto Destination" }
                    RadarAppState.startNavigation(
                        RouteDestination(
                            placeId = "custom_${lat}_${lng}",
                            name = label,
                            address = String.format(java.util.Locale.US, "%.4f, %.4f", lat, lng),
                            lat = lat,
                            lng = lng
                        )
                    )
                } else if (query.isNotBlank()) {
                    RadarAppState.submitVoiceTranscript("Find nearest $query")
                }
            }
        }
    }
}
