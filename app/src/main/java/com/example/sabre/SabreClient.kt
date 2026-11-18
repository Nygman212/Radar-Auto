package com.example.sabre

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.state.CrowdVoteType
import com.example.state.RadarAppState
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.cos

/**
 * SABRE Alert Ingestion & IPC Client compatible with `app.sabre.wzsabre`, `app.sabre.sabreplus`,
 * and any `app.sabre.*` plugin implementing the SABRE v1.2 specification:
 * - Explicit `<packageName>.MainBroadcastReceiver` targeting for Android O+ background rules
 * - SABRE `data` JSON extra payloads (`protocol_version`, `request_id`, `response_action`, etc.)
 * - Explicit plugin Activity startup (`launchSabrePlugin`) with `callback_app` / `callback_component`
 *   to wake background-restricted foreground services on Android 12–16
 * - Standalone direct feed fallback when no external SABRE APK is active
 */
class SabreClient(private val context: Context) {

    companion object {
        private val KNOWN_PLUGIN_PACKAGES = listOf(
            "app.sabre.wzsabre",
            "app.sabre.sabreplus"
        )
        const val SABRE_PROTOCOL_VERSION = 1
        const val ACTION_HANDSHAKE = "app.sabre.HANDSHAKE"
        const val ACTION_REQUEST_ALERTS = "app.sabre.REQUEST_ALERTS"
        const val ACTION_FETCH_REQUEST = "app.sabre.FETCH_REQUEST"
        const val ACTION_FETCH_RESPONSE = "app.sabre.FETCH_RESPONSE"
        const val ACTION_VOTE = "app.sabre.VOTE"
        const val ACTION_SUBMIT_FEEDBACK = "app.sabre.FEEDBACK"
        const val ACTION_REPORT = "app.sabre.REPORT"
        const val ACTION_REPORT_ALERT = "app.sabre.REPORT_ALERT"
        const val ACTION_ALTERNATIVE_STARTUP = "sabre.app.ALTERNATIVE_STARTUP"

        private val activeHandshakeWaiter = java.util.concurrent.atomic.AtomicReference<CompletableDeferred<String?>?>(null)
        private val activeFetchWaiter = java.util.concurrent.atomic.AtomicReference<CompletableDeferred<String?>?>(null)

        fun notifyExternalHandshakeAck(payload: String?) {
            val waiter = activeHandshakeWaiter.get()
            if (waiter != null && !waiter.isCompleted) {
                waiter.complete(payload ?: "{}")
            }
        }

        fun notifyExternalFetchPayload(payload: String) {
            val waiter = activeFetchWaiter.get()
            if (waiter != null && !waiter.isCompleted && payload.isNotBlank()) {
                waiter.complete(payload)
            }
        }
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedPluginPackage: String? = null
    @Volatile
    private var lastPluginScanMs: Long = 0L
    @Volatile
    private var handshakeConfirmed: Boolean = false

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

    fun resolvePluginReceiverComponent(
        pluginPkg: String,
        preferredAction: String = ACTION_HANDSHAKE
    ): ComponentName {
        val pm = context.packageManager
        val actionsToProbe = listOf(
            preferredAction,
            ACTION_HANDSHAKE,
            ACTION_REQUEST_ALERTS,
            ACTION_FETCH_REQUEST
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
        return ComponentName(pluginPkg, "$pluginPkg.MainBroadcastReceiver")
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
            launchContext.startActivity(startupIntent)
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

    suspend fun performHandshake(pluginPkg: String): Boolean = withContext(Dispatchers.IO) {
        val responseAction = "${context.packageName}.SABRE_HANDSHAKE_RESPONSE"
        val deferred = CompletableDeferred<String?>()
        activeHandshakeWaiter.set(deferred)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                val sentPkg = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    runCatching { sentFromPackage }.getOrNull()
                } else null
                val sentUidVal = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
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
                addAction(SabreBroadcastReceiver.ACTION_HANDSHAKE_RESPONSE)
            },
            ContextCompat.RECEIVER_EXPORTED
        )

        try {
            val receiverComponent = resolvePluginReceiverComponent(pluginPkg)
            val hostReceiverString = ComponentName(
                context.packageName,
                SabreBroadcastReceiver::class.java.name
            ).flattenToString()
            val dataJson = JSONObject().apply {
                put("protocol_version", SABRE_PROTOCOL_VERSION)
                put("response_action", responseAction)
                put("response_package", context.packageName)
                put("response_receiver", hostReceiverString)
                put("host_package", context.packageName)
            }.toString()

            listOf(ACTION_HANDSHAKE, "$pluginPkg.HANDSHAKE").forEach { action ->
                val intent = Intent(action).apply {
                    component = receiverComponent
                    putExtra("data", dataJson)
                    putExtra("protocol_version", SABRE_PROTOCOL_VERSION)
                    putExtra("response_action", responseAction)
                    putExtra("response_package", context.packageName)
                    putExtra("response_receiver", hostReceiverString)
                    putExtra("host_package", context.packageName)
                }
                runCatching { context.sendBroadcast(intent) }
            }

            val reply = withTimeoutOrNull(2_000L) { deferred.await() }
            handshakeConfirmed = reply != null
            if (handshakeConfirmed) {
                RadarAppState.appendLog("SABRE", "Handshake acknowledged by $pluginPkg")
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
        allowStandaloneFallback: Boolean
    ): Pair<SabreStatus, List<RoadAlert>> = withContext(Dispatchers.IO) {
        val pluginPkg = detectInstalledPlugin()
        if (pluginPkg != null) {
            val ipcAlerts = fetchViaPluginIpc(pluginPkg, location, lookaheadMiles)
            if (ipcAlerts != null) {
                RadarAppState.updateSabreDiagnostic("Plugin IPC active ($pluginPkg • ${ipcAlerts.size} alerts)")
                return@withContext SabreStatus.PLUGIN_ACTIVE to ipcAlerts
            }
            RadarAppState.updateSabreDiagnostic(
                "$pluginPkg installed — tap Launch WZSabre if background IPC sleeps"
            )
        }

        if (allowStandaloneFallback) {
            val directAlerts = fetchViaDirectFeed(location, lookaheadMiles)
            if (pluginPkg == null) {
                RadarAppState.updateSabreDiagnostic("Standalone direct feed active (${directAlerts.size} alerts)")
            }
            return@withContext SabreStatus.STANDALONE_ACTIVE to directAlerts
        }

        if (pluginPkg != null) {
            SabreStatus.PLUGIN_ACTIVE to emptyList()
        } else {
            SabreStatus.IDLE to emptyList()
        }
    }

    fun submitAlertFeedback(alertId: String, vote: CrowdVoteType): Boolean {
        val pluginPkg = detectInstalledPlugin() ?: return false
        val componentTarget = resolvePluginReceiverComponent(pluginPkg)
        val dataJson = JSONObject().apply {
            put("protocol_version", SABRE_PROTOCOL_VERSION)
            put("alert_id", alertId)
            put("uuid", alertId)
            put("vote", vote.name)
            put("confirm", vote == CrowdVoteType.CONFIRM)
            put("host_package", context.packageName)
        }.toString()

        listOf(ACTION_VOTE, ACTION_SUBMIT_FEEDBACK).forEach { action ->
            val intent = Intent(action).apply {
                component = componentTarget
                putExtra("data", dataJson)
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
            val componentTarget = resolvePluginReceiverComponent(pluginPkg)
            val dataJson = JSONObject().apply {
                put("protocol_version", SABRE_PROTOCOL_VERSION)
                put("type", type.name)
                put("latitude", location.latitude)
                put("longitude", location.longitude)
                put("lat", location.latitude)
                put("lng", location.longitude)
                put("bearing", if (location.hasBearing()) location.bearing else 0f)
                put("road_name", roadName)
                put("host_package", context.packageName)
            }.toString()

            listOf(ACTION_REPORT, ACTION_REPORT_ALERT).forEach { action ->
                val intent = Intent(action).apply {
                    component = componentTarget
                    putExtra("data", dataJson)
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
        requestId: String = UUID.randomUUID().toString()
    ): String {
        val radiusMeters = (lookaheadMiles + 1.0) * 1609.344
        val latDelta = radiusMeters / 111_132.0
        val lngDelta = radiusMeters / (111_412.84 * cos(Math.toRadians(location.latitude)).coerceAtLeast(0.1))
        val hostReceiverString = ComponentName(
            context.packageName,
            SabreBroadcastReceiver::class.java.name
        ).flattenToString()
        return JSONObject().apply {
            put("protocol_version", SABRE_PROTOCOL_VERSION)
            put("request_id", requestId)
            put("response_action", responseAction)
            put("response_package", context.packageName)
            put("response_receiver", hostReceiverString)
            put("host_package", context.packageName)
            put("latitude", location.latitude)
            put("longitude", location.longitude)
            put("lat", location.latitude)
            put("lng", location.longitude)
            put("radius", radiusMeters.toFloat())
            put("top", location.latitude + latDelta)
            put("bottom", location.latitude - latDelta)
            put("left", location.longitude - lngDelta)
            put("right", location.longitude + lngDelta)
        }.toString()
    }

    private suspend fun fetchViaPluginIpc(
        pluginPkg: String,
        location: Location,
        lookaheadMiles: Double
    ): List<RoadAlert>? {
        if (!handshakeConfirmed) {
            performHandshake(pluginPkg)
        }

        val hostResponseAction = "${context.packageName}.SABRE_FETCH_RESPONSE"
        val deferred = CompletableDeferred<String?>()
        activeFetchWaiter.set(deferred)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                val sentPkg = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    runCatching { sentFromPackage }.getOrNull()
                } else null
                val sentUidVal = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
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
            addAction(ACTION_FETCH_RESPONSE)
            addAction(SabreBroadcastReceiver.ACTION_ALERT_RESPONSE)
            addAction(SabreBroadcastReceiver.ACTION_ALERTS)
            addAction(SabreBroadcastReceiver.ACTION_ALERTS_UPDATED)
            addAction(SabreBroadcastReceiver.ACTION_WZSABRE_RESPONSE)
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )

        return try {
            val receiverComponent = resolvePluginReceiverComponent(pluginPkg, ACTION_REQUEST_ALERTS)
            val hostReceiverString = ComponentName(
                context.packageName,
                SabreBroadcastReceiver::class.java.name
            ).flattenToString()
            val requestId = UUID.randomUUID().toString()
            val radiusMeters = (lookaheadMiles + 1.0) * 1609.344
            val latDelta = radiusMeters / 111_132.0
            val lngDelta = radiusMeters / (111_412.84 * cos(Math.toRadians(location.latitude)).coerceAtLeast(0.1))
            val dataJson = buildFetchRequestDataJson(
                location = location,
                lookaheadMiles = lookaheadMiles,
                responseAction = hostResponseAction,
                requestId = requestId
            )

            // Send explicit MainBroadcastReceiver intents supporting both SABRE v1.2 REQUEST_ALERTS and legacy FETCH_REQUEST
            listOf(ACTION_REQUEST_ALERTS, ACTION_FETCH_REQUEST).forEach { action ->
                val fetchIntent = Intent(action).apply {
                    component = receiverComponent
                    putExtra("data", dataJson)
                    putExtra("protocol_version", SABRE_PROTOCOL_VERSION)
                    putExtra("request_id", requestId)
                    putExtra("host_package", context.packageName)
                    putExtra("response_action", hostResponseAction)
                    putExtra("response_package", context.packageName)
                    putExtra("response_receiver", hostReceiverString)
                    putExtra("latitude", location.latitude)
                    putExtra("longitude", location.longitude)
                    putExtra("lat", location.latitude)
                    putExtra("lng", location.longitude)
                    putExtra("radius", radiusMeters.toFloat())
                    putExtra("top", location.latitude + latDelta)
                    putExtra("bottom", location.latitude - latDelta)
                    putExtra("left", location.longitude - lngDelta)
                    putExtra("right", location.longitude + lngDelta)
                }
                context.sendBroadcast(fetchIntent)
            }

            val jsonPayload = withTimeoutOrNull(3_200L) { deferred.await() }
            if (jsonPayload == null) {
                handshakeConfirmed = false
            }
            jsonPayload?.let { parseSabreJson(it, source = "SABRE Plugin ($pluginPkg)") }
        } catch (e: Exception) {
            Log.w("SabreClient", "Plugin IPC failed: ${e.message}")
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
                    return emptyList()
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return emptyList()
                parseSabreJson(body, source = "Direct Feed")
            }
        }.getOrElse { err ->
            Log.w("SabreClient", "Direct feed error: ${err.message}")
            emptyList()
        }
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
            val alertType = mapAlertType(rawType, subType)

            val id = item.optString("alert_id").ifBlank {
                item.optString("uuid").ifBlank {
                    item.optString("id").ifBlank { "${alertType.name}_${lat}_${lng}" }
                }
            }
            val street = item.optString("street", item.optString("roadName", item.optString("road_name", "")))
            val desc = item.optString("reportDescription")
                .ifBlank { item.optString("description") }
                .ifBlank { subType.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() } }
                .ifBlank { alertType.label }
            val thumbs = item.optInt(
                "nThumbsUp",
                item.optInt("thumbs_up", item.optInt("confidence", item.optInt("reliability", 1)))
            )
            val rawTimestamp = item.optLong("pubMillis", item.optLong("timestamp", System.currentTimeMillis()))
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

    private fun mapAlertType(type: String, subType: String): SabreAlertType {
        return when {
            type.contains("POLICE") || subType.contains("POLICE") -> SabreAlertType.POLICE
            subType.contains("SPEED_TRAP") || type.contains("SPEED_TRAP") -> SabreAlertType.SPEED_TRAP
            type.contains("CAMERA") || subType.contains("CAMERA") -> SabreAlertType.CAMERA
            type.contains("ACCIDENT") || subType.contains("ACCIDENT") -> SabreAlertType.ACCIDENT
            type.contains("CONSTRUCTION") || subType.contains("CONSTRUCTION") -> SabreAlertType.CONSTRUCTION
            type.contains("WEATHER") || subType.contains("FOG") || subType.contains("ICE") -> SabreAlertType.WEATHER
            type.contains("HAZARD") || type.contains("JAM") -> SabreAlertType.HAZARD
            else -> SabreAlertType.OTHER
        }
    }
}
