package com.example.sabre

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.service.SharedHttpClient
import com.example.state.CrowdVoteType
import com.example.state.RadarAppState
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.cos

/**
 * SABRE Protocol v1.2 Alert Ingestion & IPC Client engineered for `app.sabre.wzsabre` (WZSabre 2.3),
 * `app.sabre.sabreplus`, and any `app.sabre.*` plugin:
 * - Inspects the installed plugin manifest (`PackageManager.GET_RECEIVERS`) to target its actual
 *   exported BroadcastReceiver(s) explicitly (e.g., `app.sabre.wzsabre/.MainBroadcastReceiver`).
 * - Sends spec-compliant SABRE v1.2 `data` JSON payloads including `"package_name"`,
 *   `"protocol_version"`, and `"response_action"` so WZSabre routes replies back via `setPackage`.
 * - Parses the Discovery Handshake response (`request_action`, `report_action`, `confirm_action`,
 *   `deny_action`, `supported_sources`) and dispatches fetch/report/vote requests using the plugin's
 *   exact advertised actions and source IDs.
 * - Uses generous cold-start timeouts (4.5s handshake / 6.5s fetch) with automatic Direct Feed
 *   fallback on timeout and cooldown-aware background re-probing.
 */
class SabreClient(private val context: Context) {

    data class SabreSourceInfo(
        val id: String,
        val name: String
    )

    data class SabreDiscoveryProfile(
        val pluginPackage: String,
        val pluginId: String? = null,
        val pluginName: String? = null,
        val pluginVersion: String? = null,
        val requestAction: String? = null,
        val reportAction: String? = null,
        val confirmAction: String? = null,
        val denyAction: String? = null,
        val supportedSources: List<SabreSourceInfo> = emptyList()
    ) {
        fun formattedSourcesSummary(): String? {
            if (supportedSources.isEmpty()) return null
            return supportedSources.joinToString(", ") { src ->
                if (src.name.isNotBlank() && !src.name.equals(src.id, ignoreCase = true)) {
                    "${src.name} (${src.id})"
                } else {
                    src.id
                }
            }
        }
    }

    companion object {
        private val KNOWN_PLUGIN_PACKAGES = listOf(
            "app.sabre.wzsabre",
            "app.sabre.sabreplus"
        )
        const val SABRE_PROTOCOL_VERSION = 1
        const val SABRE_PROTOCOL_VERSION_STR = "1.2"
        const val ACTION_HANDSHAKE = "app.sabre.HANDSHAKE"
        const val ACTION_REQUEST_ALERTS = "app.sabre.REQUEST_ALERTS"
        const val ACTION_FETCH_REQUEST = "app.sabre.FETCH_REQUEST"
        const val ACTION_GET_DATA = "app.sabre.GET_DATA"
        const val ACTION_FETCH = "app.sabre.FETCH"
        const val ACTION_FETCH_RESPONSE = "app.sabre.FETCH_RESPONSE"
        const val ACTION_VOTE = "app.sabre.VOTE"
        const val ACTION_SUBMIT_FEEDBACK = "app.sabre.FEEDBACK"
        const val ACTION_REPORT = "app.sabre.REPORT"
        const val ACTION_REPORT_ALERT = "app.sabre.REPORT_ALERT"
        const val ACTION_ALTERNATIVE_STARTUP = "sabre.app.ALTERNATIVE_STARTUP"

        internal const val HANDSHAKE_TIMEOUT_MS = 4_500L
        internal const val FETCH_TIMEOUT_MS = 6_500L
        internal const val IPC_FAILURE_COOLDOWN_MS = 60_000L

        private val activeHandshakeWaiter = AtomicReference<CompletableDeferred<String?>?>(null)
        private val activeFetchWaiter = AtomicReference<CompletableDeferred<String?>?>(null)
        private val cachedDiscoveryProfiles = ConcurrentHashMap<String, SabreDiscoveryProfile>()

        fun getCachedDiscoveryProfile(pluginPkg: String): SabreDiscoveryProfile? =
            cachedDiscoveryProfiles[pluginPkg]

        internal fun clearDiscoveryCacheForTest() {
            cachedDiscoveryProfiles.clear()
        }

        fun notifyExternalHandshakeAck(payload: String?, sourcePackage: String? = null) {
            val safePayload = payload ?: "{}"
            if (!sourcePackage.isNullOrBlank()) {
                parseDiscoveryResponse(sourcePackage, safePayload)?.let { profile ->
                    cachedDiscoveryProfiles[sourcePackage] = profile
                    RadarAppState.updateSabreIpcDiagnostics {
                        it.copy(
                            pluginPackage = sourcePackage,
                            pluginName = profile.pluginName ?: it.pluginName,
                            pluginVersion = profile.pluginVersion ?: it.pluginVersion,
                            advertisedRequestAction = profile.requestAction ?: it.advertisedRequestAction,
                            supportedSourcesSummary = profile.formattedSourcesSummary() ?: it.supportedSourcesSummary,
                            handshakeConfirmed = true,
                            fallbackActive = false,
                            lastResponseAtMs = System.currentTimeMillis()
                        )
                    }
                }
            }
            val waiter = activeHandshakeWaiter.get()
            if (waiter != null && !waiter.isCompleted) {
                waiter.complete(safePayload)
            }
        }

        fun notifyExternalFetchPayload(payload: String) {
            val waiter = activeFetchWaiter.get()
            if (waiter != null && !waiter.isCompleted && payload.isNotBlank()) {
                waiter.complete(payload)
            }
        }

        /**
         * Parses a SABRE v1.2 Discovery / Handshake JSON response advertising plugin identity,
         * `request_action`, `report_action`, confirmation/denial actions, and `supported_sources`.
         */
        fun parseDiscoveryResponse(pluginPkg: String, rawJson: String): SabreDiscoveryProfile? {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{")) return null
            val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
            val obj = root.optJSONObject("data") ?: root

            val pluginId = obj.optString("id").trim().ifBlank { null }
            val pluginName = obj.optString("name").trim().ifBlank { null }
            val pluginVersion = obj.optString("version").trim().ifBlank { null }
            val requestAction = obj.optString("request_action").trim()
                .ifBlank { obj.optString("fetch_action").trim() }
                .ifBlank { obj.optString("action_fetch_request").trim() }
                .ifBlank { null }
            val reportAction = obj.optString("report_action").trim()
                .ifBlank { obj.optString("action_submit_report").trim() }
                .ifBlank { null }
            val confirmAction = obj.optString("confirm_action").trim()
                .ifBlank { obj.optString("vote_action").trim() }
                .ifBlank { null }
            val denyAction = obj.optString("deny_action").trim()
                .ifBlank { obj.optString("dismiss_action").trim() }
                .ifBlank { null }

            val sources = mutableListOf<SabreSourceInfo>()
            val sourcesArr = obj.optJSONArray("supported_sources") ?: obj.optJSONArray("sources")
            if (sourcesArr != null) {
                for (i in 0 until sourcesArr.length()) {
                    val elem = sourcesArr.opt(i)
                    when (elem) {
                        is JSONObject -> {
                            val id = elem.optString("id").trim()
                                .ifBlank { elem.optString("source_id").trim() }
                                .ifBlank { elem.optString("name").trim() }
                            val name = elem.optString("name").trim().ifBlank { id }
                            if (id.isNotBlank()) sources.add(SabreSourceInfo(id = id, name = name))
                        }
                        is String -> {
                            val cleaned = elem.trim()
                            if (cleaned.isNotBlank()) sources.add(SabreSourceInfo(id = cleaned, name = cleaned))
                        }
                    }
                }
            }

            return SabreDiscoveryProfile(
                pluginPackage = pluginPkg,
                pluginId = pluginId,
                pluginName = pluginName,
                pluginVersion = pluginVersion,
                requestAction = requestAction,
                reportAction = reportAction,
                confirmAction = confirmAction,
                denyAction = denyAction,
                supportedSources = sources
            )
        }

        fun parseSabreJson(rawJson: String, source: String = "SABRE"): List<RoadAlert> {
            if (rawJson.length > SabreBroadcastReceiver.MAX_PAYLOAD_CHARS) return emptyList()
            val alerts = mutableListOf<RoadAlert>()
            val trimmed = rawJson.trim()
            val array: JSONArray = when {
                trimmed.startsWith("[") -> runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
                trimmed.startsWith("{") -> {
                    val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList()
                    val nestedData = obj.optJSONObject("data")
                    obj.optJSONArray("alerts")
                        ?: obj.optJSONArray("items")
                        ?: obj.optJSONArray("radar_alerts")
                        ?: obj.optJSONArray("waze_alerts")
                        ?: obj.optJSONArray("data")
                        ?: nestedData?.optJSONArray("alerts")
                        ?: nestedData?.optJSONArray("items")
                        ?: JSONArray()
                }
                else -> return emptyList()
            }

            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val locObj = item.optJSONObject("location")
                val lat = locObj?.optDouble("y", Double.NaN)
                    ?.takeIf { !it.isNaN() }
                    ?: locObj?.optDouble("lat", Double.NaN)?.takeIf { !it.isNaN() }
                    ?: locObj?.optDouble("latitude", Double.NaN)?.takeIf { !it.isNaN() }
                    ?: item.optDouble("latitude", Double.NaN).takeIf { !it.isNaN() }
                    ?: item.optDouble("lat", Double.NaN)
                val lng = locObj?.optDouble("x", Double.NaN)
                    ?.takeIf { !it.isNaN() }
                    ?: locObj?.optDouble("lng", Double.NaN)?.takeIf { !it.isNaN() }
                    ?: locObj?.optDouble("lon", Double.NaN)?.takeIf { !it.isNaN() }
                    ?: locObj?.optDouble("longitude", Double.NaN)?.takeIf { !it.isNaN() }
                    ?: item.optDouble("longitude", Double.NaN).takeIf { !it.isNaN() }
                    ?: item.optDouble("lng", Double.NaN).takeIf { !it.isNaN() }
                    ?: item.optDouble("lon", Double.NaN)

                if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0) {
                    continue
                }

                val rawType = item.optString("type", "").uppercase()
                val subType = item.optString("subtype", "").uppercase()
                val alertType = mapAlertTypeStatic(rawType, subType)

                val id = item.optString("alert_id").ifBlank {
                    item.optString("uuid").ifBlank {
                        item.optString("id").ifBlank { "${alertType.name}_${lat}_${lng}" }
                    }
                }
                val street = item.optString(
                    "street",
                    item.optString("roadName", item.optString("road_name", ""))
                )
                val desc = item.optString("reportDescription")
                    .ifBlank { item.optString("description") }
                    .ifBlank { item.optString("comment") }
                    .ifBlank { subType.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() } }
                    .ifBlank {
                        if (rawType.contains('_')) {
                            rawType.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
                        } else {
                            alertType.label
                        }
                    }

                // Support both SABRE v1.2 (`n_confirmations`) and Waze GeoRSS (`nThumbsUp` / `confidence`)
                val thumbs = when {
                    item.has("n_confirmations") -> item.optInt("n_confirmations", 1)
                    item.has("nThumbsUp") -> item.optInt("nThumbsUp", 1)
                    item.has("thumbs_up") -> item.optInt("thumbs_up", 1)
                    item.has("thumbsUp") -> item.optInt("thumbsUp", 1)
                    item.has("confidence") -> item.optInt("confidence", 1)
                    else -> item.optInt("reliability", 1)
                }.coerceAtLeast(0)

                val rawTimestamp = when {
                    item.has("report_ts") -> item.optLong("report_ts", System.currentTimeMillis() / 1000L)
                    item.has("pubMillis") -> item.optLong("pubMillis", System.currentTimeMillis())
                    else -> item.optLong("timestamp", System.currentTimeMillis())
                }
                val timestampSec = if (rawTimestamp > 10_000_000_000L) rawTimestamp / 1000L else rawTimestamp

                alerts.add(
                    RoadAlert(
                        id = id,
                        type = alertType,
                        label = alertType.label,
                        description = desc,
                        lat = lat,
                        lng = lng,
                        timestampSec = timestampSec,
                        confidenceThumbs = thumbs,
                        roadName = street,
                        source = source
                    )
                )
            }
            return alerts
        }

        private fun mapAlertTypeStatic(type: String, subType: String): SabreAlertType {
            return when {
                type.contains("SPEED_TRAP") || subType.contains("SPEED_TRAP") -> SabreAlertType.SPEED_TRAP
                type.contains("POLICE") || subType.contains("POLICE") -> SabreAlertType.POLICE
                type.contains("CAMERA") || subType.contains("CAMERA") -> SabreAlertType.CAMERA
                type.contains("ACCIDENT") || subType.contains("ACCIDENT") -> SabreAlertType.ACCIDENT
                type.contains("CONSTRUCTION") || subType.contains("CONSTRUCTION") ||
                    type.contains("ROAD_CLOSED") || subType.contains("ROAD_CLOSED") -> SabreAlertType.CONSTRUCTION
                type.contains("WEATHER") || subType.contains("WEATHER") ||
                    subType.contains("FOG") || subType.contains("ICE") -> SabreAlertType.WEATHER
                type.contains("HAZARD") || type.contains("JAM") || subType.contains("HAZARD") -> SabreAlertType.HAZARD
                else -> SabreAlertType.OTHER
            }
        }
    }

    private val httpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 8L,
        readTimeoutSec = 10L
    )

    @Volatile
    private var cachedPluginPackage: String? = null
    @Volatile
    private var lastPluginScanMs: Long = 0L
    @Volatile
    private var handshakeConfirmed: Boolean = false
    @Volatile
    private var lastIpcTimeoutMs: Long = 0L

    fun resetIpcCooldown() {
        lastIpcTimeoutMs = 0L
    }

    fun detectInstalledPlugin(forceRefresh: Boolean = false): String? {
        val now = System.currentTimeMillis()
        if (!forceRefresh && now - lastPluginScanMs < 20_000L && lastPluginScanMs > 0L) {
            return cachedPluginPackage
        }
        val pm = context.packageManager
        var found: String? = null
        for (pkg in KNOWN_PLUGIN_PACKAGES) {
            val installed = runCatching {
                pm.getPackageInfo(pkg, 0)
                true
            }.getOrDefault(false)
            if (installed) {
                found = pkg
                break
            }
        }
        if (found == null) {
            val dynamicPkg = runCatching {
                pm.queryBroadcastReceivers(Intent(ACTION_HANDSHAKE), 0)
                    .mapNotNull { it.activityInfo?.packageName }
                    .firstOrNull { it.startsWith("app.sabre.") }
            }.getOrNull()
            found = dynamicPkg
        }
        cachedPluginPackage = found
        lastPluginScanMs = now
        return found
    }

    /**
     * Inspects the installed plugin's manifest (`GET_RECEIVERS`) to enumerate all exported
     * BroadcastReceiver classes declared by WZSabre 2.3 / SABRE Plus.
     */
    fun discoverExportedReceivers(pluginPkg: String): List<ComponentName> {
        val pm = context.packageManager
        val found = LinkedHashSet<ComponentName>()

        runCatching {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    pluginPkg,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_RECEIVERS.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pluginPkg, PackageManager.GET_RECEIVERS)
            }
            pkgInfo.receivers.orEmpty()
                .filter { it.enabled && it.exported }
                .forEach { info ->
                    found.add(ComponentName(info.packageName, info.name))
                }
        }

        val probeActions = listOf(
            ACTION_HANDSHAKE,
            "$pluginPkg.HANDSHAKE",
            ACTION_REQUEST_ALERTS,
            ACTION_FETCH_REQUEST,
            ACTION_GET_DATA,
            ACTION_FETCH,
            "$pluginPkg.FETCH"
        )
        for (action in probeActions) {
            runCatching {
                pm.queryBroadcastReceivers(Intent(action).setPackage(pluginPkg), 0)
                    .mapNotNull { it.activityInfo }
                    .filter { it.packageName == pluginPkg }
                    .forEach { info -> found.add(ComponentName(info.packageName, info.name)) }
            }
        }

        // Prioritize MainBroadcastReceiver / Sabre receivers first
        val sorted = found.sortedWith(
            compareByDescending<ComponentName> { it.className.endsWith("MainBroadcastReceiver") }
                .thenByDescending { it.className.contains("Sabre", ignoreCase = true) }
                .thenBy { it.className }
        )
        if (sorted.isNotEmpty()) {
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    discoveredReceivers = sorted.map { comp -> comp.flattenToShortString() }
                )
            }
        }
        return sorted
    }

    fun resolvePluginReceiverComponent(
        pluginPkg: String,
        preferredAction: String = ACTION_HANDSHAKE
    ): ComponentName {
        val pm = context.packageManager
        val actionsToProbe = listOf(
            preferredAction,
            ACTION_HANDSHAKE,
            "$pluginPkg.HANDSHAKE",
            ACTION_REQUEST_ALERTS,
            ACTION_FETCH_REQUEST,
            ACTION_GET_DATA,
            ACTION_FETCH,
            "$pluginPkg.FETCH"
        ).distinct()
        for (probeAction in actionsToProbe) {
            val discovered = runCatching {
                val probe = Intent(probeAction).setPackage(pluginPkg)
                pm.queryBroadcastReceivers(probe, 0)
                    .firstOrNull { it.activityInfo?.packageName == pluginPkg }
                    ?.activityInfo
                    ?.let { info -> ComponentName(info.packageName, info.name) }
            }.getOrNull()
            if (discovered != null) return discovered
        }

        val manifestExported = discoverExportedReceivers(pluginPkg).firstOrNull()
        return manifestExported ?: ComponentName(pluginPkg, "$pluginPkg.MainBroadcastReceiver")
    }

    /**
     * Launches or wakes the installed SABRE plugin (e.g., `app.sabre.wzsabre`) so Android permits
     * its background/foreground service (`SabreService`) to initialize and answer IPC broadcasts.
     */
    fun launchSabrePlugin(launchContext: Context = context): Result<String> {
        val pluginPkg = detectInstalledPlugin(forceRefresh = true)
            ?: return Result.failure(
                IllegalStateException("WZSabre / SABRE Plus is not installed on this device.")
            )

        val startupIntent = buildPluginLaunchIntent(pluginPkg, launchContext)
            ?: return Result.failure(
                IllegalStateException("Could not find a launchable Activity in $pluginPkg.")
            )

        return runCatching {
            resetIpcCooldown()
            launchContext.startActivity(startupIntent)
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.TX,
                "Launched $pluginPkg (${startupIntent.action ?: startupIntent.component?.shortClassName ?: "launcher"})"
            )
            RadarAppState.appendLog("SABRE", "Launched $pluginPkg for foreground IPC integration")
            pluginPkg
        }
    }

    internal fun buildPluginLaunchIntent(
        pluginPkg: String,
        launchContext: Context = context
    ): Intent? {
        val pm = context.packageManager
        val resolvedAlt = runCatching {
            pm.queryIntentActivities(Intent(ACTION_ALTERNATIVE_STARTUP).setPackage(pluginPkg), 0)
                .firstOrNull()
                ?.activityInfo
                ?.let { info -> Intent(ACTION_ALTERNATIVE_STARTUP).setComponent(ComponentName(info.packageName, info.name)) }
        }.getOrNull()

        val launcherIntent = runCatching { pm.getLaunchIntentForPackage(pluginPkg) }.getOrNull()

        val resolvedMain = if (resolvedAlt == null && launcherIntent == null) {
            runCatching {
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).setPackage(pluginPkg), 0)
                    .firstOrNull()
                    ?.activityInfo
                    ?.let { info -> Intent(Intent.ACTION_MAIN).setComponent(ComponentName(info.packageName, info.name)) }
            }.getOrNull()
        } else {
            null
        }

        val intent = resolvedAlt ?: launcherIntent ?: resolvedMain ?: Intent().apply {
            setPackage(pluginPkg)
            setClassName(pluginPkg, "$pluginPkg.MainActivity")
        }

        intent.putExtra("package_name", context.packageName)
        intent.putExtra("host_package", context.packageName)
        intent.putExtra("callback_app", context.packageName)
        intent.putExtra(
            "callback_component",
            ComponentName(context.packageName, MainActivity::class.java.name).flattenToString()
        )
        intent.putExtra(
            "response_receiver",
            ComponentName(context.packageName, SabreBroadcastReceiver::class.java.name).flattenToString()
        )
        intent.putExtra("response_action", "${context.packageName}.SABRE_FETCH_RESPONSE")
        intent.putExtra("protocol_version", SABRE_PROTOCOL_VERSION)
        if (launchContext !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return intent
    }

    internal fun buildHandshakeDataJson(
        responseAction: String,
        requestId: String = UUID.randomUUID().toString()
    ): String {
        val hostReceiverString = ComponentName(
            context.packageName,
            SabreBroadcastReceiver::class.java.name
        ).flattenToString()
        return JSONObject().apply {
            put("protocol_version", SABRE_PROTOCOL_VERSION)
            put("protocol_version_str", SABRE_PROTOCOL_VERSION_STR)
            put("package_name", context.packageName)
            put("request_id", requestId)
            put("response_action", responseAction)
            put("response_package", context.packageName)
            put("response_receiver", hostReceiverString)
            put("host_package", context.packageName)
            put("package", context.packageName)
            put("app_name", "RadarHUD")
        }.toString()
    }

    suspend fun performHandshake(pluginPkg: String): Boolean = withContext(Dispatchers.IO) {
        val responseAction = "${context.packageName}.SABRE_HANDSHAKE_RESPONSE"
        val deferred = CompletableDeferred<String?>()
        activeHandshakeWaiter.set(deferred)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                val sentPkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    runCatching { sentFromPackage }.getOrNull()
                } else null
                val sentUidVal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    runCatching { sentFromUid }.getOrDefault(-1)
                } else -1
                if (SabreBroadcastReceiver.verifyIncomingBroadcast(context, intent, sentPkg, sentUidVal)
                    is SabreBroadcastReceiver.SenderVerificationResult.Denied
                ) {
                    return
                }
                val payload = SabreBroadcastReceiver.extractPayloadJson(intent) ?: "{}"
                if (!deferred.isCompleted) {
                    deferred.complete(payload)
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter().apply {
                addAction(responseAction)
                addAction("${context.packageName}${SabreBroadcastReceiver.SUFFIX_GENERIC_RESPONSE}")
                addAction(SabreBroadcastReceiver.ACTION_HANDSHAKE_RESPONSE)
                addAction(SabreBroadcastReceiver.ACTION_WZSABRE_HANDSHAKE_RESPONSE)
                addAction("$pluginPkg.HANDSHAKE_RESPONSE")
                addAction(SabreBroadcastReceiver.ACTION_RESPONSE)
                addAction(SabreBroadcastReceiver.ACTION_WZSABRE_RESPONSE)
            },
            ContextCompat.RECEIVER_EXPORTED
        )

        try {
            val exportedReceivers = discoverExportedReceivers(pluginPkg)
            val receiverComponent = exportedReceivers.firstOrNull()
                ?: resolvePluginReceiverComponent(pluginPkg)
            val hostReceiverString = ComponentName(
                context.packageName,
                SabreBroadcastReceiver::class.java.name
            ).flattenToString()
            val requestId = UUID.randomUUID().toString()
            val dataJson = buildHandshakeDataJson(responseAction = responseAction, requestId = requestId)

            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    resolvedReceiver = receiverComponent.flattenToShortString(),
                    discoveredReceivers = if (exportedReceivers.isNotEmpty()) {
                        exportedReceivers.map { c -> c.flattenToShortString() }
                    } else {
                        it.discoveredReceivers
                    },
                    lastRequestAtMs = System.currentTimeMillis(),
                    lastSummary = "Sending SABRE v1.2 HANDSHAKE to ${receiverComponent.shortClassName}..."
                )
            }
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.TX,
                "HANDSHAKE -> ${receiverComponent.flattenToShortString()} (package_name=${context.packageName})"
            )

            val targetComponents = (if (exportedReceivers.isNotEmpty()) exportedReceivers else listOf(receiverComponent))
                .distinct()
                .take(2)
            val handshakeActions = listOf(ACTION_HANDSHAKE, "$pluginPkg.HANDSHAKE").distinct()
            for (targetComp in targetComponents) {
                for (action in handshakeActions) {
                    val intent = Intent(action).apply {
                        component = targetComp
                        putExtra("data", dataJson)
                        putExtra("package_name", context.packageName)
                        putExtra("protocol_version", SABRE_PROTOCOL_VERSION)
                        putExtra("request_id", requestId)
                        putExtra("response_action", responseAction)
                        putExtra("response_package", context.packageName)
                        putExtra("response_receiver", hostReceiverString)
                        putExtra("host_package", context.packageName)
                    }
                    runCatching { context.sendBroadcast(intent) }
                }
            }

            val reply = withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { deferred.await() }
            handshakeConfirmed = reply != null
            val profile = reply?.let { parseDiscoveryResponse(pluginPkg, it) }
            if (profile != null) {
                cachedDiscoveryProfiles[pluginPkg] = profile
            }
            if (handshakeConfirmed) {
                lastIpcTimeoutMs = 0L
                val desc = buildString {
                    append(profile?.pluginName ?: pluginPkg)
                    profile?.pluginVersion?.let { append(" v$it") }
                    profile?.requestAction?.let { append(" • req=$it") }
                    profile?.formattedSourcesSummary()?.let { append(" • sources=$it") }
                }
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.RX,
                    "HANDSHAKE ACK: $desc"
                )
                RadarAppState.appendLog("SABRE", "Handshake acknowledged by $desc")
            } else {
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.WARN,
                    "HANDSHAKE timed out after ${HANDSHAKE_TIMEOUT_MS}ms (${receiverComponent.shortClassName})"
                )
            }
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    pluginName = profile?.pluginName ?: it.pluginName,
                    pluginVersion = profile?.pluginVersion ?: it.pluginVersion,
                    resolvedReceiver = receiverComponent.flattenToShortString(),
                    advertisedRequestAction = profile?.requestAction ?: it.advertisedRequestAction,
                    supportedSourcesSummary = profile?.formattedSourcesSummary() ?: it.supportedSourcesSummary,
                    handshakeConfirmed = handshakeConfirmed,
                    fallbackActive = if (handshakeConfirmed) false else it.fallbackActive,
                    lastResponseAtMs = if (handshakeConfirmed) System.currentTimeMillis() else it.lastResponseAtMs,
                    lastSummary = if (handshakeConfirmed) {
                        "Handshake OK (${profile?.pluginName ?: pluginPkg})"
                    } else {
                        "No handshake reply from ${receiverComponent.shortClassName} — check WZSabre Battery -> Unrestricted"
                    }
                )
            }
            handshakeConfirmed
        } finally {
            activeHandshakeWaiter.compareAndSet(deferred, null)
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    suspend fun fetchAlerts(
        location: Location,
        lookaheadMiles: Double,
        allowStandaloneFallback: Boolean,
        forcePluginProbe: Boolean = false
    ): Pair<SabreStatus, List<RoadAlert>> = withContext(Dispatchers.IO) {
        val pluginPkg = detectInstalledPlugin(forceRefresh = forcePluginProbe)
        val nowMs = System.currentTimeMillis()
        val inFailureCooldown = !forcePluginProbe &&
            !handshakeConfirmed &&
            lastIpcTimeoutMs > 0L &&
            (nowMs - lastIpcTimeoutMs) < IPC_FAILURE_COOLDOWN_MS

        if (pluginPkg != null && !inFailureCooldown) {
            val ipcAlerts = fetchViaPluginIpc(pluginPkg, location, lookaheadMiles)
            if (ipcAlerts != null) {
                lastIpcTimeoutMs = 0L
                RadarAppState.updateSabreDiagnostic("Plugin IPC active ($pluginPkg • ${ipcAlerts.size} alerts)")
                return@withContext SabreStatus.PLUGIN_ACTIVE to ipcAlerts
            }
            lastIpcTimeoutMs = System.currentTimeMillis()
        }

        if (allowStandaloneFallback) {
            val directAlerts = fetchViaDirectFeed(location, lookaheadMiles)
            if (pluginPkg != null) {
                RadarAppState.updateSabreDiagnostic(
                    "WZSabre timed out • Direct Feed fallback active (${directAlerts.size} alerts)"
                )
                RadarAppState.updateSabreIpcDiagnostics {
                    it.copy(
                        pluginPackage = pluginPkg,
                        fallbackActive = true,
                        lastAlertCount = directAlerts.size,
                        lastSummary = if (inFailureCooldown) {
                            "Direct Feed fallback active (${directAlerts.size} alerts) — WZSabre retry in ${(IPC_FAILURE_COOLDOWN_MS - (nowMs - lastIpcTimeoutMs)).coerceAtLeast(1_000L) / 1000L}s"
                        } else {
                            "WZSabre timed out • Auto-fallback Direct Feed returned ${directAlerts.size} alert(s)"
                        }
                    )
                }
                if (!inFailureCooldown) {
                    RadarAppState.appendSabreIpcTrace(
                        RadarAppState.SabreIpcDirection.FALLBACK,
                        "Auto-fallback Direct Feed returned ${directAlerts.size} alert(s) while $pluginPkg timed out"
                    )
                }
            } else {
                RadarAppState.updateSabreDiagnostic("Standalone direct feed active (${directAlerts.size} alerts)")
            }
            return@withContext SabreStatus.STANDALONE_ACTIVE to directAlerts
        }

        if (pluginPkg != null) {
            RadarAppState.updateSabreDiagnostic(
                "$pluginPkg installed — tap Launch WZSabre if background IPC sleeps"
            )
            SabreStatus.PLUGIN_ACTIVE to emptyList()
        } else {
            SabreStatus.IDLE to emptyList()
        }
    }

    fun submitAlertFeedback(alertId: String, vote: CrowdVoteType): Boolean {
        val pluginPkg = detectInstalledPlugin() ?: return false
        val profile = cachedDiscoveryProfiles[pluginPkg]
        val componentTarget = resolvePluginReceiverComponent(pluginPkg)
        val dataJson = JSONObject().apply {
            put("protocol_version", SABRE_PROTOCOL_VERSION)
            put("package_name", context.packageName)
            put("alert_id", alertId)
            put("uuid", alertId)
            put("id", alertId)
            put("vote", vote.name)
            put("confirm", vote == CrowdVoteType.CONFIRM)
            put("host_package", context.packageName)
        }.toString()

        val preferredAction = if (vote == CrowdVoteType.CONFIRM) profile?.confirmAction else profile?.denyAction
        val actions = listOfNotNull(preferredAction, ACTION_VOTE, ACTION_SUBMIT_FEEDBACK).distinct()
        actions.forEach { action ->
            val intent = Intent(action).apply {
                component = componentTarget
                putExtra("data", dataJson)
                putExtra("package_name", context.packageName)
                putExtra("host_package", context.packageName)
                putExtra("alert_id", alertId)
                putExtra("vote", vote.name)
            }
            runCatching { context.sendBroadcast(intent) }
        }
        return true
    }

    fun reportNewAlert(
        type: SabreAlertType,
        location: Location,
        roadName: String
    ): RoadAlert {
        val pluginPkg = detectInstalledPlugin()
        if (pluginPkg != null) {
            val profile = cachedDiscoveryProfiles[pluginPkg]
            val componentTarget = resolvePluginReceiverComponent(pluginPkg)
            val dataJson = JSONObject().apply {
                put("protocol_version", SABRE_PROTOCOL_VERSION)
                put("package_name", context.packageName)
                put("type", type.name)
                put("latitude", location.latitude)
                put("longitude", location.longitude)
                put("lat", location.latitude)
                put("lon", location.longitude)
                put("lng", location.longitude)
                put("heading", if (location.hasBearing()) location.bearing.toInt() else 0)
                put("bearing", if (location.hasBearing()) location.bearing else 0f)
                put("road_name", roadName)
                put("host_package", context.packageName)
            }.toString()

            val actions = listOfNotNull(profile?.reportAction, ACTION_REPORT, ACTION_REPORT_ALERT).distinct()
            actions.forEach { action ->
                val intent = Intent(action).apply {
                    component = componentTarget
                    putExtra("data", dataJson)
                    putExtra("package_name", context.packageName)
                    putExtra("host_package", context.packageName)
                    putExtra("type", type.name)
                    putExtra("lat", location.latitude)
                    putExtra("lng", location.longitude)
                    putExtra("bearing", if (location.hasBearing()) location.bearing else 0f)
                    putExtra("road_name", roadName)
                }
                runCatching { context.sendBroadcast(intent) }
            }
        }
        return RoadAlert(
            id = "user_${type.name}_${System.currentTimeMillis()}",
            type = type,
            label = type.label,
            description = "Driver reported ${type.label.lowercase()}",
            lat = location.latitude,
            lng = location.longitude,
            timestampSec = System.currentTimeMillis() / 1000L,
            confidenceThumbs = 1,
            distanceMiles = 0.05,
            lateralMeters = 0.0,
            roadName = roadName,
            source = if (pluginPkg != null) "SABRE Report" else "Driver Report"
        )
    }

    internal fun buildFetchRequestDataJson(
        location: Location,
        lookaheadMiles: Double,
        responseAction: String,
        requestId: String = UUID.randomUUID().toString(),
        discoveryProfile: SabreDiscoveryProfile? = null
    ): String {
        val radiusMeters = ((lookaheadMiles + 1.0) * 1609.344).toInt().coerceAtLeast(1_000)
        val latDelta = radiusMeters / 111_132.0
        val lngDelta = radiusMeters / (111_412.84 * cos(Math.toRadians(location.latitude)).coerceAtLeast(0.1))
        val north = location.latitude + latDelta
        val south = location.latitude - latDelta
        val west = location.longitude - lngDelta
        val east = location.longitude + lngDelta
        val hostReceiverString = ComponentName(
            context.packageName,
            SabreBroadcastReceiver::class.java.name
        ).flattenToString()
        val sourceIds = discoveryProfile?.supportedSources?.map { it.id }?.filter { it.isNotBlank() }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf("waze")

        return JSONObject().apply {
            put("protocol_version", SABRE_PROTOCOL_VERSION)
            put("protocol_version_str", SABRE_PROTOCOL_VERSION_STR)
            put("package_name", context.packageName)
            put("request_id", requestId)
            put("response_action", responseAction)
            put("response_package", context.packageName)
            put("response_receiver", hostReceiverString)
            put("host_package", context.packageName)
            put("source_id", sourceIds.first())
            put("source", sourceIds.first())
            put("sources", JSONArray(sourceIds))
            put("latitude", location.latitude)
            put("longitude", location.longitude)
            put("lat", location.latitude)
            put("lon", location.longitude)
            put("lng", location.longitude)
            put("heading", if (location.hasBearing()) location.bearing.toInt() else 0)
            put("radius", radiusMeters)
            put("radius_m", radiusMeters)
            put("radius_miles", lookaheadMiles + 1.0)
            put("top", north)
            put("bottom", south)
            put("left", west)
            put("right", east)
            put("north", north)
            put("south", south)
            put("west", west)
            put("east", east)
            put(
                "bounds",
                JSONObject().apply {
                    put("top", north)
                    put("bottom", south)
                    put("left", west)
                    put("right", east)
                    put("north", north)
                    put("south", south)
                    put("west", west)
                    put("east", east)
                }
            )
        }.toString()
    }

    internal fun resolveFetchActions(
        pluginPkg: String,
        discoveryProfile: SabreDiscoveryProfile?
    ): List<String> {
        val advertised = discoveryProfile?.requestAction?.trim()?.takeIf { it.isNotBlank() }
        return if (advertised != null) {
            listOf(advertised)
        } else {
            listOf(ACTION_FETCH_REQUEST, ACTION_REQUEST_ALERTS, ACTION_GET_DATA, "$pluginPkg.FETCH").distinct()
        }
    }

    private suspend fun fetchViaPluginIpc(
        pluginPkg: String,
        location: Location,
        lookaheadMiles: Double
    ): List<RoadAlert>? {
        if (!handshakeConfirmed || cachedDiscoveryProfiles[pluginPkg] == null) {
            performHandshake(pluginPkg)
        }

        val profile = cachedDiscoveryProfiles[pluginPkg]
        val hostResponseAction = "${context.packageName}.SABRE_FETCH_RESPONSE"
        val deferred = CompletableDeferred<String?>()
        activeFetchWaiter.set(deferred)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                val sentPkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    runCatching { sentFromPackage }.getOrNull()
                } else null
                val sentUidVal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    runCatching { sentFromUid }.getOrDefault(-1)
                } else -1
                if (SabreBroadcastReceiver.verifyIncomingBroadcast(context, intent, sentPkg, sentUidVal)
                    is SabreBroadcastReceiver.SenderVerificationResult.Denied
                ) {
                    return
                }
                val payload = SabreBroadcastReceiver.extractPayloadJson(intent)
                if (!deferred.isCompleted && !payload.isNullOrBlank()) {
                    deferred.complete(payload)
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(hostResponseAction)
            addAction("${context.packageName}${SabreBroadcastReceiver.SUFFIX_GENERIC_RESPONSE}")
            addAction(ACTION_FETCH_RESPONSE)
            addAction(SabreBroadcastReceiver.ACTION_WZSABRE_FETCH_RESPONSE)
            addAction(SabreBroadcastReceiver.ACTION_ALERT_RESPONSE)
            addAction(SabreBroadcastReceiver.ACTION_ALERTS_RESPONSE)
            addAction(SabreBroadcastReceiver.ACTION_RESPONSE)
            addAction(SabreBroadcastReceiver.ACTION_DATA)
            addAction(SabreBroadcastReceiver.ACTION_ALERTS)
            addAction(SabreBroadcastReceiver.ACTION_ALERTS_UPDATED)
            addAction(SabreBroadcastReceiver.ACTION_WZSABRE_RESPONSE)
            addAction(SabreBroadcastReceiver.ACTION_WZSABRE_ALERTS)
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )

        return try {
            val fetchActions = resolveFetchActions(pluginPkg, profile)
            val receiverComponent = resolvePluginReceiverComponent(pluginPkg, fetchActions.first())
            val hostReceiverString = ComponentName(
                context.packageName,
                SabreBroadcastReceiver::class.java.name
            ).flattenToString()
            val requestId = UUID.randomUUID().toString()
            val radiusMeters = ((lookaheadMiles + 1.0) * 1609.344).toInt().coerceAtLeast(1_000)
            val latDelta = radiusMeters / 111_132.0
            val lngDelta = radiusMeters / (111_412.84 * cos(Math.toRadians(location.latitude)).coerceAtLeast(0.1))
            val north = location.latitude + latDelta
            val south = location.latitude - latDelta
            val west = location.longitude - lngDelta
            val east = location.longitude + lngDelta
            val dataJson = buildFetchRequestDataJson(
                location = location,
                lookaheadMiles = lookaheadMiles,
                responseAction = hostResponseAction,
                requestId = requestId,
                discoveryProfile = profile
            )

            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    resolvedReceiver = receiverComponent.flattenToShortString(),
                    lastRequestAtMs = System.currentTimeMillis(),
                    lastSummary = "Polling $pluginPkg via ${fetchActions.first().substringAfterLast('.')}..."
                )
            }
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.TX,
                "FETCH (${fetchActions.joinToString(",") { it.substringAfterLast('.') }}) -> ${receiverComponent.shortClassName}"
            )

            fetchActions.forEach { action ->
                val fetchIntent = Intent(action).apply {
                    component = receiverComponent
                    putExtra("data", dataJson)
                    putExtra("package_name", context.packageName)
                    putExtra("protocol_version", SABRE_PROTOCOL_VERSION)
                    putExtra("request_id", requestId)
                    putExtra("host_package", context.packageName)
                    putExtra("response_action", hostResponseAction)
                    putExtra("response_package", context.packageName)
                    putExtra("response_receiver", hostReceiverString)
                    putExtra("latitude", location.latitude)
                    putExtra("longitude", location.longitude)
                    putExtra("lat", location.latitude)
                    putExtra("lon", location.longitude)
                    putExtra("lng", location.longitude)
                    putExtra("heading", if (location.hasBearing()) location.bearing.toInt() else 0)
                    putExtra("radius_m", radiusMeters)
                    putExtra("radius", radiusMeters.toFloat())
                    putExtra("top", north)
                    putExtra("bottom", south)
                    putExtra("left", west)
                    putExtra("right", east)
                    putExtra("north", north)
                    putExtra("south", south)
                    putExtra("west", west)
                    putExtra("east", east)
                }
                context.sendBroadcast(fetchIntent)
            }

            val jsonPayload = withTimeoutOrNull(FETCH_TIMEOUT_MS) { deferred.await() }
            if (jsonPayload == null) {
                handshakeConfirmed = false
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.WARN,
                    "FETCH timed out after ${FETCH_TIMEOUT_MS}ms waiting for $pluginPkg"
                )
                RadarAppState.updateSabreIpcDiagnostics {
                    it.copy(
                        pluginPackage = pluginPkg,
                        resolvedReceiver = receiverComponent.flattenToShortString(),
                        handshakeConfirmed = false,
                        lastSummary = "Timed out waiting for $pluginPkg reply — verify Battery Unrestricted & tap Launch WZSabre"
                    )
                }
                return null
            }
            val parsed = parseSabreJson(jsonPayload, source = "SABRE Plugin ($pluginPkg)")
            handshakeConfirmed = true
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.RX,
                "FETCH OK: ${parsed.size} alert(s) from $pluginPkg"
            )
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    resolvedReceiver = receiverComponent.flattenToShortString(),
                    handshakeConfirmed = true,
                    fallbackActive = false,
                    lastResponseAtMs = System.currentTimeMillis(),
                    lastAlertCount = parsed.size,
                    lastSummary = "IPC reply OK: ${parsed.size} alert(s) from $pluginPkg"
                )
            }
            parsed
        } catch (e: Exception) {
            Log.w("SabreClient", "Plugin IPC failed: ${e.message}")
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.WARN,
                "IPC exception: ${e.message ?: "unknown"}"
            )
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    lastSummary = "IPC error: ${e.message ?: "unknown"}"
                )
            }
            null
        } finally {
            activeFetchWaiter.compareAndSet(deferred, null)
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    private fun fetchViaDirectFeed(
        location: Location,
        lookaheadMiles: Double
    ): List<RoadAlert> {
        val radiusMeters = (lookaheadMiles + 1.0) * 1609.344
        val latDelta = radiusMeters / 111_132.0
        val lngDelta = radiusMeters / (111_412.84 * cos(Math.toRadians(location.latitude)).coerceAtLeast(0.1))

        val top = location.latitude + latDelta
        val bottom = location.latitude - latDelta
        val left = location.longitude - lngDelta
        val right = location.longitude + lngDelta

        val url = "https://www.waze.com/live-map/api/georss" +
            "?top=$top&bottom=$bottom&left=$left&right=$right&env=na&types=alerts"

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) RadarHUD/1.0")
            .header("Accept", "application/json")
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    RadarAppState.appendLog("SABRE", "Direct feed HTTP ${response.code}", isWarning = true)
                    RadarAppState.appendSabreIpcTrace(
                        RadarAppState.SabreIpcDirection.WARN,
                        "Direct feed HTTP ${response.code}"
                    )
                    return emptyList()
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return emptyList()
                parseSabreJson(body, source = "Direct Feed")
            }
        }.getOrElse { err ->
            Log.w("SabreClient", "Direct feed error: ${err.message}")
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.WARN,
                "Direct feed error: ${err.message ?: "network"}"
            )
            emptyList()
        }
    }

    fun parseSabreJson(rawJson: String, source: String = "SABRE"): List<RoadAlert> =
        Companion.parseSabreJson(rawJson, source)
}
