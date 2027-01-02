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
import com.example.state.RadarCommand
import com.example.state.RouteDestination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

internal sealed interface ParsedGeoNavigationTarget {
    data class Coordinates(val destination: RouteDestination) : ParsedGeoNavigationTarget
    data class SearchQuery(val query: String) : ParsedGeoNavigationTarget
}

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

        private var sessionScope: CoroutineScope? = null
        private var commandJob: Job? = null
        private var carHardwareBridge: CarHardwareTelemetryBridge? = null

        init {
            lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    RadarAppState.onCarConnected()
                    val bridge = carHardwareBridge ?: CarHardwareTelemetryBridge(carContext).also {
                        carHardwareBridge = it
                    }
                    bridge.attach()
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                    sessionScope = scope
                    commandJob = scope.launch {
                        RadarAppState.commands.collect { cmd ->
                            if (cmd is RadarCommand.FinishCarApp) {
                                runCatching { carContext.finishCarApp() }
                            }
                        }
                    }
                    RadarAppState.appendLog("AUTO", "Android Auto session initialized")
                }

                override fun onStart(owner: LifecycleOwner) {
                    val bridge = carHardwareBridge ?: CarHardwareTelemetryBridge(carContext).also {
                        carHardwareBridge = it
                    }
                    bridge.attach()
                    if (!RadarAppState.serviceRunning.value && !RadarAppState.userStoppedService.value) {
                        runCatching { RadarForegroundService.start(carContext.applicationContext) }
                    }
                }

                override fun onResume(owner: LifecycleOwner) {
                    if (!RadarAppState.serviceRunning.value && !RadarAppState.userStoppedService.value) {
                        runCatching { RadarForegroundService.start(carContext.applicationContext) }
                    }
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    carHardwareBridge?.detach()
                    carHardwareBridge = null
                    commandJob?.cancel()
                    commandJob = null
                    sessionScope?.cancel()
                    sessionScope = null
                    RadarAppState.appendLog("AUTO", "Android Auto session ended")
                    RadarAppState.onCarDisconnected()
                }
            })
        }

        override fun onCreateScreen(intent: Intent): Screen {
            RadarAppState.onCarConnected()
            RadarAppState.updateCarDarkMode(carContext.isDarkMode)
            runCatching { RadarForegroundService.start(carContext.applicationContext) }
            handleNavigationIntent(intent)
            return RadarNavScreen(carContext)
        }

        override fun onNewIntent(intent: Intent) {
            super.onNewIntent(intent)
            RadarAppState.onCarConnected()
            if (!RadarAppState.serviceRunning.value && !RadarAppState.userStoppedService.value) {
                runCatching { RadarForegroundService.start(carContext.applicationContext) }
            }
            handleNavigationIntent(intent)
        }

        override fun onCarConfigurationChanged(newConfiguration: Configuration) {
            super.onCarConfigurationChanged(newConfiguration)
            val isDark = carContext.isDarkMode
            RadarAppState.updateCarDarkMode(isDark)
            carHardwareBridge?.onDarkModeChanged(isDark)
            RadarAppState.appendLog(
                "AUTO THEME",
                "Vehicle dark/headlight state changed: ${if (isDark) "NIGHT" else "DAY"}"
            )
        }

        private fun handleNavigationIntent(intent: Intent?) {
            when (val target = parseGeoNavigationTarget(intent?.data)) {
                is ParsedGeoNavigationTarget.Coordinates -> {
                    RadarAppState.startNavigation(target.destination)
                }
                is ParsedGeoNavigationTarget.SearchQuery -> {
                    val transcript = formatGeoSearchVoiceTranscript(target.query)
                    if (transcript.isNotBlank()) {
                        RadarAppState.submitVoiceTranscript(transcript)
                    }
                }
                null -> Unit
            }
        }
    }

    companion object {
        private const val MAX_GEO_QUERY_LENGTH = 120

        private val EMBEDDED_GEO_COORDS_REGEX =
            Regex("^(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)(?:\\s*\\((.+)\\))?$")
        private val GEO_NEAREST_WORD_REGEX =
            Regex("\\b(?:nearest|closest)\\b", RegexOption.IGNORE_CASE)
        private val GEO_FIND_PREFIX_REGEX =
            Regex("^find\\s+.+$", RegexOption.IGNORE_CASE)
        private val GEO_SEARCH_PREFIX_REGEX =
            Regex("^(?:search\\s+for|where\\s+is)\\s+", RegexOption.IGNORE_CASE)
        private val GEO_DIRECT_NAV_PREFIX_REGEX =
            Regex(
                "^(?:navigate\\s+to|go\\s+to|route\\s+to|directions\\s+to|take\\s+me\\s+to)\\s+",
                RegexOption.IGNORE_CASE
            )
        private val GEO_LEADING_NEAREST_PREFIX_REGEX =
            Regex("^(?:the\\s+)?(?:nearest|closest)\\s+", RegexOption.IGNORE_CASE)

        internal fun formatGeoSearchVoiceTranscript(rawQuery: String): String {
            val cleaned = rawQuery.trim().replace(Regex("\\s+"), " ")
            if (cleaned.isBlank()) return ""

            if (GEO_FIND_PREFIX_REGEX.matches(cleaned)) {
                return "Find ${cleaned.substring(5).trim()}"
            }

            if (GEO_NEAREST_WORD_REGEX.containsMatchIn(cleaned) ||
                GEO_SEARCH_PREFIX_REGEX.containsMatchIn(cleaned)
            ) {
                val withoutVerb = cleaned
                    .replaceFirst(GEO_SEARCH_PREFIX_REGEX, "")
                    .replaceFirst(GEO_DIRECT_NAV_PREFIX_REGEX, "")
                    .replaceFirst(GEO_LEADING_NEAREST_PREFIX_REGEX, "")
                    .trim()
                val subject = withoutVerb.ifBlank { cleaned }
                return "Find nearest $subject"
            }

            if (GEO_DIRECT_NAV_PREFIX_REGEX.containsMatchIn(cleaned)) {
                return cleaned
            }

            return "Navigate to $cleaned"
        }

        internal fun isValidGeoCoordinate(lat: Double?, lng: Double?): Boolean {
            if (lat == null || lng == null) return false
            if (!lat.isFinite() || !lng.isFinite()) return false
            if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return false
            return lat != 0.0 || lng != 0.0
        }

        internal fun parseGeoNavigationTarget(uri: Uri?): ParsedGeoNavigationTarget? {
            if (uri == null || uri.scheme != "geo") return null
            val ssp = uri.schemeSpecificPart.orEmpty()
            val coordsPart = ssp.substringBefore("?")
            val coords = coordsPart.split(",")
            val lat = coords.getOrNull(0)?.trim()?.toDoubleOrNull()
            val lng = coords.getOrNull(1)?.trim()?.toDoubleOrNull()
            val query = runCatching {
                if (uri.isHierarchical) {
                    uri.getQueryParameter("q")
                } else {
                    val encodedSsp = uri.encodedSchemeSpecificPart ?: ssp
                    val rawQuery = encodedSsp.substringAfter("?", missingDelimiterValue = "")
                    rawQuery.split("&")
                        .firstOrNull { it.startsWith("q=") }
                        ?.substringAfter("q=")
                        ?.let { Uri.decode(it.replace('+', ' ')) }
                }
            }.getOrNull()
                ?.trim()
                ?.replace(Regex("\\s+"), " ")
                ?.take(MAX_GEO_QUERY_LENGTH)
                .orEmpty()

            if (isValidGeoCoordinate(lat, lng)) {
                val safeLat = lat!!
                val safeLng = lng!!
                val label = query.ifBlank { "Auto Destination" }
                return ParsedGeoNavigationTarget.Coordinates(
                    RouteDestination(
                        placeId = "custom_${safeLat}_${safeLng}",
                        name = label,
                        address = String.format(Locale.US, "%.4f, %.4f", safeLat, safeLng),
                        lat = safeLat,
                        lng = safeLng
                    )
                )
            }

            if (query.isNotBlank() && ((lat == null && lng == null) || (lat == 0.0 && lng == 0.0))) {
                val embeddedMatch = EMBEDDED_GEO_COORDS_REGEX.matchEntire(query)
                if (embeddedMatch != null) {
                    val qLat = embeddedMatch.groupValues.getOrNull(1)?.toDoubleOrNull()
                    val qLng = embeddedMatch.groupValues.getOrNull(2)?.toDoubleOrNull()
                    if (!isValidGeoCoordinate(qLat, qLng)) {
                        return null
                    }
                    val safeLat = qLat!!
                    val safeLng = qLng!!
                    val label = embeddedMatch.groupValues
                        .getOrNull(3)
                        ?.trim()
                        .orEmpty()
                        .ifBlank { "Auto Destination" }
                    return ParsedGeoNavigationTarget.Coordinates(
                        RouteDestination(
                            placeId = "custom_${safeLat}_${safeLng}",
                            name = label,
                            address = String.format(Locale.US, "%.4f, %.4f", safeLat, safeLng),
                            lat = safeLat,
                            lng = safeLng
                        )
                    )
                }
                return ParsedGeoNavigationTarget.SearchQuery(query)
            }
            return null
        }
    }
}
