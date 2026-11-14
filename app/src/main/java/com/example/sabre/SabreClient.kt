package com.example.sabre

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.util.Log
import androidx.core.content.ContextCompat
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
import java.util.concurrent.TimeUnit
import kotlin.math.cos

/**
 * SABRE Alert Ingestion Client supporting:
 * 1) Plugin IPC Mode: Broadcast intents to installed SABRE plugins (app.sabre.wzsabre / app.sabre.sabreplus).
 * 2) Standalone Mode: Direct HTTP live-traffic alert feed fallback when no plugin APK is installed.
 */
class SabreClient(private val context: Context) {

    companion object {
        private val KNOWN_PLUGIN_PACKAGES = listOf(
            "app.sabre.wzsabre",
            "app.sabre.sabreplus"
        )
        private const val ACTION_HANDSHAKE = "app.sabre.HANDSHAKE"
        private const val ACTION_FETCH_REQUEST = "app.sabre.FETCH_REQUEST"
        private const val ACTION_FETCH_RESPONSE = "app.sabre.FETCH_RESPONSE"
        private const val ACTION_SUBMIT_FEEDBACK = "app.sabre.FEEDBACK"
        private const val ACTION_REPORT_ALERT = "app.sabre.REPORT_ALERT"
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedPluginPackage: String? = null
    @Volatile
    private var lastPluginScanMs: Long = 0L

    fun detectInstalledPlugin(): String? {
        val now = System.currentTimeMillis()
        if (now - lastPluginScanMs < 30_000L && lastPluginScanMs > 0L) {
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
        cachedPluginPackage = found
        lastPluginScanMs = now
        return found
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
                return@withContext SabreStatus.PLUGIN_ACTIVE to ipcAlerts
            }
        }

        if (allowStandaloneFallback) {
            val directAlerts = fetchViaDirectFeed(location, lookaheadMiles)
            return@withContext SabreStatus.STANDALONE_ACTIVE to directAlerts
        }

        SabreStatus.IDLE to emptyList()
    }

    fun submitAlertFeedback(alertId: String, vote: CrowdVoteType): Boolean {
        val pluginPkg = detectInstalledPlugin()
        if (pluginPkg != null) {
            val intent = Intent(ACTION_SUBMIT_FEEDBACK).apply {
                setPackage(pluginPkg)
                putExtra("host_package", context.packageName)
                putExtra("alert_id", alertId)
                putExtra("vote", vote.name)
            }
            runCatching { context.sendBroadcast(intent) }
        }
        return pluginPkg != null
    }

    fun reportNewAlert(
        type: SabreAlertType,
        location: Location,
        roadName: String
    ): RoadAlert {
        val pluginPkg = detectInstalledPlugin()
        if (pluginPkg != null) {
            val intent = Intent(ACTION_REPORT_ALERT).apply {
                setPackage(pluginPkg)
                putExtra("host_package", context.packageName)
                putExtra("type", type.name)
                putExtra("lat", location.latitude)
                putExtra("lng", location.longitude)
                putExtra("bearing", if (location.hasBearing()) location.bearing else 0f)
                putExtra("road_name", roadName)
            }
            runCatching { context.sendBroadcast(intent) }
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

    private suspend fun fetchViaPluginIpc(
        pluginPkg: String,
        location: Location,
        lookaheadMiles: Double
    ): List<RoadAlert>? {
        val deferred = CompletableDeferred<String?>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val payload = intent?.getStringExtra("alerts_json")
                    ?: intent?.getStringExtra("payload")
                    ?: intent?.getStringExtra("data")
                if (!deferred.isCompleted) {
                    deferred.complete(payload)
                }
            }
        }

        val filter = IntentFilter(ACTION_FETCH_RESPONSE)
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )

        return try {
            // Send handshake + fetch request to the SABRE plugin
            val handshake = Intent(ACTION_HANDSHAKE).apply {
                setPackage(pluginPkg)
                putExtra("host_package", context.packageName)
            }
            context.sendBroadcast(handshake)

            val deltaDeg = (lookaheadMiles * 1609.344) / 111_132.0
            val fetchIntent = Intent(ACTION_FETCH_REQUEST).apply {
                setPackage(pluginPkg)
                putExtra("host_package", context.packageName)
                putExtra("response_action", ACTION_FETCH_RESPONSE)
                putExtra("lat", location.latitude)
                putExtra("lng", location.longitude)
                putExtra("top", location.latitude + deltaDeg)
                putExtra("bottom", location.latitude - deltaDeg)
                putExtra("left", location.longitude - deltaDeg)
                putExtra("right", location.longitude + deltaDeg)
            }
            context.sendBroadcast(fetchIntent)

            val jsonPayload = withTimeoutOrNull(3_000L) { deferred.await() }
            jsonPayload?.let { parseSabreJson(it, source = "SABRE Plugin") }
        } catch (e: Exception) {
            Log.w("SabreClient", "Plugin IPC failed: ${e.message}")
            null
        } finally {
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
        val alerts = mutableListOf<RoadAlert>()
        val trimmed = rawJson.trim()
        val array: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                obj.optJSONArray("alerts")
                    ?: obj.optJSONArray("items")
                    ?: JSONArray()
            }
            else -> return emptyList()
        }

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val locObj = item.optJSONObject("location")
            val lat = locObj?.optDouble("y", Double.NaN)
                ?.takeIf { !it.isNaN() }
                ?: item.optDouble("lat", Double.NaN).takeIf { !it.isNaN() }
                ?: item.optDouble("latitude", Double.NaN)
            val lng = locObj?.optDouble("x", Double.NaN)
                ?.takeIf { !it.isNaN() }
                ?: item.optDouble("lng", Double.NaN).takeIf { !it.isNaN() }
                ?: item.optDouble("lon", Double.NaN).takeIf { !it.isNaN() }
                ?: item.optDouble("longitude", Double.NaN)

            if (lat.isNaN() || lng.isNaN()) continue

            val rawType = item.optString("type", "").uppercase()
            val subType = item.optString("subtype", "").uppercase()
            val alertType = mapAlertType(rawType, subType)

            val id = item.optString("uuid").ifBlank {
                item.optString("id").ifBlank { "${alertType.name}_${lat}_${lng}" }
            }
            val street = item.optString("street", item.optString("roadName", ""))
            val desc = item.optString("reportDescription")
                .ifBlank { subType.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() } }
                .ifBlank { alertType.label }
            val thumbs = item.optInt("nThumbsUp", item.optInt("confidence", 1))
            val pubMillis = item.optLong("pubMillis", System.currentTimeMillis())

            alerts.add(
                RoadAlert(
                    id = id,
                    type = alertType,
                    label = alertType.label,
                    description = desc,
                    lat = lat,
                    lng = lng,
                    timestampSec = pubMillis / 1000L,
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
