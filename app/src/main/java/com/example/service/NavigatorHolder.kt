package com.example.service

import android.app.Activity
import android.app.Application
import android.util.Log
import com.example.BuildConfig
import com.example.state.NavSdkStatus
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.SpeedLimitEvaluator
import com.google.android.libraries.navigation.NavigationApi
import com.google.android.libraries.navigation.Navigator
import com.google.android.libraries.navigation.SimulationOptions
import com.google.android.libraries.navigation.SpeedAlertOptions
import com.google.android.libraries.navigation.SpeedAlertSeverity
import com.google.android.libraries.navigation.SpeedingListener
import com.google.android.libraries.navigation.Waypoint

/**
 * Coordinates Google NavigationApi initialization, Terms & Conditions acceptance,
 * Navigator lifecycle, route guidance, and TurnByTurn registration.
 */
object NavigatorHolder {

    @Volatile
    var navigator: Navigator? = null
        private set

    private var routeChangedListener: Navigator.RouteChangedListener? = null
    private var arrivalListener: Navigator.ArrivalListener? = null
    private var navUpdatesRegistered = false

    fun hasValidMapsApiKey(context: android.content.Context? = null): Boolean {
        return MapsConfig.resolveApiKey(context).isNotBlank()
    }

    fun initializeWithActivity(activity: Activity, onReady: ((Navigator) -> Unit)? = null) {
        val existing = navigator
        if (existing != null) {
            onReady?.invoke(existing)
            return
        }

        if (!hasValidMapsApiKey(activity)) {
            RadarAppState.updateNavSdkStatus(
                NavSdkStatus.API_KEY_REQUIRED,
                "Add MAPS_API_KEY in AI Studio Secrets (enable Maps SDK for Android, Navigation SDK & Places API (New) for ${BuildConfig.APPLICATION_ID})."
            )
            RadarAppState.appendLog("NAV SDK", "Waiting for MAPS_API_KEY in Secrets", isWarning = true)
            return
        }

        NavigationApi.getNavigator(
            activity,
            object : NavigationApi.NavigatorListener {
                override fun onNavigatorReady(nav: Navigator) {
                    attachNavigator(activity.application, nav)
                    onReady?.invoke(nav)
                }

                override fun onError(@NavigationApi.ErrorCode errorCode: Int) {
                    handleNavError(errorCode)
                }
            }
        )
    }

    fun initializeInBackground(application: Application) {
        if (navigator != null) return
        if (!hasValidMapsApiKey(application)) {
            RadarAppState.updateNavSdkStatus(
                NavSdkStatus.API_KEY_REQUIRED,
                "Add MAPS_API_KEY in AI Studio Secrets (enable Maps SDK for Android, Navigation SDK & Places API (New) for ${BuildConfig.APPLICATION_ID})."
            )
            return
        }
        NavigationApi.getNavigator(
            application,
            object : NavigationApi.NavigatorListener {
                override fun onNavigatorReady(nav: Navigator) {
                    attachNavigator(application, nav)
                }

                override fun onError(@NavigationApi.ErrorCode errorCode: Int) {
                    handleNavError(errorCode)
                }
            }
        )
    }

    private fun attachNavigator(application: Application, nav: Navigator) {
        navigator = nav
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Google Navigation SDK Ready")
        RadarAppState.appendLog("NAV SDK", "Navigator ready; TurnByTurn feed registered")

        if (!navUpdatesRegistered) {
            navUpdatesRegistered = nav.registerServiceForNavUpdates(
                application.packageName,
                NavInfoReceivingService::class.java.name,
                3
            )
        }

        routeChangedListener?.let { nav.removeRouteChangedListener(it) }
        val rListener = Navigator.RouteChangedListener {
            val segments = runCatching { nav.routeSegments }.getOrDefault(emptyList())
            RadarAppState.updateRouteSegments(segments)
        }
        routeChangedListener = rListener
        nav.addRouteChangedListener(rListener)

        arrivalListener?.let { nav.removeArrivalListener(it) }
        val aListener = Navigator.ArrivalListener {
            runCatching {
                nav.stopGuidance()
                nav.clearDestinations()
            }
            RadarAppState.updateRouteSegments(emptyList())
            RadarAppState.markTripCompleted("Arrived at destination")
            RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Arrived at destination")
        }
        arrivalListener = aListener
        nav.addArrivalListener(aListener)

        runCatching {
            val speedOptions = SpeedAlertOptions.Builder()
                .setSpeedAlertThresholdPercentage(SpeedAlertSeverity.MINOR, 1.5f)
                .setSpeedAlertThresholdPercentage(SpeedAlertSeverity.MAJOR, 8.0f)
                .build()
            nav.setSpeedAlertOptions(speedOptions)
            nav.setSpeedingListener(SpeedingListener { percentageAboveLimit, _ ->
                if (RadarAppState.speedLimitMph.value == null && percentageAboveLimit > 0f) {
                    val inferred = SpeedLimitEvaluator.inferSpeedLimitFromNavSdkPercentage(
                        currentSpeedMph = RadarAppState.currentSpeedMph.value,
                        percentageAboveLimit = percentageAboveLimit
                    )
                    if (inferred != null) {
                        RadarAppState.updateSpeedLimitMph(inferred)
                    }
                }
            })
        }

        // Start any route that was queued before Navigator finished initializing
        RadarAppState.activeDestination.value?.let { pendingDest ->
            startRoute(pendingDest)
        }
    }

    fun startRoute(destination: RouteDestination, autoSimulate: Boolean = false) {
        val nav = navigator
        if (nav == null) {
            RadarAppState.appendLog("NAV SDK", "Navigator not ready yet; accept Terms on phone first", isWarning = true)
            return
        }

        val waypoint = try {
            if (destination.placeId.isNotBlank() && !destination.placeId.startsWith("custom_")) {
                Waypoint.builder().setPlaceIdString(destination.placeId).build()
            } else {
                Waypoint.builder().setLatLng(destination.lat, destination.lng).setTitle(destination.name).build()
            }
        } catch (_: Exception) {
            Waypoint.builder().setLatLng(destination.lat, destination.lng).setTitle(destination.name).build()
        }

        nav.setDestination(waypoint)?.setOnResultListener { status ->
            if (status == Navigator.RouteStatus.OK) {
                nav.startGuidance()
                val segments = runCatching { nav.routeSegments }.getOrDefault(emptyList())
                RadarAppState.updateRouteSegments(segments)
                RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Guiding to ${destination.name}")
                RadarAppState.appendLog("NAV SDK", "Guidance started -> ${destination.name}")
                if (autoSimulate) {
                    nav.simulator?.simulateLocationsAlongExistingRoute(
                        SimulationOptions().speedMultiplier(3f)
                    )
                }
            } else {
                RadarAppState.updateNavSdkStatus(NavSdkStatus.ERROR, "Route error: $status")
                RadarAppState.appendLog("NAV SDK", "Route calculation failed ($status)", isWarning = true)
            }
        }
    }

    fun stopGuidance() {
        val nav = navigator ?: return
        runCatching {
            nav.simulator?.unsetUserLocation()
            nav.stopGuidance()
            nav.clearDestinations()
        }
        RadarAppState.updateRouteSegments(emptyList())
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Cruise Mode (No active route)")
        RadarAppState.appendLog("NAV SDK", "Guidance stopped; returned to Cruise Mode")
    }

    fun enableAutoDriveSimulation() {
        val nav = navigator ?: return
        runCatching {
            if (nav.routeSegments.isNotEmpty()) {
                nav.simulator?.simulateLocationsAlongExistingRoute(
                    SimulationOptions().speedMultiplier(3f)
                )
                RadarAppState.appendLog("NAV SDK", "Auto-drive route simulation enabled")
            }
        }
    }

    private fun handleNavError(@NavigationApi.ErrorCode errorCode: Int) {
        val msg = when (errorCode) {
            NavigationApi.ErrorCode.TERMS_NOT_ACCEPTED ->
                "Accept Google Navigation Terms & Conditions on phone screen"
            NavigationApi.ErrorCode.NOT_AUTHORIZED ->
                "Maps API key missing or unauthorized for Navigation SDK"
            NavigationApi.ErrorCode.NETWORK_ERROR ->
                "Network error initializing Navigation SDK"
            else ->
                "Navigation SDK error code: $errorCode"
        }
        val status = if (errorCode == NavigationApi.ErrorCode.TERMS_NOT_ACCEPTED) {
            NavSdkStatus.TERMS_REQUIRED
        } else {
            NavSdkStatus.ERROR
        }
        Log.w("NavigatorHolder", msg)
        RadarAppState.updateNavSdkStatus(status, msg)
    }

    fun cleanup() {
        val nav = navigator ?: return
        routeChangedListener?.let { nav.removeRouteChangedListener(it) }
        arrivalListener?.let { nav.removeArrivalListener(it) }
        runCatching { nav.setSpeedingListener(null) }
        if (navUpdatesRegistered) {
            runCatching { nav.unregisterServiceForNavUpdates() }
            navUpdatesRegistered = false
        }
    }
}
