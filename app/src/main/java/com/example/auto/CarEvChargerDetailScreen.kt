package com.example.auto

import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.core.graphics.drawable.IconCompat
import com.example.R
import com.example.service.NavigatorHolder
import com.example.state.EvChargingAvailability
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.RoutePoi
import java.util.Locale
import kotlin.math.round

/**
 * Android Auto EV Charging Station detail screen presenting standard in-app `NAVIGATE`
 * alongside `PREHEAT VIA GOOGLE MAPS` to hand off active cluster navigation ownership so
 * Google Maps can trigger SYNC 4A's HV battery preconditioning handshake while RadarHUD's
 * foreground service continues Uniden R8 BLE telemetry, WzSabre polling, lockouts, and TTS.
 */
class CarEvChargerDetailScreen(
    carContext: CarContext,
    private val chargerName: String,
    private val chargerAddress: String,
    private val lat: Double,
    private val lng: Double,
    private val distanceMeters: Int? = null,
    private val detourSeconds: Int? = null,
    private val evAvailability: EvChargingAvailability? = null,
    private val sourceRoutePoi: RoutePoi? = null,
    private val resolvedDestination: RouteDestination? = null
) : Screen(carContext) {

    companion object {
        private const val TAG = "CarEvChargerDetail"
        const val ACTION_LABEL_NAVIGATE = "NAVIGATE"
        const val ACTION_LABEL_PREHEAT_GOOGLE_MAPS = "PREHEAT VIA GOOGLE MAPS"
        const val FALLBACK_NO_NAV_HANDLER_TOAST =
            "No external navigation app responded for EV preheating"

        fun fromRoutePoi(carContext: CarContext, poi: RoutePoi): CarEvChargerDetailScreen {
            return CarEvChargerDetailScreen(
                carContext = carContext,
                chargerName = poi.name,
                chargerAddress = poi.address,
                lat = poi.lat,
                lng = poi.lng,
                distanceMeters = poi.distanceFromCarMeters.takeIf { it > 0 },
                detourSeconds = poi.detourSeconds,
                evAvailability = poi.evAvailability,
                sourceRoutePoi = poi,
                resolvedDestination = poi.toRouteDestination()
            )
        }

        fun fromDestination(
            carContext: CarContext,
            destination: RouteDestination,
            distanceMeters: Int? = null
        ): CarEvChargerDetailScreen {
            return CarEvChargerDetailScreen(
                carContext = carContext,
                chargerName = destination.name.ifBlank { "EV Charging Station" },
                chargerAddress = destination.address,
                lat = destination.lat,
                lng = destination.lng,
                distanceMeters = distanceMeters,
                detourSeconds = null,
                evAvailability = null,
                sourceRoutePoi = null,
                resolvedDestination = destination
            )
        }

        /**
         * Builds the Android Auto `CarContext.ACTION_NAVIGATE` geo intent targeting the EV charger.
         */
        fun buildGoogleMapsPreconditionIntent(
            lat: Double,
            lng: Double,
            name: String
        ): Intent {
            val safeName = name.trim().ifBlank { "EV Charger" }
            val geoUri = Uri.parse("geo:0,0?q=$lat,$lng(${Uri.encode(safeName)})")
            return Intent(CarContext.ACTION_NAVIGATE, geoUri)
        }

        /**
         * Executes the EV charger precondition handoff:
         * 1. Marks cluster ownership as handed off (keeping internal route silent & foreground R8/WzSabre alive).
         * 2. Calls `navigationEnded()` to cleanly release Android Auto cluster navigation focus.
         * 3. Launches Google Maps on the car display via `startCarApp(ACTION_NAVIGATE)`.
         * 4. On failure, restores cluster ownership and shows an error toast fallback.
         */
        internal fun performPreconditionHandoff(
            lat: Double,
            lng: Double,
            name: String,
            onEndClusterNavigation: () -> Unit,
            onStartCarApp: (Intent) -> Unit,
            onShowToast: (String) -> Unit
        ): Boolean {
            val intent = buildGoogleMapsPreconditionIntent(lat = lat, lng = lng, name = name)
            RadarAppState.setClusterHandedOffToExternalNav(true)
            runCatching { onEndClusterNavigation() }
                .onFailure { err -> Log.w(TAG, "navigationEnded() during EV handoff failed: ${err.message}") }

            val launched = runCatching {
                onStartCarApp(intent)
                true
            }.onFailure { err ->
                Log.w(TAG, "startCarApp(ACTION_NAVIGATE) failed: ${err.message}")
            }.getOrDefault(false)

            if (!launched) {
                RadarAppState.setClusterHandedOffToExternalNav(false)
                onShowToast(FALLBACK_NO_NAV_HANDLER_TOAST)
                return false
            }

            onShowToast("Preheating via Google Maps • R8 & WzSabre active")
            return true
        }

        internal fun buildTemplate(
            carContext: CarContext,
            chargerName: String,
            chargerAddress: String,
            distanceMeters: Int?,
            detourSeconds: Int?,
            evAvailability: EvChargingAvailability?,
            onNavigateClick: () -> Unit,
            onPreheatClick: () -> Unit
        ): PaneTemplate {
            val safeTitle = chargerName.trim().ifBlank { "EV Charging Station" }
            val paneBuilder = Pane.Builder()

            val detailSubtitle = buildString {
                if (detourSeconds != null && detourSeconds >= 60) {
                    append("+${(detourSeconds + 30) / 60} min detour")
                } else if (distanceMeters != null && distanceMeters > 0) {
                    val miles = distanceMeters / 1609.344
                    if (miles < 10.0) {
                        append(String.format(Locale.US, "%.1f mi away", miles))
                    } else {
                        append(String.format(Locale.US, "%d mi away", round(miles).toInt()))
                    }
                } else {
                    append("DC Fast Charger")
                }
                if (evAvailability != null) {
                    append(" • ").append(evAvailability.formattedBadge())
                }
            }

            val locationRow = Row.Builder()
                .setTitle(safeTitle)
                .addText(detailSubtitle)
            val cleanAddress = chargerAddress.trim()
            if (cleanAddress.isNotBlank()) {
                locationRow.addText(cleanAddress)
            }
            paneBuilder.addRow(locationRow.build())

            val preheatSubtitle = if (evAvailability?.connectorSummary?.isNotBlank() == true) {
                "${evAvailability.connectorSummary} • Uses Google Maps for SYNC 4A battery preconditioning"
            } else {
                "Hands off cluster to Google Maps for SYNC 4A battery preconditioning; R8 & WzSabre stay active"
            }
            paneBuilder.addRow(
                Row.Builder()
                    .setTitle("EV Battery Preconditioning")
                    .addText(preheatSubtitle)
                    .build()
            )

            val preheatIcon = CarIcon.Builder(
                IconCompat.createWithResource(carContext, R.drawable.ic_ev_preheat)
            ).build()

            paneBuilder.addAction(
                Action.Builder()
                    .setTitle(ACTION_LABEL_NAVIGATE)
                    .setFlags(Action.FLAG_PRIMARY)
                    .setOnClickListener { onNavigateClick() }
                    .build()
            )
            paneBuilder.addAction(
                Action.Builder()
                    .setTitle(ACTION_LABEL_PREHEAT_GOOGLE_MAPS)
                    .setIcon(preheatIcon)
                    .setOnClickListener { onPreheatClick() }
                    .build()
            )

            return PaneTemplate.Builder(paneBuilder.build())
                .setTitle("EV Charger")
                .setHeaderAction(Action.BACK)
                .build()
        }
    }

    override fun onGetTemplate(): Template {
        return buildTemplate(
            carContext = carContext,
            chargerName = chargerName,
            chargerAddress = chargerAddress,
            distanceMeters = distanceMeters,
            detourSeconds = detourSeconds,
            evAvailability = evAvailability,
            onNavigateClick = { handleStandardNavigate() },
            onPreheatClick = { handlePreheatViaGoogleMaps() }
        )
    }

    private fun handleStandardNavigate() {
        RadarAppState.setClusterHandedOffToExternalNav(false)
        val poi = sourceRoutePoi
        if (poi != null) {
            val hadDest = RadarAppState.activeDestination.value != null
            NavigatorHolder.setPitStopWaypoint(poi)
            val msg = if (hadDest) {
                "Pit-stop added: ${poi.name}"
            } else {
                "Routing to ${poi.name}"
            }
            CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
            screenManager.popToRoot()
            return
        }

        val dest = resolvedDestination ?: RouteDestination(
            placeId = "ev_${lat}_${lng}",
            name = chargerName.ifBlank { "EV Charging Station" },
            address = chargerAddress,
            lat = lat,
            lng = lng
        )
        RadarAppState.openRouteOverviewPreview(carContext, dest)
        CarToast.makeText(
            carContext,
            "Previewing routes to ${dest.name}",
            CarToast.LENGTH_SHORT
        ).show()
        screenManager.popToRoot()
    }

    private fun handlePreheatViaGoogleMaps() {
        performPreconditionHandoff(
            lat = lat,
            lng = lng,
            name = chargerName,
            onEndClusterNavigation = {
                val navMgr = carContext.getCarService(NavigationManager::class.java)
                navMgr.navigationEnded()
            },
            onStartCarApp = { intent ->
                carContext.startCarApp(intent)
            },
            onShowToast = { msg ->
                CarToast.makeText(carContext, msg, CarToast.LENGTH_LONG).show()
            }
        )
    }
}
