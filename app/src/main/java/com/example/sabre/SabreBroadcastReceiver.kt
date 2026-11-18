package com.example.sabre

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.heatmap.SabreAlertHistoryStore
import com.example.state.FilterMode
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RoadAlert
import com.example.state.SabreStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Manifest-registered BroadcastReceiver for `app.sabre.wzsabre` / `app.sabre.sabreplus` IPC.
 *
 * Enforces:
 * 1. Action allowlist check (only known SABRE handshake & alert payload actions).
 * 2. Sender identity / UID verification (`sentFromPackage` / `sentFromUid` on Android 14+,
 *    claimed sender package & installed plugin verification via [PackageManager] on older APIs).
 * 3. Host permission checks (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`) before applying
 *    corridor ahead-filtering on GPS coordinates, while safely ingesting raw alerts if location
 *    permission is not yet granted.
 * 4. Strict payload size & coordinate validation before parsing alert JSON and dispatching to
 *    [SabreClient] and [RadarAppState].
 */
class SabreBroadcastReceiver : BroadcastReceiver() {

    sealed class SenderVerificationResult {
        data class Allowed(val verifiedSourcePackage: String) : SenderVerificationResult()
        data class Denied(val reason: String) : SenderVerificationResult()
    }

    data class ProcessOutcome(
        val accepted: Boolean,
        val verifiedSource: String? = null,
        val alertsParsed: Int = 0,
        val isHandshake: Boolean = false,
        val rejectionReason: String? = null
    )

    companion object {
        private const val TAG = "SabreBroadcastRx"
        const val MAX_PAYLOAD_CHARS = 1_048_576

        const val ACTION_HANDSHAKE_RESPONSE = "app.sabre.HANDSHAKE_RESPONSE"
        const val ACTION_ALERT_RESPONSE = "app.sabre.ALERT_RESPONSE"
        const val ACTION_ALERTS = "app.sabre.ALERTS"
        const val ACTION_ALERTS_UPDATED = "app.sabre.ALERTS_UPDATED"
        const val ACTION_WZSABRE_RESPONSE = "app.sabre.wzsabre.RESPONSE"

        const val SUFFIX_FETCH_RESPONSE = ".SABRE_FETCH_RESPONSE"
        const val SUFFIX_HANDSHAKE_RESPONSE = ".SABRE_HANDSHAKE_RESPONSE"

        private val TRUSTED_SABRE_PACKAGES = setOf(
            "app.sabre.wzsabre",
            "app.sabre.sabreplus"
        )

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        fun isTrustedSabrePackage(packageName: String?): Boolean {
            if (packageName.isNullOrBlank()) return false
            return packageName in TRUSTED_SABRE_PACKAGES || packageName.startsWith("app.sabre.")
        }

        fun isAllowedAction(action: String?, hostPackageName: String): Boolean {
            if (action.isNullOrBlank()) return false
            return action == "${hostPackageName}$SUFFIX_FETCH_RESPONSE" ||
                action == "${hostPackageName}$SUFFIX_HANDSHAKE_RESPONSE" ||
                action == SabreClient.ACTION_FETCH_RESPONSE ||
                action == ACTION_HANDSHAKE_RESPONSE ||
                action == ACTION_ALERT_RESPONSE ||
                action == ACTION_ALERTS ||
                action == ACTION_ALERTS_UPDATED ||
                action == ACTION_WZSABRE_RESPONSE
        }

        fun hasLocationPermission(context: Context): Boolean {
            val fine = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            return fine || coarse
        }

        fun verifyIncomingBroadcast(
            context: Context,
            intent: Intent,
            sentFromPackage: String?,
            sentFromUid: Int
        ): SenderVerificationResult {
            if (!isAllowedAction(intent.action, context.packageName)) {
                return SenderVerificationResult.Denied("Unsupported broadcast action: ${intent.action}")
            }

            val pm = context.packageManager

            if (!sentFromPackage.isNullOrBlank()) {
                val isSelf = sentFromPackage == context.packageName
                val isTrustedPlugin = isTrustedSabrePackage(sentFromPackage)
                if (!isSelf && !isTrustedPlugin) {
                    return SenderVerificationResult.Denied("Untrusted sender package: $sentFromPackage")
                }
                if (sentFromUid >= 0) {
                    val expectedUid = if (isSelf) {
                        Process.myUid()
                    } else {
                        runCatching { pm.getApplicationInfo(sentFromPackage, 0).uid }.getOrNull()
                    }
                    if (expectedUid == null || expectedUid != sentFromUid) {
                        return SenderVerificationResult.Denied(
                            "Sender UID mismatch for $sentFromPackage (got $sentFromUid, expected $expectedUid)"
                        )
                    }
                }
                return SenderVerificationResult.Allowed(sentFromPackage)
            }

            // Fallback verification for Android < 14 (or test harness without sentFromPackage)
            val declaredSender = listOf("source_package", "sender_package", "plugin_package")
                .firstNotNullOfOrNull { key -> intent.getStringExtra(key)?.takeIf { it.isNotBlank() } }

            if (declaredSender != null) {
                val isSelf = declaredSender == context.packageName
                if (!isSelf && !isTrustedSabrePackage(declaredSender)) {
                    return SenderVerificationResult.Denied("Untrusted declared sender: $declaredSender")
                }
                if (!isSelf) {
                    val installed = runCatching {
                        pm.getPackageInfo(declaredSender, 0)
                        true
                    }.getOrDefault(false)
                    if (!installed) {
                        return SenderVerificationResult.Denied("Declared plugin not installed: $declaredSender")
                    }
                }
                return SenderVerificationResult.Allowed(declaredSender)
            }

            val installedPlugin = SabreClient(context).detectInstalledPlugin()
            return if (installedPlugin != null) {
                SenderVerificationResult.Allowed(installedPlugin)
            } else if (sentFromUid == Process.myUid()) {
                SenderVerificationResult.Allowed(context.packageName)
            } else {
                SenderVerificationResult.Denied("No installed SABRE plugin or verified sender UID")
            }
        }

        fun extractPayloadJson(intent: Intent): String? {
            val keys = listOf(
                "data",
                "alerts_json",
                "payload",
                "alerts",
                "radar_alerts",
                "waze_alerts"
            )
            for (key in keys) {
                val raw = intent.getStringExtra(key)
                if (!raw.isNullOrBlank()) {
                    return if (raw.length <= MAX_PAYLOAD_CHARS) raw else null
                }
            }
            return null
        }

        internal fun processValidatedIntent(
            context: Context,
            intent: Intent,
            sentFromPackage: String?,
            sentFromUid: Int
        ): ProcessOutcome {
            val verification = verifyIncomingBroadcast(context, intent, sentFromPackage, sentFromUid)
            if (verification is SenderVerificationResult.Denied) {
                Log.w(TAG, "Rejected SABRE broadcast: ${verification.reason}")
                RadarAppState.appendLog("SABRE SEC", verification.reason, isWarning = true)
                return ProcessOutcome(accepted = false, rejectionReason = verification.reason)
            }

            val verifiedSource = (verification as SenderVerificationResult.Allowed).verifiedSourcePackage
            val action = intent.action.orEmpty()
            val payload = extractPayloadJson(intent)

            val isHandshakeAction = action == "${context.packageName}$SUFFIX_HANDSHAKE_RESPONSE" ||
                action == ACTION_HANDSHAKE_RESPONSE

            if (isHandshakeAction) {
                val ackPayload = payload ?: "{}"
                SabreClient.notifyExternalHandshakeAck(ackPayload)
                RadarAppState.updateSabreStatus(SabreStatus.PLUGIN_ACTIVE, verifiedSource)
                RadarAppState.updateSabreDiagnostic("Plugin IPC ready ($verifiedSource)")
                RadarAppState.appendLog("SABRE RX", "Handshake confirmed by $verifiedSource")
                return ProcessOutcome(
                    accepted = true,
                    verifiedSource = verifiedSource,
                    isHandshake = true
                )
            }

            if (payload.isNullOrBlank()) {
                return ProcessOutcome(
                    accepted = false,
                    verifiedSource = verifiedSource,
                    rejectionReason = "Empty or oversized SABRE alert JSON payload"
                )
            }

            val trimmed = payload.trim()
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
                return ProcessOutcome(
                    accepted = false,
                    verifiedSource = verifiedSource,
                    rejectionReason = "Malformed non-JSON SABRE payload"
                )
            }

            // Detect handshake JSON inside generic response action when no alert array is included
            if (trimmed.startsWith("{")) {
                val rootObj = runCatching { JSONObject(trimmed) }.getOrNull()
                if (rootObj == null) {
                    return ProcessOutcome(
                        accepted = false,
                        verifiedSource = verifiedSource,
                        rejectionReason = "Invalid JSON syntax in SABRE broadcast"
                    )
                }
                val hasAlertCollection = rootObj.has("alerts") ||
                    rootObj.has("items") ||
                    rootObj.has("radar_alerts") ||
                    rootObj.has("waze_alerts") ||
                    (rootObj.optJSONArray("data") != null) ||
                    (rootObj.optJSONObject("data")?.let {
                        it.has("alerts") || it.has("items")
                    } == true)

                if (!hasAlertCollection && rootObj.has("protocol_version")) {
                    SabreClient.notifyExternalHandshakeAck(trimmed)
                    RadarAppState.updateSabreStatus(SabreStatus.PLUGIN_ACTIVE, verifiedSource)
                    RadarAppState.updateSabreDiagnostic("Plugin IPC ready ($verifiedSource)")
                    return ProcessOutcome(
                        accepted = true,
                        verifiedSource = verifiedSource,
                        isHandshake = true
                    )
                }
            }

            SabreClient.notifyExternalFetchPayload(trimmed)
            val parsedAlerts = SabreClient(context).parseSabreJson(
                rawJson = trimmed,
                source = "SABRE Plugin ($verifiedSource)"
            )
            publishAlertsToState(context, verifiedSource, parsedAlerts)
            return ProcessOutcome(
                accepted = true,
                verifiedSource = verifiedSource,
                alertsParsed = parsedAlerts.size
            )
        }

        private fun publishAlertsToState(
            context: Context,
            verifiedSource: String,
            alerts: List<RoadAlert>
        ) {
            val locationGranted = hasLocationPermission(context)
            val loc = if (locationGranted) RadarAppState.currentLocation.value else null
            val settings = RadarAppState.settings.value

            RadarAppState.updateSabreStatus(SabreStatus.PLUGIN_ACTIVE, verifiedSource)
            if (loc != null) {
                val speedMps = if (loc.hasSpeed()) loc.speed.toDouble() else 0.0
                val bearingDeg = if (loc.hasBearing()) loc.bearing.toDouble() else null
                val filtered = AheadFilter.filterAheadPoints(
                    carPoint = LatLngPoint(loc.latitude, loc.longitude),
                    bearingDeg = bearingDeg,
                    speedMps = speedMps,
                    routePoints = RadarAppState.routePoints.value,
                    rawAlerts = alerts,
                    corridorWidthMeters = settings.corridorWidthMeters.toDouble(),
                    lookaheadMiles = settings.lookaheadMiles.toDouble()
                )
                RadarAppState.updateSabreAlerts(alerts, filtered.alerts, filtered.mode)
                RadarAppState.updateSabreDiagnostic(
                    "Plugin IPC active ($verifiedSource • ${alerts.size} alert(s), ${filtered.alerts.size} ahead)"
                )
            } else {
                RadarAppState.updateSabreAlerts(alerts, alerts, FilterMode.NO_FIX)
                val suffix = if (!locationGranted) {
                    " • Grant Location for corridor filtering"
                } else {
                    " • Awaiting GPS fix"
                }
                RadarAppState.updateSabreDiagnostic(
                    "Plugin IPC active ($verifiedSource • ${alerts.size} alert(s)$suffix)"
                )
            }
            if (alerts.isNotEmpty()) {
                val appContext = context.applicationContext
                receiverScope.launch(Dispatchers.IO) {
                    runCatching { SabreAlertHistoryStore(appContext).recordAlerts(alerts) }
                }
            }
            RadarAppState.appendLog("SABRE RX", "Parsed ${alerts.size} alert(s) from $verifiedSource")
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val sentFromPkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { sentFromPackage }.getOrNull()
        } else {
            null
        }
        val sentFromUidVal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { sentFromUid }.getOrDefault(-1)
        } else {
            -1
        }

        // Fast-fail unsupported actions before allocating goAsync()
        if (!isAllowedAction(intent.action, context.packageName)) {
            Log.w(TAG, "Ignoring unexpected broadcast action: ${intent.action}")
            return
        }

        val pendingResult = goAsync()
        if (pendingResult == null) {
            // Direct unit-test invocation path where goAsync() returns null
            processValidatedIntent(context, intent, sentFromPkg, sentFromUidVal)
            return
        }

        receiverScope.launch {
            try {
                processValidatedIntent(context, intent, sentFromPkg, sentFromUidVal)
            } catch (e: Exception) {
                Log.e(TAG, "Failed handling SABRE broadcast: ${e.message}", e)
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }
}
