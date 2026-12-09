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
import com.example.db.AlertDatabaseRepository
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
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
        const val ACTION_ALERTS_RESPONSE = "app.sabre.ALERTS_RESPONSE"
        const val ACTION_RESPONSE = "app.sabre.RESPONSE"
        const val ACTION_DATA = "app.sabre.DATA"
        const val ACTION_ALERTS = "app.sabre.ALERTS"
        const val ACTION_ALERTS_UPDATED = "app.sabre.ALERTS_UPDATED"
        const val ACTION_WZSABRE_RESPONSE = "app.sabre.wzsabre.RESPONSE"
        const val ACTION_WZSABRE_ALERTS = "app.sabre.wzsabre.ALERTS"
        const val ACTION_WZSABRE_HANDSHAKE_RESPONSE = "app.sabre.wzsabre.HANDSHAKE_RESPONSE"
        const val ACTION_WZSABRE_FETCH_RESPONSE = "app.sabre.wzsabre.FETCH_RESPONSE"

        const val SUFFIX_FETCH_RESPONSE = ".SABRE_FETCH_RESPONSE"
        const val SUFFIX_HANDSHAKE_RESPONSE = ".SABRE_HANDSHAKE_RESPONSE"
        const val SUFFIX_GENERIC_RESPONSE = ".SABRE_RESPONSE"

        private val TRUSTED_SABRE_PACKAGES = setOf(
            "app.sabre.wzsabre",
            "app.sabre.sabreplus"
        )

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        @Volatile
        internal var activeZonesOverrideForTest: List<AutoMuteZoneEntity>? = null

        fun isTrustedSabrePackage(packageName: String?): Boolean {
            if (packageName.isNullOrBlank()) return false
            return packageName in TRUSTED_SABRE_PACKAGES || packageName.startsWith("app.sabre.")
        }

        fun isAllowedAction(action: String?, hostPackageName: String): Boolean {
            if (action.isNullOrBlank()) return false
            return action == "${hostPackageName}$SUFFIX_FETCH_RESPONSE" ||
                action == "${hostPackageName}$SUFFIX_HANDSHAKE_RESPONSE" ||
                action == "${hostPackageName}$SUFFIX_GENERIC_RESPONSE" ||
                action == SabreClient.ACTION_FETCH_RESPONSE ||
                action == ACTION_HANDSHAKE_RESPONSE ||
                action == ACTION_ALERT_RESPONSE ||
                action == ACTION_ALERTS_RESPONSE ||
                action == ACTION_RESPONSE ||
                action == ACTION_DATA ||
                action == ACTION_ALERTS ||
                action == ACTION_ALERTS_UPDATED ||
                action == ACTION_WZSABRE_RESPONSE ||
                action == ACTION_WZSABRE_ALERTS ||
                action == ACTION_WZSABRE_HANDSHAKE_RESPONSE ||
                action == ACTION_WZSABRE_FETCH_RESPONSE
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
                "waze_alerts",
                "json",
                "response",
                "result",
                "body"
            )
            for (key in keys) {
                val raw = intent.getStringExtra(key)
                if (!raw.isNullOrBlank()) {
                    return if (raw.length <= MAX_PAYLOAD_CHARS) raw else null
                }
            }
            // Fallback: scan any string extra containing a JSON object or array
            val extras = intent.extras ?: return null
            for (extraKey in extras.keySet()) {
                val value = extras.getString(extraKey) ?: continue
                val trimmed = value.trim()
                if ((trimmed.startsWith("{") || trimmed.startsWith("[")) && trimmed.length <= MAX_PAYLOAD_CHARS) {
                    return value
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
            // Log raw incoming broadcast immediately before sender verification, request_id checks,
            // or JSON deserialization (deduplicated against unified dynamic receiver within 250ms).
            SabreClient.logRawIncomingBroadcast(intent, context.packageName)

            val verification = verifyIncomingBroadcast(context, intent, sentFromPackage, sentFromUid)
            if (verification is SenderVerificationResult.Denied) {
                Log.w(TAG, "Rejected SABRE broadcast: ${verification.reason}")
                RadarAppState.appendLog("SABRE SEC", verification.reason, isWarning = true)
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.WARN,
                    "Rejected RX (${intent.action.orEmpty()}): ${verification.reason}"
                )
                return ProcessOutcome(accepted = false, rejectionReason = verification.reason)
            }

            val verifiedSource = (verification as SenderVerificationResult.Allowed).verifiedSourcePackage
            val action = intent.action.orEmpty()
            val payload = extractPayloadJson(intent)

            val isHandshakeAction = action == "${context.packageName}$SUFFIX_HANDSHAKE_RESPONSE" ||
                action == ACTION_HANDSHAKE_RESPONSE ||
                action == ACTION_WZSABRE_HANDSHAKE_RESPONSE

            if (isHandshakeAction) {
                val ackPayload = payload ?: "{}"
                val errorMsg = SabreClient.extractErrorMessage(ackPayload)
                SabreClient.notifyExternalHandshakeAck(ackPayload, verifiedSource)
                RadarAppState.updateSabreStatus(
                    if (errorMsg == null) SabreStatus.PLUGIN_ACTIVE else SabreStatus.ERROR,
                    verifiedSource
                )
                RadarAppState.updateSabreDiagnostic(
                    if (errorMsg == null) "Plugin IPC ready ($verifiedSource)"
                    else "Handshake error ($verifiedSource): $errorMsg"
                )
                RadarAppState.updateSabreIpcDiagnostics {
                    it.copy(
                        pluginPackage = verifiedSource,
                        handshakeConfirmed = errorMsg == null,
                        lastErrorMessage = errorMsg,
                        lastResponseAtMs = System.currentTimeMillis(),
                        lastSummary = if (errorMsg == null) {
                            "Handshake ACK received from $verifiedSource"
                        } else {
                            "Handshake error: $errorMsg"
                        }
                    )
                }
                val preview = SabreClient.formatRawPayloadPreview(ackPayload, SabreClient.MAX_TRACE_PAYLOAD_CHARS)
                if (!errorMsg.isNullOrBlank()) {
                    RadarAppState.appendSabreIpcTrace(
                        RadarAppState.SabreIpcDirection.WARN,
                        "Manifest RX Handshake ACK ERROR (${action.substringAfterLast('.')}) from $verifiedSource | error_message=$errorMsg | data=$preview"
                    )
                } else {
                    RadarAppState.appendSabreIpcTrace(
                        RadarAppState.SabreIpcDirection.RX,
                        "Manifest RX Handshake ACK (${action.substringAfterLast('.')}) from $verifiedSource | data=$preview"
                    )
                }
                RadarAppState.appendLog(
                    "SABRE RX",
                    if (errorMsg == null) "Handshake confirmed by $verifiedSource" else "Handshake error from $verifiedSource: $errorMsg",
                    isWarning = errorMsg != null
                )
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
                val hasAlertCollection = SabreClient.hasAlertCollection(rootObj)
                val hasErrorMsg = !SabreClient.extractErrorMessage(trimmed).isNullOrBlank()

                if (!hasAlertCollection && !hasErrorMsg &&
                    (rootObj.has("protocol_version") || rootObj.has("request_action") || rootObj.has("supported_sources"))
                ) {
                    SabreClient.notifyExternalHandshakeAck(trimmed, verifiedSource)
                    RadarAppState.updateSabreStatus(SabreStatus.PLUGIN_ACTIVE, verifiedSource)
                    RadarAppState.updateSabreDiagnostic("Plugin IPC ready ($verifiedSource)")
                    RadarAppState.appendSabreIpcTrace(
                        RadarAppState.SabreIpcDirection.RX,
                        "Manifest RX Discovery JSON from $verifiedSource | data=${SabreClient.formatRawPayloadPreview(trimmed, SabreClient.MAX_TRACE_PAYLOAD_CHARS)}"
                    )
                    return ProcessOutcome(
                        accepted = true,
                        verifiedSource = verifiedSource,
                        isHandshake = true
                    )
                }
            }

            val handledByActiveFetch = SabreClient.notifyExternalFetchPayload(trimmed, verifiedSource)
            val envelope = SabreClient.parseFetchResponseEnvelope(
                rawJson = trimmed,
                source = "SABRE Plugin ($verifiedSource)"
            )
            if (!handledByActiveFetch) {
                publishLateFetchPayload(context, verifiedSource, trimmed)
            }
            return ProcessOutcome(
                accepted = true,
                verifiedSource = verifiedSource,
                alertsParsed = envelope.alerts.size
            )
        }

        /**
         * Parses and publishes a FETCH response payload received outside an active wait window
         * (e.g., a late WzSabre reply arriving after the 20s timeout or an unsolicited push).
         */
        internal fun publishLateFetchPayload(
            context: Context,
            verifiedSource: String,
            rawPayload: String
        ) {
            val sourceLabel = "SABRE Plugin ($verifiedSource)"
            val envelope = SabreClient.parseFetchResponseEnvelope(
                rawJson = rawPayload,
                source = sourceLabel
            )
            // Multi-batch late reply keyed strictly by request_id: reassemble without double-counting
            if (!envelope.requestId.isNullOrBlank() && envelope.nBatches > 1) {
                val assembled = SabreClient.lateBatchAssembler.acceptPayload(
                    rawPayload = rawPayload,
                    fallbackSource = sourceLabel,
                    autoCreateOnUnknownRequestId = true
                )
                if (assembled != null) {
                    val (acc, outcome) = assembled
                    if (!outcome.isComplete) {
                        RadarAppState.appendSabreIpcTrace(
                            RadarAppState.SabreIpcDirection.RX,
                            "Late multi-batch buffered [${outcome.receivedCount}/${outcome.expectedBatches}] for req=${envelope.requestId.take(8)} from $verifiedSource"
                        )
                        return
                    }
                    val snapshot = acc.currentSnapshot()
                    if (!snapshot.errorMessage.isNullOrBlank() && snapshot.alerts.isEmpty()) {
                        publishLateFetchError(verifiedSource, rawPayload, snapshot.errorMessage)
                    } else {
                        publishAlertsToState(context, verifiedSource, snapshot.alerts, rawPayload, snapshot.errorMessage)
                    }
                    return
                }
            }

            if (!envelope.errorMessage.isNullOrBlank() && envelope.alerts.isEmpty()) {
                publishLateFetchError(verifiedSource, rawPayload, envelope.errorMessage)
            } else {
                publishAlertsToState(context, verifiedSource, envelope.alerts, rawPayload, envelope.errorMessage)
            }
        }

        private fun publishLateFetchError(
            verifiedSource: String,
            rawPayload: String,
            errorMessage: String
        ) {
            val rawPreview = SabreClient.formatRawPayloadPreview(rawPayload, SabreClient.MAX_TRACE_PAYLOAD_CHARS)
            RadarAppState.updateSabreStatus(SabreStatus.ERROR, verifiedSource)
            RadarAppState.updateSabreDiagnostic("WZSabre error: $errorMessage")
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = verifiedSource,
                    handshakeConfirmed = SabreClient.isHandshakeCached(verifiedSource),
                    consecutiveFetchTimeouts = 0,
                    lastErrorMessage = errorMessage,
                    lastResponseAtMs = System.currentTimeMillis(),
                    lastSummary = "Plugin error_message: $errorMessage"
                )
            }
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.WARN,
                "RX FETCH ERROR from $verifiedSource | error_message=$errorMessage | data=$rawPreview"
            )
            RadarAppState.appendLog("SABRE RX", "Plugin error: $errorMessage", isWarning = true)
        }

        private fun publishAlertsToState(
            context: Context,
            verifiedSource: String,
            alerts: List<RoadAlert>,
            rawPayloadJson: String = "",
            errorMessage: String? = null
        ) {
            val locationGranted = hasLocationPermission(context)
            val loc = if (locationGranted) RadarAppState.currentLocation.value else null
            val settings = RadarAppState.settings.value
            val appContext = context.applicationContext
            val repo = AlertDatabaseRepository.getInstance(appContext)
            val activeZones = activeZonesOverrideForTest ?: repo.cachedAutoMuteZones
            val categoryFilteredAlerts = alerts.filter { settings.wazeAlertFilters.matches(it) }
            val visibleAlerts = if (settings.autoLockoutsEnabled && activeZones.isNotEmpty()) {
                AutoMuteIntelligenceEngine.filterUnmutedSabreAlerts(categoryFilteredAlerts, activeZones)
            } else {
                categoryFilteredAlerts
            }

            RadarAppState.updateSabreStatus(SabreStatus.PLUGIN_ACTIVE, verifiedSource)
            val routePoints = RadarAppState.routePoints.value
            val validLoc = loc?.takeIf { SabreClient.isValidGpsCoordinates(it.latitude, it.longitude) }
            val bearingDeg = if (validLoc != null && validLoc.hasBearing()) validLoc.bearing.toDouble() else null
            val directionallyFilteredAlerts = if (validLoc != null || routePoints.size >= 2) {
                AheadFilter.filterAlertsByDirection(
                    alerts = visibleAlerts,
                    routePoints = routePoints,
                    vehicleBearingDeg = bearingDeg
                )
            } else {
                visibleAlerts
            }
            if (validLoc != null) {
                val speedMps = if (validLoc.hasSpeed()) validLoc.speed.toDouble() else 0.0
                val filtered = AheadFilter.filterAheadPoints(
                    carPoint = LatLngPoint(validLoc.latitude, validLoc.longitude),
                    bearingDeg = bearingDeg,
                    speedMps = speedMps,
                    routePoints = routePoints,
                    rawAlerts = directionallyFilteredAlerts,
                    corridorWidthMeters = settings.corridorWidthMeters.toDouble(),
                    lookaheadMiles = settings.lookaheadMiles.toDouble()
                )
                RadarAppState.updateSabreAlerts(directionallyFilteredAlerts, filtered.alerts, filtered.mode)
                RadarAppState.updateSabreDiagnostic(
                    "Plugin IPC active ($verifiedSource • ${directionallyFilteredAlerts.size} alert(s), ${filtered.alerts.size} ahead)"
                )
            } else {
                RadarAppState.updateSabreAlerts(
                    directionallyFilteredAlerts,
                    directionallyFilteredAlerts,
                    FilterMode.NO_FIX
                )
                val suffix = if (!locationGranted) {
                    " • Grant Location for corridor filtering"
                } else {
                    " • Awaiting GPS fix"
                }
                RadarAppState.updateSabreDiagnostic(
                    "Plugin IPC active ($verifiedSource • ${directionallyFilteredAlerts.size} alert(s)$suffix)"
                )
            }
            if (directionallyFilteredAlerts.isNotEmpty()) {
                receiverScope.launch(Dispatchers.IO) {
                    runCatching {
                        val persistedZones = activeZonesOverrideForTest ?: repo.getAllZonesSnapshot()
                        val toPersist = if (settings.autoLockoutsEnabled && persistedZones.isNotEmpty()) {
                            AutoMuteIntelligenceEngine.filterUnmutedSabreAlerts(directionallyFilteredAlerts, persistedZones)
                        } else {
                            directionallyFilteredAlerts
                        }
                        if (toPersist.isNotEmpty()) {
                            repo.recordSabreAlerts(toPersist)
                        }
                    }
                }
            }
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = verifiedSource,
                    handshakeConfirmed = SabreClient.isHandshakeCached(verifiedSource) || errorMessage.isNullOrBlank(),
                    consecutiveFetchTimeouts = 0,
                    lastErrorMessage = errorMessage,
                    lastResponseAtMs = System.currentTimeMillis(),
                    lastAlertCount = visibleAlerts.size,
                    lastSummary = if (!errorMessage.isNullOrBlank()) {
                        "Plugin error_message: $errorMessage (${visibleAlerts.size} alert(s))"
                    } else {
                        "Received ${visibleAlerts.size} alert(s) from $verifiedSource"
                    }
                )
            }
            val rawSuffix = if (rawPayloadJson.isNotBlank()) {
                " | data=${SabreClient.formatRawPayloadPreview(rawPayloadJson, SabreClient.MAX_TRACE_PAYLOAD_CHARS)}"
            } else {
                ""
            }
            val errSuffix = if (!errorMessage.isNullOrBlank()) " | error_message=$errorMessage" else ""
            RadarAppState.appendSabreIpcTrace(
                if (!errorMessage.isNullOrBlank()) RadarAppState.SabreIpcDirection.WARN else RadarAppState.SabreIpcDirection.RX,
                "Manifest RX ${visibleAlerts.size} alert(s) from $verifiedSource$errSuffix$rawSuffix"
            )
            RadarAppState.appendLog("SABRE RX", "Parsed ${visibleAlerts.size} alert(s) from $verifiedSource")
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        // Immediately log raw incoming broadcast before any action filter, verification,
        // request_id matching, or JSON parsing so late/malformed replies are always visible.
        SabreClient.logRawIncomingBroadcast(intent, context.packageName)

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
