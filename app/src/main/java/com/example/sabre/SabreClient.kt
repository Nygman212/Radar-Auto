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
import com.example.state.CrowdVoteType
import com.example.state.RadarAppState
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Strict SABRE Protocol v1.2 Alert Ingestion & IPC Client engineered for `app.sabre.wzsabre`
 * (WZSabre v2.3), `app.sabre.sabreplus`, and any `app.sabre.*` plugin:
 *
 * 1. **HANDSHAKE**: Sends a single explicit broadcast to `<pluginPackage>/.MainBroadcastReceiver`
 *    with action `"<pluginPackage>.HANDSHAKE"` and a clean 3-field JSON `"data"` extra
 *    (`protocol_version`, `package_name`, `response_action`).
 * 2. **FETCH**: Sends a single explicit broadcast to `<pluginPackage>/.MainBroadcastReceiver`
 *    using the exact `"request_action"` advertised by the handshake ACK (defaulting to
 *    `"<pluginPackage>.REQUEST"`) and a clean 6-field JSON `"data"` extra (`request_id`,
 *    `latitude`, `longitude`, `radius`, `response_action`, `package_name`).
 * 3. **RESPONSE & BATCHING**: Reads raw `"data"` JSON replies, inspects `"error_message"` and
 *    `"response"`, reassembles multi-batch responses via `"n_batches"` & `"batch_id"` (returning
 *    partial alerts if timeout expires mid-stream), and logs raw RX JSON (up to 600 chars) plus
 *    explicit `"error_message"` entries in the Diagnostics Live IPC Trace.
 * 4. **NO DIRECT HTTP FALLBACK**: Reports authentic WzSabre plugin status without masking errors.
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
        val alternativeStartupActivity: String? = null,
        val supportedSources: List<SabreSourceInfo> = emptyList(),
        val errorMessage: String? = null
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

    data class SabreFetchResponseEnvelope(
        val requestId: String? = null,
        val errorMessage: String? = null,
        val nBatches: Int = 1,
        val batchId: Int = 0,
        val alerts: List<RoadAlert> = emptyList(),
        val hasResponsePayload: Boolean = false
    )

    /**
     * Thread-safe multi-batch accumulator for a single `request_id`.
     * Stores incoming batches in a [LinkedHashMap] keyed by `batch_id` so duplicate retries
     * overwrite cleanly instead of double-counting alerts.
     */
    internal class FetchBatchAccumulator(
        val requestId: String,
        val source: String,
        val createdAtMs: Long = System.currentTimeMillis()
    ) {
        private val lock = Any()
        private var expectedBatches: Int = 1
        private val batchesById = LinkedHashMap<Int, List<RoadAlert>>()
        private var lastErrorMessage: String? = null
        val completion = CompletableDeferred<BatchSnapshot>()

        data class BatchAcceptOutcome(
            val accepted: Boolean,
            val isDuplicateBatch: Boolean,
            val envelope: SabreFetchResponseEnvelope?,
            val receivedCount: Int,
            val expectedBatches: Int,
            val isComplete: Boolean
        )

        data class BatchSnapshot(
            val alerts: List<RoadAlert>,
            val errorMessage: String?,
            val receivedBatches: Int,
            val expectedBatches: Int,
            val isComplete: Boolean
        )

        fun acceptPayload(rawPayload: String): BatchAcceptOutcome {
            if (rawPayload.isBlank()) {
                return BatchAcceptOutcome(false, false, null, 0, expectedBatches, false)
            }
            if (isHandshakeDiscoveryPayload(rawPayload)) {
                return BatchAcceptOutcome(false, false, null, 0, expectedBatches, false)
            }
            if (!matchesExpectedRequestId(rawPayload, requestId)) {
                return BatchAcceptOutcome(false, false, null, 0, expectedBatches, false)
            }

            val envelope = parseFetchResponseEnvelope(rawPayload, source = source)
            return acceptEnvelope(envelope)
        }

        fun acceptEnvelope(envelope: SabreFetchResponseEnvelope): BatchAcceptOutcome {
            if (!envelope.requestId.isNullOrBlank() && envelope.requestId != requestId) {
                return BatchAcceptOutcome(false, false, null, 0, expectedBatches, false)
            }
            val snapshotToComplete: BatchSnapshot?
            val outcome: BatchAcceptOutcome

            synchronized(lock) {
                if (envelope.nBatches > expectedBatches) {
                    expectedBatches = envelope.nBatches
                }
                val isDuplicate = batchesById.containsKey(envelope.batchId)
                // Always store/overwrite keyed by batch_id so duplicate retries never double-count
                batchesById[envelope.batchId] = envelope.alerts

                if (!envelope.errorMessage.isNullOrBlank()) {
                    lastErrorMessage = envelope.errorMessage
                }

                val isComplete = batchesById.size >= expectedBatches || !lastErrorMessage.isNullOrBlank()
                outcome = BatchAcceptOutcome(
                    accepted = true,
                    isDuplicateBatch = isDuplicate,
                    envelope = envelope,
                    receivedCount = batchesById.size,
                    expectedBatches = expectedBatches,
                    isComplete = isComplete
                )
                snapshotToComplete = if (isComplete) {
                    buildSnapshotLocked()
                } else {
                    null
                }
            }

            if (snapshotToComplete != null && !completion.isCompleted) {
                completion.complete(snapshotToComplete)
            }
            return outcome
        }

        fun currentSnapshot(): BatchSnapshot = synchronized(lock) {
            buildSnapshotLocked()
        }

        fun isComplete(): Boolean = synchronized(lock) {
            batchesById.size >= expectedBatches || !lastErrorMessage.isNullOrBlank()
        }

        private fun buildSnapshotLocked(): BatchSnapshot {
            val dedupedByAlertId = LinkedHashMap<String, RoadAlert>()
            batchesById.entries.sortedBy { it.key }.forEach { (_, batchAlerts) ->
                for (alert in batchAlerts) {
                    dedupedByAlertId[alert.id] = alert
                }
            }
            val complete = batchesById.size >= expectedBatches || !lastErrorMessage.isNullOrBlank()
            return BatchSnapshot(
                alerts = dedupedByAlertId.values.toList(),
                errorMessage = lastErrorMessage,
                receivedBatches = batchesById.size,
                expectedBatches = expectedBatches,
                isComplete = complete
            )
        }
    }

    /**
     * Thread-safe multi-request SABRE FETCH batch assembler keyed strictly by `request_id`.
     * Automatically evicts incomplete assemblies older than [ttlMs] (default 30 seconds).
     */
    internal class SabreBatchAssembler(
        private val ttlMs: Long = BATCH_ASSEMBLY_TTL_MS,
        private val clock: () -> Long = { System.currentTimeMillis() }
    ) {
        private val assemblies = ConcurrentHashMap<String, FetchBatchAccumulator>()
        private val latestRequestId = AtomicReference<String?>(null)

        fun registerRequest(requestId: String, source: String): FetchBatchAccumulator {
            val now = clock()
            evictExpired(now)
            val acc = FetchBatchAccumulator(
                requestId = requestId,
                source = source,
                createdAtMs = now
            )
            assemblies[requestId] = acc
            latestRequestId.set(requestId)
            return acc
        }

        fun acceptPayload(
            rawPayload: String,
            fallbackSource: String = "SABRE",
            autoCreateOnUnknownRequestId: Boolean = false
        ): Pair<FetchBatchAccumulator, FetchBatchAccumulator.BatchAcceptOutcome>? {
            if (rawPayload.isBlank() || isHandshakeDiscoveryPayload(rawPayload)) return null
            val now = clock()
            evictExpired(now)

            val envelope = parseFetchResponseEnvelope(rawPayload, source = fallbackSource)
            val payloadReqId = envelope.requestId?.takeIf { it.isNotBlank() }

            val targetAcc: FetchBatchAccumulator? = when {
                payloadReqId != null -> {
                    assemblies[payloadReqId] ?: if (autoCreateOnUnknownRequestId && envelope.nBatches > 1) {
                        assemblies.computeIfAbsent(payloadReqId) {
                            FetchBatchAccumulator(
                                requestId = payloadReqId,
                                source = fallbackSource,
                                createdAtMs = now
                            )
                        }
                    } else {
                        null
                    }
                }
                else -> {
                    // Legacy plugin reply omitting request_id: route only to the latest active request
                    latestRequestId.get()?.let { assemblies[it] }
                }
            }

            if (targetAcc == null) return null
            val outcome = targetAcc.acceptEnvelope(envelope)
            if (outcome.isComplete && autoCreateOnUnknownRequestId && payloadReqId != null) {
                assemblies.remove(payloadReqId, targetAcc)
            }
            return targetAcc to outcome
        }

        fun acceptBatch(
            requestId: String,
            batchId: Int,
            expectedBatches: Int,
            alerts: List<RoadAlert>,
            source: String = "SABRE",
            errorMessage: String? = null
        ): FetchBatchAccumulator.BatchAcceptOutcome {
            val now = clock()
            evictExpired(now)
            val acc = assemblies.computeIfAbsent(requestId) {
                FetchBatchAccumulator(
                    requestId = requestId,
                    source = source,
                    createdAtMs = now
                )
            }
            val envelope = SabreFetchResponseEnvelope(
                requestId = requestId,
                errorMessage = errorMessage,
                nBatches = expectedBatches.coerceAtLeast(1),
                batchId = batchId.coerceAtLeast(0),
                alerts = alerts,
                hasResponsePayload = true
            )
            return acc.acceptEnvelope(envelope)
        }

        fun removeRequest(requestId: String, expected: FetchBatchAccumulator? = null) {
            if (expected != null) {
                assemblies.remove(requestId, expected)
            } else {
                assemblies.remove(requestId)
            }
            latestRequestId.compareAndSet(requestId, null)
        }

        fun evictExpired(nowMs: Long = clock()): Int {
            var evicted = 0
            val iterator = assemblies.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val acc = entry.value
                if (!acc.isComplete() && (nowMs - acc.createdAtMs) > ttlMs) {
                    if (assemblies.remove(entry.key, acc)) {
                        evicted++
                        latestRequestId.compareAndSet(entry.key, null)
                    }
                }
            }
            return evicted
        }

        fun getSnapshot(requestId: String): FetchBatchAccumulator.BatchSnapshot? =
            assemblies[requestId]?.currentSnapshot()

        fun hasAssembly(requestId: String): Boolean = assemblies.containsKey(requestId)

        fun activeAssemblyCount(): Int = assemblies.size

        fun clear() {
            assemblies.clear()
            latestRequestId.set(null)
        }
    }

    companion object {
        private val KNOWN_PLUGIN_PACKAGES = listOf(
            "app.sabre.wzsabre",
            "app.sabre.sabreplus"
        )
        const val SABRE_PROTOCOL_VERSION = 1
        const val ACTION_FETCH_RESPONSE = "app.sabre.FETCH_RESPONSE"
        const val ACTION_VOTE = "app.sabre.VOTE"
        const val ACTION_SUBMIT_FEEDBACK = "app.sabre.FEEDBACK"
        const val ACTION_REPORT = "app.sabre.REPORT"
        const val ACTION_REPORT_ALERT = "app.sabre.REPORT_ALERT"
        const val ACTION_ALTERNATIVE_STARTUP = "sabre.app.ALTERNATIVE_STARTUP"
        const val DEFAULT_WZSABRE_ALT_STARTUP_ACTIVITY = "app.sabre.wzsabre.AltStartupActivity"

        internal const val HANDSHAKE_TIMEOUT_MS = 4_500L
        internal const val HANDSHAKE_DEBOUNCE_WINDOW_MS = 1_500L
        internal const val FETCH_TIMEOUT_MS = 20_000L
        internal const val BATCH_ASSEMBLY_TTL_MS = 30_000L
        internal const val IPC_FAILURE_COOLDOWN_MS = 60_000L
        internal const val MAX_TRACE_PAYLOAD_CHARS = 600
        internal const val MIN_FETCH_RADIUS_METERS = 16_093.44 // ~10.0 miles in meters

        internal data class HandshakeAttempt(
            val token: String,
            val pluginPkg: String,
            val deferred: CompletableDeferred<String?> = CompletableDeferred(),
            @Volatile var timeoutJob: Job? = null
        )

        internal data class ReceiverResolutionResult(
            val action: String,
            val targetComponent: ComponentName,
            val matchedExportedReceiver: Boolean,
            val matchedCount: Int,
            val statusSummary: String
        )

        private val handshakeDispatchLock = Any()
        private val activeHandshakeAttempts = ConcurrentHashMap<String, HandshakeAttempt>()
        private val lastHandshakeDispatchedAtMs = ConcurrentHashMap<String, Long>()
        internal var handshakeClockMs: () -> Long = { System.currentTimeMillis() }
        internal val fetchBatchAssembler = SabreBatchAssembler()
        internal val lateBatchAssembler = SabreBatchAssembler()
        private val cachedDiscoveryProfiles = ConcurrentHashMap<String, SabreDiscoveryProfile>()
        private val sessionHandshakeConfirmedPackages = ConcurrentHashMap.newKeySet<String>()

        internal fun activeHandshakeAttemptCountForTest(): Int = activeHandshakeAttempts.size

        internal suspend fun awaitCoalescedHandshakeReply(
            deferred: CompletableDeferred<String?>
        ): String? = try {
            deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        internal fun formatIntentFlags(flags: Int): String {
            val hex = String.format(java.util.Locale.US, "0x%08x", flags)
            val names = mutableListOf<String>()
            if ((flags and Intent.FLAG_INCLUDE_STOPPED_PACKAGES) != 0) names.add("INCLUDE_STOPPED_PACKAGES")
            if ((flags and Intent.FLAG_RECEIVER_FOREGROUND) != 0) names.add("RECEIVER_FOREGROUND")
            if ((flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0) names.add("ACTIVITY_NEW_TASK")
            return if (names.isEmpty()) hex else "$hex(${names.joinToString("|")})"
        }

        private val unifiedReceiverLock = Any()
        @Volatile
        private var unifiedReceiverAppContext: Context? = null
        @Volatile
        private var unifiedReceiverInstance: BroadcastReceiver? = null
        @Volatile
        private var unifiedReceiverActions: Set<String> = emptySet()
        @Volatile
        private var unifiedReceiverExportedFlagUsed: Boolean = false

        private val rawLogDedupLock = Any()
        private var lastRawLogFingerprint: String? = null
        private var lastRawLogAtMs: Long = 0L

        fun handshakeActionFor(pluginPkg: String): String = "$pluginPkg.HANDSHAKE"

        fun defaultRequestActionFor(pluginPkg: String): String = "$pluginPkg.REQUEST"

        fun getCachedDiscoveryProfile(pluginPkg: String): SabreDiscoveryProfile? =
            cachedDiscoveryProfiles[pluginPkg]

        fun isHandshakeCached(pluginPkg: String): Boolean =
            pluginPkg in sessionHandshakeConfirmedPackages && cachedDiscoveryProfiles[pluginPkg] != null

        fun checkInstalledSabrePlugin(context: Context): String? {
            val pm = context.packageManager
            var found: String? = null
            for (pkg in KNOWN_PLUGIN_PACKAGES) {
                val installed = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(pkg, 0)
                    }
                    true
                }.getOrDefault(false)
                if (installed) {
                    found = pkg
                    break
                }
            }
            if (found == null) {
                found = runCatching {
                    pm.queryBroadcastReceivers(Intent(handshakeActionFor("app.sabre.wzsabre")), 0)
                        .mapNotNull { it.activityInfo?.packageName }
                        .firstOrNull { it.startsWith("app.sabre.") }
                }.getOrNull()
            }
            RadarAppState.updateWzSabreInstalled(installed = found != null, pluginPackage = found)
            return found
        }

        internal fun invalidateCachedHandshake(pluginPkg: String? = null) {
            if (pluginPkg == null) {
                sessionHandshakeConfirmedPackages.clear()
            } else {
                sessionHandshakeConfirmedPackages.remove(pluginPkg)
            }
        }

        internal fun isUnifiedReceiverRegistered(): Boolean = unifiedReceiverInstance != null

        internal fun getUnifiedReceiverInstance(): BroadcastReceiver? = unifiedReceiverInstance

        internal fun getUnifiedReceiverActions(): Set<String> = unifiedReceiverActions

        internal fun wasUnifiedReceiverExported(): Boolean = unifiedReceiverExportedFlagUsed

        internal fun isHandshakeResponseAction(action: String?, hostPackageName: String): Boolean {
            if (action.isNullOrBlank()) return false
            return action == "${hostPackageName}${SabreBroadcastReceiver.SUFFIX_HANDSHAKE_RESPONSE}" ||
                action == SabreBroadcastReceiver.ACTION_HANDSHAKE_RESPONSE ||
                action == SabreBroadcastReceiver.ACTION_WZSABRE_HANDSHAKE_RESPONSE ||
                action.endsWith(".HANDSHAKE_RESPONSE")
        }

        /**
         * Formats the immediate pre-filter raw broadcast trace line containing all intent extra
         * keys and the raw `"data"` string extra (truncated to 600 chars) BEFORE any `request_id`
         * filtering or JSON deserialization.
         */
        internal fun formatRawBroadcastTrace(intent: Intent, hostPackageName: String): String {
            val action = intent.action.orEmpty()
            val extraKeys = runCatching {
                intent.extras?.keySet()?.sorted()?.joinToString(", ") ?: ""
            }.getOrDefault("")
            val rawDataExtra = runCatching { intent.getStringExtra("data") }.getOrNull()
            val dataPreview = when {
                rawDataExtra == null -> "<null>"
                rawDataExtra.isBlank() -> "<empty>"
                else -> formatRawPayloadPreview(rawDataExtra, MAX_TRACE_PAYLOAD_CHARS)
            }
            val label = if (isHandshakeResponseAction(action, hostPackageName)) {
                "RX: RAW HANDSHAKE BROADCAST"
            } else {
                "RX: RAW FETCH BROADCAST"
            }
            return "$label ($action) | keys=[$extraKeys] | data=$dataPreview"
        }

        /**
         * Logs the raw incoming broadcast immediately on `onReceive()` entry before any filtering
         * or JSON parsing, deduplicating identical dynamic+manifest double-deliveries within 250ms.
         */
        internal fun logRawIncomingBroadcast(intent: Intent, hostPackageName: String) {
            val action = intent.action.orEmpty()
            val rawData = runCatching { intent.getStringExtra("data") }.getOrNull().orEmpty()
            val extraKeys = runCatching {
                intent.extras?.keySet()?.sorted()?.joinToString(",") ?: ""
            }.getOrDefault("")
            val fingerprint = "$action|$extraKeys|${rawData.hashCode()}|${rawData.length}"
            val now = System.currentTimeMillis()
            val shouldLog = synchronized(rawLogDedupLock) {
                if (fingerprint == lastRawLogFingerprint && (now - lastRawLogAtMs) < 250L) {
                    false
                } else {
                    lastRawLogFingerprint = fingerprint
                    lastRawLogAtMs = now
                    true
                }
            }
            if (shouldLog) {
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.RX,
                    formatRawBroadcastTrace(intent, hostPackageName)
                )
            }
        }

        /**
         * Ensures a SINGLE persistent exported [BroadcastReceiver] is registered on the application
         * context for BOTH `<pkg>.SABRE_HANDSHAKE_RESPONSE` and `<pkg>.SABRE_FETCH_RESPONSE`
         * (plus legacy SABRE reply actions). Explicitly uses `Context.RECEIVER_EXPORTED` on API 33+
         * and is NEVER unregistered on FETCH or HANDSHAKE timeouts.
         */
        internal fun ensureUnifiedReceiverRegistered(
            context: Context,
            extraPluginPkg: String? = null
        ): BroadcastReceiver {
            val appCtx = context.applicationContext ?: context
            val hostPkg = appCtx.packageName
            val requiredActions = linkedSetOf(
                "$hostPkg${SabreBroadcastReceiver.SUFFIX_HANDSHAKE_RESPONSE}",
                "$hostPkg${SabreBroadcastReceiver.SUFFIX_FETCH_RESPONSE}",
                "$hostPkg${SabreBroadcastReceiver.SUFFIX_GENERIC_RESPONSE}",
                SabreBroadcastReceiver.ACTION_HANDSHAKE_RESPONSE,
                SabreBroadcastReceiver.ACTION_WZSABRE_HANDSHAKE_RESPONSE,
                ACTION_FETCH_RESPONSE,
                SabreBroadcastReceiver.ACTION_WZSABRE_FETCH_RESPONSE,
                SabreBroadcastReceiver.ACTION_ALERT_RESPONSE,
                SabreBroadcastReceiver.ACTION_ALERTS_RESPONSE,
                SabreBroadcastReceiver.ACTION_RESPONSE,
                SabreBroadcastReceiver.ACTION_DATA,
                SabreBroadcastReceiver.ACTION_ALERTS,
                SabreBroadcastReceiver.ACTION_ALERTS_UPDATED,
                SabreBroadcastReceiver.ACTION_WZSABRE_RESPONSE,
                SabreBroadcastReceiver.ACTION_WZSABRE_ALERTS
            ).apply {
                if (!extraPluginPkg.isNullOrBlank()) {
                    add("$extraPluginPkg.HANDSHAKE_RESPONSE")
                    add("$extraPluginPkg.FETCH_RESPONSE")
                }
            }

            synchronized(unifiedReceiverLock) {
                val existing = unifiedReceiverInstance
                if (existing != null &&
                    unifiedReceiverAppContext === appCtx &&
                    unifiedReceiverActions.containsAll(requiredActions)
                ) {
                    return existing
                }

                // Tear down prior registration only if switching application context (e.g. test reset)
                // or expanding filter actions for a newly discovered third-party plugin package.
                if (existing != null) {
                    runCatching { unifiedReceiverAppContext?.unregisterReceiver(existing) }
                }

                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: Intent?) {
                        if (intent == null) return
                        val effectiveCtx = ctx?.applicationContext ?: appCtx
                        // STEP 1: Raw RX diagnostics logging BEFORE any filtering, verification,
                        // request_id matching, or JSON deserialization.
                        logRawIncomingBroadcast(intent, effectiveCtx.packageName)

                        val sentPkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            runCatching { sentFromPackage }.getOrNull()
                        } else null
                        val sentUidVal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            runCatching { sentFromUid }.getOrDefault(-1)
                        } else -1

                        val verification = SabreBroadcastReceiver.verifyIncomingBroadcast(
                            effectiveCtx,
                            intent,
                            sentPkg,
                            sentUidVal
                        )
                        if (verification is SabreBroadcastReceiver.SenderVerificationResult.Denied) {
                            RadarAppState.appendSabreIpcTrace(
                                RadarAppState.SabreIpcDirection.WARN,
                                "Rejected RX (${intent.action.orEmpty()}): ${verification.reason}"
                            )
                            return
                        }
                        val verifiedSource =
                            (verification as SabreBroadcastReceiver.SenderVerificationResult.Allowed).verifiedSourcePackage
                        val action = intent.action.orEmpty()

                        if (isHandshakeResponseAction(action, effectiveCtx.packageName)) {
                            val payload = SabreBroadcastReceiver.extractPayloadJson(intent) ?: "{}"
                            notifyExternalHandshakeAck(payload, verifiedSource)
                            return
                        }

                        val payload = SabreBroadcastReceiver.extractPayloadJson(intent)
                        if (payload.isNullOrBlank()) {
                            RadarAppState.appendSabreIpcTrace(
                                RadarAppState.SabreIpcDirection.WARN,
                                "RX FETCH broadcast ($action) contained no JSON payload"
                            )
                            return
                        }

                        if (isHandshakeDiscoveryPayload(payload)) {
                            notifyExternalHandshakeAck(payload, verifiedSource)
                            return
                        }

                        val handledByActiveFetch = notifyExternalFetchPayload(payload, verifiedSource)
                        if (!handledByActiveFetch) {
                            SabreBroadcastReceiver.publishLateFetchPayload(
                                context = effectiveCtx,
                                verifiedSource = verifiedSource,
                                rawPayload = payload
                            )
                        }
                    }
                }

                val filter = IntentFilter().apply {
                    requiredActions.forEach { addAction(it) }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    ContextCompat.registerReceiver(
                        appCtx,
                        receiver,
                        filter,
                        ContextCompat.RECEIVER_EXPORTED
                    )
                }

                unifiedReceiverAppContext = appCtx
                unifiedReceiverInstance = receiver
                unifiedReceiverActions = requiredActions.toSet()
                unifiedReceiverExportedFlagUsed = true
                return receiver
            }
        }

        internal fun clearDiscoveryCacheForTest() {
            cachedDiscoveryProfiles.clear()
            sessionHandshakeConfirmedPackages.clear()
            fetchBatchAssembler.clear()
            lateBatchAssembler.clear()
            synchronized(handshakeDispatchLock) {
                activeHandshakeAttempts.values.forEach { attempt ->
                    attempt.timeoutJob?.cancel()
                    attempt.deferred.cancel()
                }
                activeHandshakeAttempts.clear()
                lastHandshakeDispatchedAtMs.clear()
                handshakeClockMs = { System.currentTimeMillis() }
            }
            synchronized(unifiedReceiverLock) {
                unifiedReceiverInstance?.let { rx ->
                    runCatching { unifiedReceiverAppContext?.unregisterReceiver(rx) }
                }
                unifiedReceiverInstance = null
                unifiedReceiverAppContext = null
                unifiedReceiverActions = emptySet()
                unifiedReceiverExportedFlagUsed = false
            }
            synchronized(rawLogDedupLock) {
                lastRawLogFingerprint = null
                lastRawLogAtMs = 0L
            }
        }

        /**
         * Validates that a GPS coordinate pair is finite, in-range, and NOT Null Island (0.0, 0.0).
         */
        fun isValidGpsCoordinates(lat: Double, lng: Double): Boolean {
            if (!lat.isFinite() || !lng.isFinite()) return false
            if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return false
            if (abs(lat) < 1e-5 && abs(lng) < 1e-5) return false
            return true
        }

        /**
         * Formats a raw JSON payload for single-entry IPC trace display, truncating oversized
         * responses cleanly to [maxChars] characters (default 600).
         */
        fun formatRawPayloadPreview(raw: String, maxChars: Int = MAX_TRACE_PAYLOAD_CHARS): String {
            val normalized = raw.replace('\n', ' ').replace('\r', ' ').trim()
            return if (normalized.length <= maxChars) {
                normalized
            } else {
                "${normalized.take(maxChars)}... [truncated, ${normalized.length} chars]"
            }
        }

        /**
         * Computes the SABRE v1.2 search radius in floating-point meters scaled from Lookahead Miles
         * with a guaranteed minimum floor of 16093.44 meters (~10.0 miles).
         */
        fun computeFetchRadiusMeters(lookaheadMiles: Double): Double {
            val safeMiles = if (lookaheadMiles.isFinite() && lookaheadMiles > 0.0) lookaheadMiles else 5.0
            val rawMeters = ((safeMiles.coerceAtLeast(1.0) + 1.0) * 1609.344)
                .coerceIn(MIN_FETCH_RADIUS_METERS, 50_000.0)
            return (rawMeters * 100.0).roundToLong() / 100.0
        }

        private val ALERT_ARRAY_KEYS = listOf(
            "alerts",
            "items",
            "radar_alerts",
            "waze_alerts",
            "results",
            "reports",
            "events",
            "hazards",
            "points",
            "features",
            "records"
        )

        private val WRAPPER_OBJECT_KEYS = listOf(
            "response",
            "data",
            "payload",
            "result",
            "body"
        )

        /**
         * Returns true when [rootObj] contains a SABRE v1.2 fetch response envelope (`response`,
         * `n_batches`, `batch_id`, `error_message`), an alert collection, or a single inline alert.
         */
        internal fun hasAlertCollection(rootObj: JSONObject): Boolean {
            if (rootObj.has("response") && !rootObj.isNull("response")) return true
            if (rootObj.has("n_batches") || rootObj.has("batch_id")) return true
            for (key in ALERT_ARRAY_KEYS) {
                if (rootObj.optJSONArray(key) != null) return true
            }
            for (wrapKey in WRAPPER_OBJECT_KEYS) {
                if (rootObj.optJSONArray(wrapKey) != null) return true
                val nestedObj = rootObj.optJSONObject(wrapKey)
                if (nestedObj != null && hasAlertCollection(nestedObj)) return true
                val nestedStr = rootObj.optCleanString(wrapKey)
                if (nestedStr.startsWith("[")) return true
                if (nestedStr.startsWith("{")) {
                    val parsedNested = runCatching { JSONObject(nestedStr) }.getOrNull()
                    if (parsedNested != null && hasAlertCollection(parsedNested)) return true
                }
            }
            val hasCoords = extractCoordinates(rootObj) != null
            val hasType = rootObj.optCleanString("type").isNotEmpty() ||
                rootObj.optCleanString("alert_type").isNotEmpty()
            return hasCoords && hasType
        }

        /**
         * Returns true if [rawJson] looks like a SABRE v1.2 discovery/handshake response rather than
         * a FETCH alert payload, preventing late handshake echoes from resolving an active FETCH wait.
         */
        internal fun isHandshakeDiscoveryPayload(rawJson: String): Boolean {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{")) return false
            val rootObj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
            if (hasAlertCollection(rootObj)) return false
            if (rootObj.has("error_message") && !rootObj.isNull("error_message")) return false
            if (rootObj.has("error") && !rootObj.isNull("error")) return false
            val candidate = rootObj.optJSONObject("data") ?: rootObj
            return candidate.has("request_action") ||
                candidate.has("fetch_action") ||
                candidate.has("supported_sources") ||
                (candidate.has("protocol_version") && !candidate.has("alerts") && !candidate.has("response"))
        }

        internal fun matchesExpectedRequestId(rawJson: String, expectedRequestId: String?): Boolean {
            if (expectedRequestId.isNullOrBlank()) return true
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{")) return true
            val rootObj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return true
            val replyReqId = rootObj.optCleanString("request_id")
                .ifEmpty { rootObj.optJSONObject("data")?.optCleanString("request_id").orEmpty() }
            if (replyReqId.isEmpty()) return true
            return replyReqId == expectedRequestId
        }

        fun extractErrorMessage(rawJson: String?): String? {
            if (rawJson.isNullOrBlank()) return null
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{")) {
                return if (trimmed.contains("required", ignoreCase = true) ||
                    trimmed.contains("error", ignoreCase = true) ||
                    trimmed.contains("exception", ignoreCase = true)
                ) {
                    trimmed.take(MAX_TRACE_PAYLOAD_CHARS)
                } else {
                    null
                }
            }
            val rootObj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
            val direct = rootObj.optFirstCleanString(
                "error_message",
                "error",
                "error_detail",
                "deserialization_error",
                "toast",
                "toast_message"
            )
            if (direct.isNotEmpty()) return direct
            val nested = rootObj.optJSONObject("data")?.optFirstCleanString(
                "error_message",
                "error",
                "error_detail",
                "deserialization_error",
                "toast",
                "toast_message"
            )?.ifEmpty { null }
            if (nested != null) return nested
            if (!hasAlertCollection(rootObj)) {
                val fallbackMsg = rootObj.optFirstCleanString("message", "reason")
                if (fallbackMsg.contains("error", ignoreCase = true) ||
                    fallbackMsg.contains("required", ignoreCase = true) ||
                    fallbackMsg.contains("missing", ignoreCase = true) ||
                    fallbackMsg.contains("failed", ignoreCase = true)
                ) {
                    return fallbackMsg
                }
            }
            return null
        }

        fun notifyExternalHandshakeAck(payload: String?, sourcePackage: String? = null) {
            val safePayload = payload ?: "{}"
            val errorMsg = extractErrorMessage(safePayload)
            if (!sourcePackage.isNullOrBlank()) {
                RadarAppState.updateWzSabreInstalled(installed = true, pluginPackage = sourcePackage)
                if (errorMsg == null) {
                    sessionHandshakeConfirmedPackages.add(sourcePackage)
                }
                parseDiscoveryResponse(sourcePackage, safePayload)?.let { profile ->
                    cachedDiscoveryProfiles[sourcePackage] = profile
                    RadarAppState.updateSabreIpcDiagnostics {
                        it.copy(
                            pluginPackage = sourcePackage,
                            pluginName = profile.pluginName ?: it.pluginName,
                            pluginVersion = profile.pluginVersion ?: it.pluginVersion,
                            advertisedRequestAction = profile.requestAction ?: it.advertisedRequestAction,
                            supportedSourcesSummary = profile.formattedSourcesSummary() ?: it.supportedSourcesSummary,
                            handshakeConfirmed = errorMsg == null || isHandshakeCached(sourcePackage),
                            lastErrorMessage = errorMsg,
                            lastResponseAtMs = System.currentTimeMillis()
                        )
                    }
                }
            }
            // Cancel every matching in-flight handshake timeout timer immediately and deliver the ACK.
            val iterator = activeHandshakeAttempts.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val attempt = entry.value
                val matchesPkg = sourcePackage.isNullOrBlank() || attempt.pluginPkg == sourcePackage
                if (matchesPkg && activeHandshakeAttempts.remove(entry.key, attempt)) {
                    attempt.timeoutJob?.cancel()
                    attempt.timeoutJob = null
                    if (!attempt.deferred.isCompleted) {
                        attempt.deferred.complete(safePayload)
                    }
                }
            }
        }

        /**
         * Routes a raw fetch reply JSON string to the [SabreBatchAssembler] keyed strictly by
         * `request_id`. Returns true if an active fetch wait accepted (or deduplicated) this payload.
         */
        fun notifyExternalFetchPayload(payload: String, pluginPkg: String? = null): Boolean {
            if (payload.isBlank()) return false
            val result = fetchBatchAssembler.acceptPayload(
                rawPayload = payload,
                fallbackSource = pluginPkg?.let { "SABRE Plugin ($it)" } ?: "SABRE",
                autoCreateOnUnknownRequestId = false
            ) ?: return false
            val (acc, outcome) = result
            if (outcome.accepted && !outcome.isDuplicateBatch && outcome.envelope != null) {
                logReceivedFetchBatch(
                    pluginPkg = pluginPkg ?: acc.source,
                    rawPayload = payload,
                    outcome = outcome
                )
            }
            return outcome.accepted
        }

        private fun logReceivedFetchBatch(
            pluginPkg: String,
            rawPayload: String,
            outcome: FetchBatchAccumulator.BatchAcceptOutcome
        ) {
            val env = outcome.envelope ?: return
            val rawPreview = formatRawPayloadPreview(rawPayload, MAX_TRACE_PAYLOAD_CHARS)
            val batchTag = if (outcome.expectedBatches > 1) {
                " [batch ${env.batchId + 1}/${outcome.expectedBatches}]"
            } else {
                ""
            }
            if (!env.errorMessage.isNullOrBlank()) {
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.WARN,
                    "FETCH ERROR$batchTag from $pluginPkg | error_message=${env.errorMessage} | data=$rawPreview"
                )
            } else {
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.RX,
                    "FETCH OK$batchTag: ${env.alerts.size} alert(s) from $pluginPkg | data=$rawPreview"
                )
            }
        }

        /**
         * Parses a SABRE v1.2 FETCH response envelope inspecting `"error_message"`, `"n_batches"`,
         * `"batch_id"`, and `"response"` (supporting arrays, nested objects, or stringified JSON).
         */
        fun parseFetchResponseEnvelope(
            rawJson: String,
            source: String = "SABRE"
        ): SabreFetchResponseEnvelope {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return SabreFetchResponseEnvelope()
            if (trimmed.startsWith("[")) {
                val parsed = parseSabreJson(trimmed, source = source)
                return SabreFetchResponseEnvelope(
                    alerts = parsed,
                    hasResponsePayload = true
                )
            }
            val rootObj = runCatching { JSONObject(trimmed) }.getOrNull()
                ?: return SabreFetchResponseEnvelope(
                    errorMessage = extractErrorMessage(trimmed)
                )

            val requestId = rootObj.optCleanString("request_id").ifEmpty { null }
            val errorMessage = extractErrorMessage(trimmed)
            val nBatches = (rootObj.optFlexibleInt("n_batches", "total_batches", "batch_count") ?: 1)
                .coerceAtLeast(1)
            val batchId = (rootObj.optFlexibleInt("batch_id", "batch_index", "batch") ?: 0)
                .coerceAtLeast(0)

            val hasResponse = rootObj.has("response") && !rootObj.isNull("response")
            val alerts: List<RoadAlert> = if (hasResponse) {
                when (val respVal = rootObj.opt("response")) {
                    is JSONArray -> parseAlertArray(respVal, source = source)
                    is JSONObject -> {
                        val arr = extractAlertArray(respVal)
                        if (arr != null) parseAlertArray(arr, source = source) else emptyList()
                    }
                    is String -> parseSabreJson(respVal, source = source)
                    else -> emptyList()
                }
            } else {
                parseSabreJson(trimmed, source = source)
            }

            return SabreFetchResponseEnvelope(
                requestId = requestId,
                errorMessage = errorMessage,
                nBatches = nBatches,
                batchId = batchId,
                alerts = alerts,
                hasResponsePayload = hasResponse || hasAlertCollection(rootObj)
            )
        }

        private fun JSONObject.optCleanString(key: String): String {
            if (!has(key) || isNull(key)) return ""
            val raw = opt(key) ?: return ""
            if (raw === JSONObject.NULL) return ""
            val text = raw.toString().trim()
            return if (text.equals("null", ignoreCase = true)) "" else text
        }

        private fun JSONObject.optFirstCleanString(vararg keys: String): String {
            for (key in keys) {
                val value = optCleanString(key)
                if (value.isNotEmpty()) return value
            }
            return ""
        }

        private fun JSONObject.optFiniteDouble(vararg keys: String): Double? {
            for (key in keys) {
                if (!has(key) || isNull(key)) continue
                val raw = opt(key)
                val parsed = when (raw) {
                    is Number -> raw.toDouble()
                    is String -> raw.trim().toDoubleOrNull()
                    else -> null
                }
                if (parsed != null && parsed.isFinite()) return parsed
            }
            return null
        }

        private fun JSONObject.optFlexibleInt(vararg keys: String): Int? {
            for (key in keys) {
                if (!has(key) || isNull(key)) continue
                val raw = opt(key)
                val parsed = when (raw) {
                    is Number -> raw.toInt()
                    is String -> raw.trim().toIntOrNull() ?: raw.trim().toDoubleOrNull()?.toInt()
                    else -> null
                }
                if (parsed != null) return parsed
            }
            return null
        }

        private fun JSONObject.optFlexibleLong(vararg keys: String): Long? {
            for (key in keys) {
                if (!has(key) || isNull(key)) continue
                val raw = opt(key)
                val parsed = when (raw) {
                    is Number -> raw.toLong()
                    is String -> raw.trim().toLongOrNull() ?: raw.trim().toDoubleOrNull()?.toLong()
                    else -> null
                }
                if (parsed != null) return parsed
            }
            return null
        }

        private fun extractCoordinates(item: JSONObject): Pair<Double, Double>? {
            val nestedLocKeys = listOf("location", "position", "point", "coord", "coords", "geo")
            for (locKey in nestedLocKeys) {
                val locObj = item.optJSONObject(locKey) ?: continue
                val lat = locObj.optFiniteDouble("y", "lat", "latitude")
                val lng = locObj.optFiniteDouble("x", "lng", "lon", "longitude")
                if (lat != null && lng != null) return lat to lng
            }

            val geoCoords = item.optJSONObject("geometry")?.optJSONArray("coordinates")
                ?: item.optJSONArray("coordinates")
            if (geoCoords != null && geoCoords.length() >= 2) {
                val first = (geoCoords.opt(0) as? Number)?.toDouble()
                    ?: geoCoords.optString(0).toDoubleOrNull()
                val second = (geoCoords.opt(1) as? Number)?.toDouble()
                    ?: geoCoords.optString(1).toDoubleOrNull()
                if (first != null && second != null && first.isFinite() && second.isFinite()) {
                    if (second in -90.0..90.0 && first in -180.0..180.0) {
                        return second to first
                    }
                }
            }

            val props = item.optJSONObject("properties")
            val lat = item.optFiniteDouble("latitude", "lat", "y")
                ?: props?.optFiniteDouble("latitude", "lat", "y")
            val lng = item.optFiniteDouble("longitude", "lng", "lon", "x")
                ?: props?.optFiniteDouble("longitude", "lng", "lon", "x")
            if (lat != null && lng != null) return lat to lng

            return null
        }

        private fun extractAlertArray(rootObj: JSONObject, depth: Int = 0): JSONArray? {
            if (depth > 3) return null
            for (key in ALERT_ARRAY_KEYS) {
                rootObj.optJSONArray(key)?.let { return it }
            }
            for (wrapKey in WRAPPER_OBJECT_KEYS) {
                rootObj.optJSONArray(wrapKey)?.let { return it }
                rootObj.optJSONObject(wrapKey)?.let { nestedObj ->
                    extractAlertArray(nestedObj, depth + 1)?.let { return it }
                }
                val nestedStr = rootObj.optCleanString(wrapKey)
                if (nestedStr.startsWith("[")) {
                    runCatching { JSONArray(nestedStr) }.getOrNull()?.let { return it }
                } else if (nestedStr.startsWith("{")) {
                    val parsedNested = runCatching { JSONObject(nestedStr) }.getOrNull()
                    if (parsedNested != null) {
                        extractAlertArray(parsedNested, depth + 1)?.let { return it }
                    }
                }
            }
            if (extractCoordinates(rootObj) != null &&
                (rootObj.optCleanString("type").isNotEmpty() || rootObj.optCleanString("alert_type").isNotEmpty())
            ) {
                return JSONArray().put(rootObj)
            }
            return null
        }

        /**
         * Parses a SABRE v1.2 Discovery / Handshake JSON response advertising plugin identity,
         * `request_action`, `report_action`, confirmation/denial actions, `supported_sources`,
         * and optional `error_message`.
         */
        fun parseDiscoveryResponse(pluginPkg: String, rawJson: String): SabreDiscoveryProfile? {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{")) return null
            val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
            val obj = root.optJSONObject("data") ?: root

            val pluginId = obj.optFirstCleanString("id", "plugin_id").ifBlank { null }
            val pluginName = obj.optFirstCleanString("name", "plugin_name").ifBlank { null }
            val pluginVersion = obj.optFirstCleanString("version", "plugin_version").ifBlank { null }
            val requestAction = obj.optFirstCleanString(
                "request_action",
                "fetch_action",
                "action_fetch_request"
            ).ifBlank { null }
            val reportAction = obj.optFirstCleanString(
                "report_action",
                "action_submit_report"
            ).ifBlank { null }
            val confirmAction = obj.optFirstCleanString(
                "confirm_action",
                "vote_action"
            ).ifBlank { null }
            val denyAction = obj.optFirstCleanString(
                "deny_action",
                "dismiss_action"
            ).ifBlank { null }
            val alternativeStartupActivity = obj.optFirstCleanString(
                "alternative_startup_activity",
                "alt_startup_activity"
            ).ifBlank { null }
            val errorMessage = root.optFirstCleanString("error_message", "error")
                .ifBlank { obj.optFirstCleanString("error_message", "error") }
                .ifBlank { null }

            val sources = mutableListOf<SabreSourceInfo>()
            val sourcesArr = obj.optJSONArray("supported_sources") ?: obj.optJSONArray("sources")
            if (sourcesArr != null) {
                for (i in 0 until sourcesArr.length()) {
                    val elem = sourcesArr.opt(i)
                    when (elem) {
                        is JSONObject -> {
                            val id = elem.optFirstCleanString("id", "source_id", "name")
                            val name = elem.optCleanString("name").ifBlank { id }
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
                alternativeStartupActivity = alternativeStartupActivity,
                supportedSources = sources,
                errorMessage = errorMessage
            )
        }

        /**
         * Tolerant SABRE v1.2 alert JSON parser:
         * - Ignores unknown fields and safely handles null/missing optional fields.
         * - Supports top-level arrays, SABRE v1.2 `"response"` envelopes, wrapped containers
         *   (`alerts`, `data`, `results`, `features`, stringified JSON), and flat/nested/GeoJSON coords.
         * - Retains all alert types (mapping unrecognized types to [SabreAlertType.OTHER]).
         */
        fun parseSabreJson(rawJson: String, source: String = "SABRE"): List<RoadAlert> {
            if (rawJson.length > SabreBroadcastReceiver.MAX_PAYLOAD_CHARS) return emptyList()
            var trimmed = rawJson.trim()
            if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2) {
                val unwrapped = runCatching {
                    JSONObject("{\"v\":$trimmed}").optString("v", "").trim()
                }.getOrNull()
                if (!unwrapped.isNullOrBlank() && (unwrapped.startsWith("{") || unwrapped.startsWith("["))) {
                    trimmed = unwrapped
                }
            }
            val array: JSONArray = when {
                trimmed.startsWith("[") -> runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
                trimmed.startsWith("{") -> {
                    val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList()
                    extractAlertArray(obj) ?: JSONArray()
                }
                else -> return emptyList()
            }
            return parseAlertArray(array, source = source)
        }

        private fun parseAlertArray(array: JSONArray, source: String): List<RoadAlert> {
            val alerts = mutableListOf<RoadAlert>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val coords = extractCoordinates(item) ?: continue
                val (lat, lng) = coords
                if (!isValidGpsCoordinates(lat, lng)) continue

                val attr = item.optJSONObject("properties") ?: item

                val rawType = attr.optFirstCleanString("type", "alert_type", "alertType", "category", "kind")
                    .ifEmpty { item.optFirstCleanString("type", "alert_type", "alertType", "category", "kind") }
                    .uppercase()
                val subType = attr.optFirstCleanString("subtype", "sub_type", "subType")
                    .ifEmpty { item.optFirstCleanString("subtype", "sub_type", "subType") }
                    .uppercase()
                val alertType = mapAlertTypeStatic(rawType, subType)

                val id = attr.optFirstCleanString("alert_id", "uuid", "id", "uid", "event_id")
                    .ifEmpty { item.optFirstCleanString("alert_id", "uuid", "id", "uid", "event_id") }
                    .ifEmpty { "${alertType.name}_${lat}_${lng}" }

                val street = attr.optFirstCleanString("street", "roadName", "road_name", "road", "highway", "address")
                    .ifEmpty { item.optFirstCleanString("street", "roadName", "road_name", "road", "highway", "address") }

                val rawDesc = attr.optFirstCleanString(
                    "reportDescription",
                    "report_description",
                    "description",
                    "comment",
                    "message",
                    "title",
                    "details"
                ).ifEmpty {
                    item.optFirstCleanString("reportDescription", "description", "comment", "message")
                }.ifEmpty {
                    subType.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
                }.ifEmpty {
                    if (rawType.contains('_')) {
                        rawType.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
                    } else {
                        alertType.label
                    }
                }
                val rawSubtypeToken = subType.ifEmpty { rawType }
                val normalizedSubtypeLabel = com.example.state.WazeAlertFilterConfig
                    .normalizeWazeSubtypeDisplay(rawSubtypeToken)
                val desc = com.example.state.WazeAlertFilterConfig
                    .normalizeWazeSubtypeDisplay(rawDesc)
                    .ifBlank { normalizedSubtypeLabel.ifBlank { alertType.label } }
                val cleanLabel = when {
                    alertType == SabreAlertType.HAZARD &&
                        normalizedSubtypeLabel.isNotBlank() &&
                        !normalizedSubtypeLabel.equals(rawSubtypeToken, ignoreCase = true) ->
                        normalizedSubtypeLabel
                    else -> alertType.label
                }

                val thumbs = (
                    attr.optFlexibleInt(
                        "n_confirmations",
                        "confirmations",
                        "nThumbsUp",
                        "thumbs_up",
                        "thumbsUp",
                        "confidence",
                        "reliability",
                        "rating",
                        "upvotes"
                    ) ?: item.optFlexibleInt(
                        "n_confirmations",
                        "nThumbsUp",
                        "thumbs_up",
                        "confidence",
                        "reliability"
                    ) ?: 1
                ).coerceAtLeast(0)

                val defaultNowSec = System.currentTimeMillis() / 1000L
                val rawTimestamp = attr.optFlexibleLong(
                    "report_ts",
                    "reportTs",
                    "reported_at",
                    "reportedAt",
                    "pubMillis",
                    "timestamp",
                    "created_at",
                    "createdAt",
                    "time"
                ) ?: item.optFlexibleLong(
                    "report_ts",
                    "pubMillis",
                    "timestamp",
                    "time"
                ) ?: defaultNowSec
                val timestampSec = if (rawTimestamp > 10_000_000_000L) rawTimestamp / 1000L else rawTimestamp

                val rawBearing = attr.optFiniteDouble(
                    "magvar",
                    "direction",
                    "heading",
                    "bearing",
                    "course"
                ) ?: item.optFiniteDouble(
                    "magvar",
                    "direction",
                    "heading",
                    "bearing",
                    "course"
                )
                val normalizedBearing = rawBearing
                    ?.takeIf { it.isFinite() && it >= 0.0 && it <= 360.0 }
                    ?.let { ((it % 360.0) + 360.0) % 360.0 }

                alerts.add(
                    RoadAlert(
                        id = id,
                        type = alertType,
                        label = cleanLabel,
                        description = desc,
                        lat = lat,
                        lng = lng,
                        timestampSec = timestampSec,
                        confidenceThumbs = thumbs,
                        roadName = street,
                        source = source,
                        bearingDeg = normalizedBearing,
                        rawSubtype = rawSubtypeToken
                    )
                )
            }
            return alerts
        }

        private fun mapAlertTypeStatic(type: String, subType: String): SabreAlertType {
            return when {
                type.contains("SPEED_TRAP") || subType.contains("SPEED_TRAP") -> SabreAlertType.SPEED_TRAP
                type.contains("POLICE") || subType.contains("POLICE") ||
                    type.contains("COP") || type.contains("RADAR") ||
                    type.contains("ENFORCEMENT") -> SabreAlertType.POLICE
                type.contains("CAMERA") || subType.contains("CAMERA") ||
                    type.contains("RED_LIGHT") || subType.contains("RED_LIGHT") ||
                    type.contains("SPEED_CAM") -> SabreAlertType.CAMERA
                type.contains("ACCIDENT") || subType.contains("ACCIDENT") ||
                    type.contains("CRASH") || subType.contains("CRASH") -> SabreAlertType.ACCIDENT
                type.contains("CONSTRUCTION") || subType.contains("CONSTRUCTION") ||
                    type.contains("ROAD_CLOSED") || subType.contains("ROAD_CLOSED") ||
                    type.contains("ROADWORK") -> SabreAlertType.CONSTRUCTION
                type.contains("WEATHER") || subType.contains("WEATHER") ||
                    subType.contains("FOG") || subType.contains("ICE") ||
                    subType.contains("FLOOD") || subType.contains("HAIL") -> SabreAlertType.WEATHER
                type.contains("HAZARD") || type.contains("JAM") || type.contains("TRAFFIC") ||
                    subType.contains("HAZARD") || subType.contains("POTHOLE") ||
                    subType.contains("OBJECT") || subType.contains("DEBRIS") ||
                    subType.contains("STOPPED") || subType.contains("ANIMAL") -> SabreAlertType.HAZARD
                else -> SabreAlertType.OTHER
            }
        }
    }

    @Volatile
    private var cachedPluginPackage: String? = null
    @Volatile
    private var lastPluginScanMs: Long = 0L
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
                pm.queryBroadcastReceivers(Intent(handshakeActionFor("app.sabre.wzsabre")), 0)
                    .mapNotNull { it.activityInfo?.packageName }
                    .firstOrNull { it.startsWith("app.sabre.") }
            }.getOrNull()
            found = dynamicPkg
        }
        cachedPluginPackage = found
        lastPluginScanMs = now
        RadarAppState.updateWzSabreInstalled(installed = found != null, pluginPackage = found)
        return found
    }

    /**
     * Inspects the installed plugin's manifest (`GET_RECEIVERS`) to enumerate all exported
     * BroadcastReceiver classes declared by WZSabre v2.3 / SABRE Plus.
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
            handshakeActionFor(pluginPkg),
            defaultRequestActionFor(pluginPkg)
        )
        for (action in probeActions) {
            runCatching {
                pm.queryBroadcastReceivers(Intent(action).setPackage(pluginPkg), 0)
                    .mapNotNull { it.activityInfo }
                    .filter { it.packageName == pluginPkg }
                    .forEach { info -> found.add(ComponentName(info.packageName, info.name)) }
            }
        }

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
        preferredAction: String = handshakeActionFor(pluginPkg)
    ): ComponentName {
        val pm = context.packageManager
        val actionsToProbe = listOf(
            preferredAction,
            handshakeActionFor(pluginPkg),
            defaultRequestActionFor(pluginPkg)
        ).distinct()
        for (probeAction in actionsToProbe) {
            val discovered = runCatching {
                val probe = Intent(probeAction).setPackage(pluginPkg)
                pm.queryBroadcastReceivers(probe, 0)
                    .mapNotNull { it.activityInfo }
                    .filter { it.packageName == pluginPkg && it.enabled && it.exported }
                    .sortedWith(
                        compareByDescending<android.content.pm.ActivityInfo> {
                            it.name.endsWith("MainBroadcastReceiver")
                        }.thenByDescending { it.name.contains("Sabre", ignoreCase = true) }
                    )
                    .firstOrNull()
                    ?.let { info -> ComponentName(info.packageName, info.name) }
            }.getOrNull()
            if (discovered != null) return discovered
        }

        val manifestExported = discoverExportedReceivers(pluginPkg).firstOrNull()
        return manifestExported ?: ComponentName(pluginPkg, "$pluginPkg.MainBroadcastReceiver")
    }

    /**
     * Explicitly probes `PackageManager.queryBroadcastReceivers` for an exported receiver matching
     * [action] inside [pluginPkg] so Diagnostics can show whether the target receiver resolved
     * natively for `request_action` or fell back to the default `MainBroadcastReceiver`.
     */
    internal fun inspectReceiverResolution(
        pluginPkg: String,
        action: String
    ): ReceiverResolutionResult {
        val pm = context.packageManager
        val matched = runCatching {
            val probe = Intent(action).setPackage(pluginPkg)
            pm.queryBroadcastReceivers(probe, 0)
                .mapNotNull { it.activityInfo }
                .filter { it.packageName == pluginPkg && it.enabled && it.exported }
                .sortedWith(
                    compareByDescending<android.content.pm.ActivityInfo> {
                        it.name.endsWith("MainBroadcastReceiver")
                    }.thenByDescending { it.name.contains("Sabre", ignoreCase = true) }
                )
        }.getOrDefault(emptyList())

        val directMatch = matched.firstOrNull()?.let { ComponentName(it.packageName, it.name) }
        if (directMatch != null) {
            return ReceiverResolutionResult(
                action = action,
                targetComponent = directMatch,
                matchedExportedReceiver = true,
                matchedCount = matched.size,
                statusSummary = "RESOLVED exported ${directMatch.flattenToShortString()} for $action (${matched.size} match)"
            )
        }

        val fallbackComponent = resolvePluginReceiverComponent(pluginPkg, action)
        return ReceiverResolutionResult(
            action = action,
            targetComponent = fallbackComponent,
            matchedExportedReceiver = false,
            matchedCount = 0,
            statusSummary = "NO exported receiver matched $action via queryBroadcastReceivers (fallback ${fallbackComponent.flattenToShortString()})"
        )
    }

    /**
     * Launches or wakes the installed SABRE plugin (e.g., `app.sabre.wzsabre`) using SABRE v1.1+
     * Alternative Startup (`app.sabre.wzsabre.AltStartupActivity`) with `FLAG_ACTIVITY_NEW_TASK`,
     * `callback_app`, and `callback_component` extras. Falls back to the plugin's launcher Activity
     * only if the alternative startup Activity cannot be started on this device.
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
            try {
                launchContext.startActivity(startupIntent)
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.TX,
                    "Launched $pluginPkg via AltStartup (${startupIntent.component?.flattenToShortString() ?: "launcher"}) | flags=${formatIntentFlags(startupIntent.flags)} | callback_app=${context.packageName} | callback_component=${MainActivity::class.java.name}"
                )
            } catch (altErr: Exception) {
                val fallback = buildFallbackLauncherIntent(pluginPkg)
                    ?: throw altErr
                launchContext.startActivity(fallback)
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.WARN,
                    "AltStartup unavailable (${altErr.javaClass.simpleName}); launched fallback ${fallback.component?.flattenToShortString() ?: pluginPkg}"
                )
            }
            RadarAppState.appendLog("SABRE", "Launched $pluginPkg for foreground IPC integration")
            pluginPkg
        }
    }

    /**
     * Explicitly wakes WzSabre via its SABRE Alternative Startup Activity
     * (`app.sabre.wzsabre.AltStartupActivity` or the handshake-advertised `alternative_startup_activity`)
     * on user demand when FETCH times out, without altering normal background polling cadence.
     */
    fun wakeSabreAltStartup(launchContext: Context = context): Result<String> {
        val pluginPkg = detectInstalledPlugin(forceRefresh = true)
            ?: return Result.failure(
                IllegalStateException("WZSabre / SABRE Plus is not installed on this device.")
            )
        val altIntent = buildAltStartupIntent(pluginPkg)
        return runCatching {
            resetIpcCooldown()
            launchContext.startActivity(altIntent)
            val compStr = altIntent.component?.flattenToShortString() ?: DEFAULT_WZSABRE_ALT_STARTUP_ACTIVITY
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.TX,
                "WAKE WZSabre (Alt Startup) -> $compStr | flags=${formatIntentFlags(altIntent.flags)} | callback_app=${context.packageName}"
            )
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    lastSummary = "Invoked Alt Startup ($compStr) — ready for FETCH"
                )
            }
            RadarAppState.appendLog("SABRE", "Woke $pluginPkg via Alt Startup ($compStr)")
            pluginPkg
        }.onFailure { err ->
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.WARN,
                "Wake Alt Startup failed for $pluginPkg: ${err.message ?: err.javaClass.simpleName}"
            )
        }
    }

    internal fun buildAltStartupIntent(pluginPkg: String): Intent {
        val advertisedAlt = cachedDiscoveryProfiles[pluginPkg]
            ?.alternativeStartupActivity
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        val resolvedAltClass = when {
            advertisedAlt != null -> {
                if (advertisedAlt.startsWith(".")) "$pluginPkg$advertisedAlt" else advertisedAlt
            }
            pluginPkg == "app.sabre.wzsabre" -> DEFAULT_WZSABRE_ALT_STARTUP_ACTIVITY
            else -> {
                runCatching {
                    context.packageManager
                        .queryIntentActivities(Intent(ACTION_ALTERNATIVE_STARTUP).setPackage(pluginPkg), 0)
                        .firstOrNull()
                        ?.activityInfo
                        ?.name
                }.getOrNull() ?: "$pluginPkg.AltStartupActivity"
            }
        }

        return Intent().apply {
            component = ComponentName(pluginPkg, resolvedAltClass)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("callback_app", context.packageName)
            putExtra("callback_component", MainActivity::class.java.name)
        }
    }

    internal fun buildPluginLaunchIntent(
        pluginPkg: String,
        launchContext: Context = context
    ): Intent? {
        val advertisedAlt = cachedDiscoveryProfiles[pluginPkg]
            ?.alternativeStartupActivity
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        val resolvedAltClass = when {
            advertisedAlt != null -> {
                if (advertisedAlt.startsWith(".")) "$pluginPkg$advertisedAlt" else advertisedAlt
            }
            pluginPkg == "app.sabre.wzsabre" -> DEFAULT_WZSABRE_ALT_STARTUP_ACTIVITY
            else -> {
                runCatching {
                    context.packageManager
                        .queryIntentActivities(Intent(ACTION_ALTERNATIVE_STARTUP).setPackage(pluginPkg), 0)
                        .firstOrNull()
                        ?.activityInfo
                        ?.name
                }.getOrNull()
            }
        }

        val intent = if (!resolvedAltClass.isNullOrBlank()) {
            Intent().apply {
                component = ComponentName(pluginPkg, resolvedAltClass)
            }
        } else {
            buildFallbackLauncherIntent(pluginPkg) ?: Intent().apply {
                component = ComponentName(pluginPkg, "$pluginPkg.MainActivity")
            }
        }

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.putExtra("callback_app", context.packageName)
        intent.putExtra("callback_component", MainActivity::class.java.name)
        return intent
    }

    private fun buildFallbackLauncherIntent(pluginPkg: String): Intent? {
        val pm = context.packageManager
        val launcherIntent = runCatching { pm.getLaunchIntentForPackage(pluginPkg) }.getOrNull()
        val resolvedMain = launcherIntent ?: runCatching {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).setPackage(pluginPkg), 0)
                .firstOrNull()
                ?.activityInfo
                ?.let { info -> Intent(Intent.ACTION_MAIN).setComponent(ComponentName(info.packageName, info.name)) }
        }.getOrNull()
        return resolvedMain?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("callback_app", context.packageName)
            putExtra("callback_component", MainActivity::class.java.name)
        }
    }

    /**
     * Builds the clean SABRE v1.2 HANDSHAKE `"data"` JSON payload with strictly standard fields:
     * `protocol_version`, `package_name`, and `response_action`.
     */
    internal fun buildHandshakeDataJson(responseAction: String): String {
        return JSONObject().apply {
            put("protocol_version", SABRE_PROTOCOL_VERSION)
            put("package_name", context.packageName)
            put("response_action", responseAction)
        }.toString()
    }

    /**
     * Builds the explicit SABRE v1.2 HANDSHAKE broadcast targeting [receiverComponent] with
     * plugin-prefixed action `"${pluginPkg}.HANDSHAKE"` and single `"data"` JSON string extra.
     */
    internal fun buildHandshakeIntent(
        pluginPkg: String,
        receiverComponent: ComponentName,
        dataJson: String
    ): Intent = Intent(handshakeActionFor(pluginPkg)).apply {
        component = receiverComponent
        putExtra("data", dataJson)
    }

    private sealed interface HandshakeDispatchGate {
        data class Proceed(val attempt: HandshakeAttempt) : HandshakeDispatchGate
        data class CoalesceInFlight(val existing: HandshakeAttempt) : HandshakeDispatchGate
        data class Debounced(val elapsedMs: Long) : HandshakeDispatchGate
    }

    suspend fun performHandshake(
        pluginPkg: String,
        forceRefresh: Boolean = false,
        timeoutMs: Long = HANDSHAKE_TIMEOUT_MS
    ): Boolean = withContext(Dispatchers.IO) {
        ensureUnifiedReceiverRegistered(context, extraPluginPkg = pluginPkg)
        if (!forceRefresh && isHandshakeCached(pluginPkg)) {
            return@withContext true
        }

        val responseAction = "${context.packageName}.SABRE_HANDSHAKE_RESPONSE"
        val handshakeAction = handshakeActionFor(pluginPkg)

        // Atomically enforce the 1500ms debounce window and active/in-flight check unless forceRefresh = true.
        val gate: HandshakeDispatchGate = synchronized(handshakeDispatchLock) {
            val nowMs = handshakeClockMs()
            if (!forceRefresh) {
                if (isHandshakeCached(pluginPkg)) {
                    return@withContext true
                }
                val inFlight = activeHandshakeAttempts.values.firstOrNull { existing ->
                    existing.pluginPkg == pluginPkg && !existing.deferred.isCompleted
                }
                if (inFlight != null) {
                    HandshakeDispatchGate.CoalesceInFlight(inFlight)
                } else {
                    val lastDispatched = lastHandshakeDispatchedAtMs[pluginPkg]
                    val elapsedMs = if (lastDispatched != null) nowMs - lastDispatched else Long.MAX_VALUE
                    if (lastDispatched != null && elapsedMs in 0L until HANDSHAKE_DEBOUNCE_WINDOW_MS) {
                        HandshakeDispatchGate.Debounced(elapsedMs)
                    } else {
                        val attemptToken = UUID.randomUUID().toString()
                        val created = HandshakeAttempt(token = attemptToken, pluginPkg = pluginPkg)
                        activeHandshakeAttempts[attemptToken] = created
                        lastHandshakeDispatchedAtMs[pluginPkg] = nowMs
                        HandshakeDispatchGate.Proceed(created)
                    }
                }
            } else {
                val attemptToken = UUID.randomUUID().toString()
                val created = HandshakeAttempt(token = attemptToken, pluginPkg = pluginPkg)
                activeHandshakeAttempts[attemptToken] = created
                lastHandshakeDispatchedAtMs[pluginPkg] = nowMs
                HandshakeDispatchGate.Proceed(created)
            }
        }

        when (gate) {
            is HandshakeDispatchGate.CoalesceInFlight -> {
                val coalescedReply = awaitCoalescedHandshakeReply(gate.existing.deferred)
                val coalescedError = coalescedReply?.let { extractErrorMessage(it) }
                return@withContext (coalescedReply != null && coalescedError == null) || isHandshakeCached(pluginPkg)
            }
            is HandshakeDispatchGate.Debounced -> {
                return@withContext isHandshakeCached(pluginPkg)
            }
            is HandshakeDispatchGate.Proceed -> Unit
        }

        val attempt = gate.attempt
        val attemptToken = attempt.token

        try {
            val exportedReceivers = discoverExportedReceivers(pluginPkg)
            val resolution = inspectReceiverResolution(pluginPkg, handshakeAction)
            val receiverComponent = resolution.targetComponent
            val dataJson = buildHandshakeDataJson(responseAction = responseAction)

            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    resolvedReceiver = receiverComponent.flattenToShortString(),
                    receiverResolutionStatus = resolution.statusSummary,
                    discoveredReceivers = if (exportedReceivers.isNotEmpty()) {
                        exportedReceivers.map { c -> c.flattenToShortString() }
                    } else {
                        it.discoveredReceivers
                    },
                    lastRequestAtMs = System.currentTimeMillis(),
                    lastSummary = "Sending $handshakeAction to ${receiverComponent.shortClassName}..."
                )
            }

            val primaryIntent = buildHandshakeIntent(
                pluginPkg = pluginPkg,
                receiverComponent = receiverComponent,
                dataJson = dataJson
            )
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.TX,
                "HANDSHAKE ($handshakeAction) -> ${receiverComponent.flattenToShortString()} | flags=${formatIntentFlags(primaryIntent.flags)} | token=${attemptToken.take(8)} | data=$dataJson"
            )

            // Dedicated per-attempt timeout job that cancels immediately when matching ACK arrives.
            val safeTimeoutMs = timeoutMs.coerceAtLeast(10L)
            attempt.timeoutJob = launch {
                delay(safeTimeoutMs)
                if (activeHandshakeAttempts.remove(attemptToken, attempt) && !attempt.deferred.isCompleted) {
                    attempt.deferred.complete(null)
                }
            }

            try {
                context.sendBroadcast(primaryIntent)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Ignore broadcast dispatch failure; timeout/ACK handling continues cleanly.
            }

            val reply = attempt.deferred.await()
            attempt.timeoutJob?.cancel()
            attempt.timeoutJob = null

            val profile = reply?.let { parseDiscoveryResponse(pluginPkg, it) }
            val errorMsg = reply?.let { extractErrorMessage(it) } ?: profile?.errorMessage
            val confirmed = reply != null && errorMsg == null
            if (profile != null) {
                cachedDiscoveryProfiles[pluginPkg] = profile
            }
            if (confirmed) {
                sessionHandshakeConfirmedPackages.add(pluginPkg)
            } else if (forceRefresh && !isHandshakeCached(pluginPkg)) {
                sessionHandshakeConfirmedPackages.remove(pluginPkg)
            }

            if (reply != null) {
                val rawPreview = formatRawPayloadPreview(reply, MAX_TRACE_PAYLOAD_CHARS)
                if (!errorMsg.isNullOrBlank()) {
                    RadarAppState.appendSabreIpcTrace(
                        RadarAppState.SabreIpcDirection.WARN,
                        "HANDSHAKE ACK ERROR from $pluginPkg | error_message=$errorMsg | data=$rawPreview"
                    )
                    RadarAppState.appendLog("SABRE", "Handshake error from $pluginPkg: $errorMsg", isWarning = true)
                } else {
                    lastIpcTimeoutMs = 0L
                    val desc = buildString {
                        append(profile?.pluginName ?: pluginPkg)
                        profile?.pluginVersion?.let { append(" v$it") }
                        profile?.requestAction?.let { append(" • req=$it") }
                        profile?.alternativeStartupActivity?.let { append(" • alt=$it") }
                        profile?.formattedSourcesSummary()?.let { append(" • sources=$it") }
                    }
                    RadarAppState.appendSabreIpcTrace(
                        RadarAppState.SabreIpcDirection.RX,
                        "HANDSHAKE ACK: $desc | data=$rawPreview"
                    )
                    RadarAppState.appendLog("SABRE", "Handshake acknowledged by $desc")
                }
            } else if (!isHandshakeCached(pluginPkg)) {
                // Only log timeout if no matching ACK confirmed the handshake before expiry
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.WARN,
                    "HANDSHAKE ($handshakeAction) timed out after ${safeTimeoutMs}ms (${receiverComponent.shortClassName})"
                )
            }
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    pluginName = profile?.pluginName ?: it.pluginName,
                    pluginVersion = profile?.pluginVersion ?: it.pluginVersion,
                    resolvedReceiver = receiverComponent.flattenToShortString(),
                    receiverResolutionStatus = resolution.statusSummary,
                    advertisedRequestAction = profile?.requestAction ?: it.advertisedRequestAction,
                    supportedSourcesSummary = profile?.formattedSourcesSummary() ?: it.supportedSourcesSummary,
                    handshakeConfirmed = isHandshakeCached(pluginPkg),
                    lastErrorMessage = errorMsg ?: it.lastErrorMessage,
                    lastResponseAtMs = if (reply != null) System.currentTimeMillis() else it.lastResponseAtMs,
                    lastSummary = when {
                        !errorMsg.isNullOrBlank() -> "Handshake error: $errorMsg"
                        confirmed || isHandshakeCached(pluginPkg) -> "Handshake OK (${profile?.pluginName ?: pluginPkg})"
                        else -> "No handshake reply from ${receiverComponent.shortClassName} — check WZSabre Battery -> Unrestricted"
                    }
                )
            }
            confirmed || isHandshakeCached(pluginPkg)
        } finally {
            attempt.timeoutJob?.cancel()
            attempt.timeoutJob = null
            activeHandshakeAttempts.remove(attemptToken, attempt)
            if (!attempt.deferred.isCompleted) {
                attempt.deferred.complete(null)
            }
            // Unified BroadcastReceiver stays persistently registered across the session.
        }
    }

    suspend fun fetchAlerts(
        location: Location,
        lookaheadMiles: Double,
        forcePluginProbe: Boolean = false
    ): Pair<SabreStatus, List<RoadAlert>> = withContext(Dispatchers.IO) {
        val pluginPkg = detectInstalledPlugin(forceRefresh = forcePluginProbe)
        if (pluginPkg == null) {
            RadarAppState.updateSabreDiagnostic("No WZSabre plugin installed")
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = null,
                    handshakeConfirmed = false,
                    lastErrorMessage = null,
                    lastSummary = "No WZSabre plugin installed"
                )
            }
            return@withContext SabreStatus.IDLE to emptyList()
        }

        if (!isValidGpsCoordinates(location.latitude, location.longitude)) {
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.WARN,
                "Skipped FETCH: invalid/zero GPS coordinates (${location.latitude}, ${location.longitude}) — waiting for live GPS fix"
            )
            RadarAppState.updateSabreDiagnostic("Waiting for valid non-zero GPS fix before SABRE FETCH")
            return@withContext SabreStatus.PLUGIN_ACTIVE to emptyList()
        }

        val nowMs = System.currentTimeMillis()
        val inFailureCooldown = !forcePluginProbe &&
            !isHandshakeCached(pluginPkg) &&
            lastIpcTimeoutMs > 0L &&
            (nowMs - lastIpcTimeoutMs) < IPC_FAILURE_COOLDOWN_MS

        if (inFailureCooldown) {
            val remainingSec = ((IPC_FAILURE_COOLDOWN_MS - (nowMs - lastIpcTimeoutMs)).coerceAtLeast(1_000L) / 1000L)
            RadarAppState.updateSabreDiagnostic("WZSabre IPC retry in ${remainingSec}s (tap Test FETCH to retry now)")
            return@withContext SabreStatus.ERROR to emptyList()
        }

        val ipcResult = fetchViaPluginIpc(pluginPkg, location, lookaheadMiles)
        return@withContext when {
            ipcResult == null -> {
                lastIpcTimeoutMs = System.currentTimeMillis()
                RadarAppState.updateSabreDiagnostic("WZSabre timed out ($pluginPkg) — tap Test FETCH or Launch WZSabre")
                SabreStatus.ERROR to emptyList()
            }
            !ipcResult.errorMessage.isNullOrBlank() && ipcResult.alerts.isEmpty() -> {
                RadarAppState.updateSabreDiagnostic("WZSabre error: ${ipcResult.errorMessage}")
                SabreStatus.ERROR to emptyList()
            }
            else -> {
                lastIpcTimeoutMs = 0L
                val batchSuffix = if (ipcResult.expectedBatches > 1 && !ipcResult.isComplete) {
                    " • partial ${ipcResult.receivedBatches}/${ipcResult.expectedBatches} batches"
                } else {
                    ""
                }
                RadarAppState.updateSabreDiagnostic("Plugin IPC active ($pluginPkg • ${ipcResult.alerts.size} alerts$batchSuffix)")
                SabreStatus.PLUGIN_ACTIVE to ipcResult.alerts
            }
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
            put("vote", vote.name)
            put("confirm", vote == CrowdVoteType.CONFIRM)
        }.toString()

        val preferredAction = if (vote == CrowdVoteType.CONFIRM) profile?.confirmAction else profile?.denyAction
        val actions = listOfNotNull(preferredAction, ACTION_VOTE, ACTION_SUBMIT_FEEDBACK).distinct()
        actions.forEach { action ->
            val intent = Intent(action).apply {
                component = componentTarget
                putExtra("data", dataJson)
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
                put("road_name", roadName)
            }.toString()

            val actions = listOfNotNull(profile?.reportAction, ACTION_REPORT, ACTION_REPORT_ALERT).distinct()
            actions.forEach { action ->
                val intent = Intent(action).apply {
                    component = componentTarget
                    putExtra("data", dataJson)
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
            source = if (pluginPkg != null) "SABRE Report" else "Driver Report",
            bearingDeg = if (location.hasBearing()) ((location.bearing.toDouble() % 360.0) + 360.0) % 360.0 else null
        )
    }

    /**
     * Builds the dual-compatible WzSabre v2.3 + SABRE v1.2 FETCH `"data"` JSON payload:
     * - Required WzSabre v2.3 fields: `lat`, `lon`, `radius_m`
     * - Standard SABRE v1.2 fields: `request_id`, `latitude`, `longitude`, `radius`,
     *   `response_action`, `package_name`
     */
    internal fun buildFetchRequestDataJson(
        location: Location,
        lookaheadMiles: Double,
        responseAction: String,
        requestId: String = UUID.randomUUID().toString()
    ): String {
        val radiusMeters = computeFetchRadiusMeters(lookaheadMiles)
        return JSONObject().apply {
            put("request_id", requestId)
            put("lat", location.latitude)
            put("lon", location.longitude)
            put("radius_m", radiusMeters)
            put("latitude", location.latitude)
            put("longitude", location.longitude)
            put("radius", radiusMeters)
            put("response_action", responseAction)
            put("package_name", context.packageName)
        }.toString()
    }

    /**
     * Builds a strict SABRE v1.2 explicit broadcast Intent targeting [receiverComponent] with
     * [action] and ALL request parameters JSON-encoded inside the single string extra `"data"`.
     */
    internal fun buildFetchIntent(
        action: String,
        receiverComponent: ComponentName,
        dataJson: String
    ): Intent = Intent(action).apply {
        component = receiverComponent
        putExtra("data", dataJson)
    }

    /**
     * Resolves the SINGLE SABRE v1.2 FETCH action: the exact `"request_action"` returned by the
     * handshake ACK, or `"${pluginPkg}.REQUEST"` (e.g., `"app.sabre.wzsabre.REQUEST"`) by default.
     */
    internal fun resolveFetchAction(
        pluginPkg: String,
        discoveryProfile: SabreDiscoveryProfile?
    ): String {
        return discoveryProfile?.requestAction?.trim()?.takeIf { it.isNotBlank() }
            ?: defaultRequestActionFor(pluginPkg)
    }

    internal suspend fun fetchViaPluginIpc(
        pluginPkg: String,
        location: Location,
        lookaheadMiles: Double,
        timeoutMs: Long = FETCH_TIMEOUT_MS
    ): FetchBatchAccumulator.BatchSnapshot? {
        if (!isValidGpsCoordinates(location.latitude, location.longitude)) {
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.WARN,
                "Blocked FETCH to $pluginPkg: invalid/zero GPS (${location.latitude}, ${location.longitude})"
            )
            return FetchBatchAccumulator.BatchSnapshot(emptyList(), null, 0, 1, true)
        }

        // Single persistent exported BroadcastReceiver shared by HANDSHAKE and FETCH responses.
        ensureUnifiedReceiverRegistered(context, extraPluginPkg = pluginPkg)

        // Reuse cached session HANDSHAKE across FETCH polls; only handshake if not yet cached.
        if (!isHandshakeCached(pluginPkg)) {
            performHandshake(pluginPkg, forceRefresh = false)
        }

        val profile = cachedDiscoveryProfiles[pluginPkg]
        val hostResponseAction = "${context.packageName}.SABRE_FETCH_RESPONSE"
        val requestId = UUID.randomUUID().toString()
        val accumulator = fetchBatchAssembler.registerRequest(
            requestId = requestId,
            source = "SABRE Plugin ($pluginPkg)"
        )

        return try {
            val fetchAction = resolveFetchAction(pluginPkg, profile)
            val resolution = inspectReceiverResolution(pluginPkg, fetchAction)
            val receiverComponent = resolution.targetComponent
            val dataJson = buildFetchRequestDataJson(
                location = location,
                lookaheadMiles = lookaheadMiles,
                responseAction = hostResponseAction,
                requestId = requestId
            )

            val fetchIntent = buildFetchIntent(
                action = fetchAction,
                receiverComponent = receiverComponent,
                dataJson = dataJson
            )
            val flagsSummary = formatIntentFlags(fetchIntent.flags)
            val txDetails = "action=$fetchAction | component=${receiverComponent.flattenToShortString()} | flags=$flagsSummary | receiver=${resolution.statusSummary} | data=$dataJson"

            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    resolvedReceiver = receiverComponent.flattenToShortString(),
                    receiverResolutionStatus = resolution.statusSummary,
                    advertisedRequestAction = fetchAction,
                    lastFetchTxDetails = txDetails,
                    lastRequestAtMs = System.currentTimeMillis(),
                    lastSummary = "Polling $pluginPkg via $fetchAction..."
                )
            }
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.TX,
                "FETCH TX: $txDetails"
            )
            if (!resolution.matchedExportedReceiver) {
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.WARN,
                    "Receiver Check: ${resolution.statusSummary}"
                )
            }

            context.sendBroadcast(fetchIntent)

            val safeTimeoutMs = timeoutMs.coerceAtLeast(10L)
            val completedSnapshot = withTimeoutOrNull(safeTimeoutMs) {
                accumulator.completion.await()
            }
            val finalSnapshot = completedSnapshot ?: accumulator.currentSnapshot()

            if (finalSnapshot.receivedBatches == 0) {
                val handshakeOk = isHandshakeCached(pluginPkg)
                var nextTimeoutCount = 1
                RadarAppState.updateSabreIpcDiagnostics { prev ->
                    nextTimeoutCount = prev.consecutiveFetchTimeouts + 1
                    val timeoutSummary = if (handshakeOk) {
                        "HANDSHAKE OK, but FETCH received 0 replies after ${safeTimeoutMs}ms (timeout #$nextTimeoutCount) — tap Wake WZSabre (Alt Startup) on Devices"
                    } else {
                        "FETCH timed out after ${safeTimeoutMs}ms with 0 replies (timeout #$nextTimeoutCount) — verify Battery Unrestricted & tap Wake WZSabre (Alt Startup)"
                    }
                    prev.copy(
                        pluginPackage = pluginPkg,
                        resolvedReceiver = receiverComponent.flattenToShortString(),
                        receiverResolutionStatus = resolution.statusSummary,
                        handshakeConfirmed = handshakeOk,
                        consecutiveFetchTimeouts = nextTimeoutCount,
                        lastErrorMessage = "FETCH timed out after ${safeTimeoutMs}ms (0 responses, #$nextTimeoutCount)",
                        lastSummary = timeoutSummary
                    )
                }
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.WARN,
                    "FETCH ($fetchAction) timed out after ${safeTimeoutMs}ms with 0 responses (timeout #$nextTimeoutCount, handshakeOk=$handshakeOk) | receiver=${resolution.statusSummary}"
                )
                return null
            }

            if (completedSnapshot == null && finalSnapshot.expectedBatches > 1) {
                RadarAppState.appendSabreIpcTrace(
                    RadarAppState.SabreIpcDirection.WARN,
                    "FETCH batch timeout: using partial ${finalSnapshot.receivedBatches}/${finalSnapshot.expectedBatches} batch(es) (${finalSnapshot.alerts.size} alert(s))"
                )
            }

            val summaryText = when {
                !finalSnapshot.errorMessage.isNullOrBlank() ->
                    "Plugin error_message: ${finalSnapshot.errorMessage}"
                finalSnapshot.expectedBatches > 1 && !finalSnapshot.isComplete ->
                    "Partial IPC reply: ${finalSnapshot.alerts.size} alert(s) (${finalSnapshot.receivedBatches}/${finalSnapshot.expectedBatches} batches)"
                finalSnapshot.expectedBatches > 1 ->
                    "IPC reply OK: ${finalSnapshot.alerts.size} alert(s) across ${finalSnapshot.receivedBatches} batches"
                else ->
                    "IPC reply OK: ${finalSnapshot.alerts.size} alert(s) from $pluginPkg"
            }

            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    resolvedReceiver = receiverComponent.flattenToShortString(),
                    receiverResolutionStatus = resolution.statusSummary,
                    handshakeConfirmed = isHandshakeCached(pluginPkg) || finalSnapshot.errorMessage.isNullOrBlank(),
                    consecutiveFetchTimeouts = 0,
                    lastErrorMessage = finalSnapshot.errorMessage,
                    lastResponseAtMs = System.currentTimeMillis(),
                    lastAlertCount = finalSnapshot.alerts.size,
                    lastSummary = summaryText
                )
            }
            finalSnapshot
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SabreClient", "Plugin IPC failed: ${e.message}")
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.WARN,
                "IPC exception: ${e.message ?: "unknown"}"
            )
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pluginPkg,
                    lastErrorMessage = e.message ?: "unknown",
                    lastSummary = "IPC error: ${e.message ?: "unknown"}"
                )
            }
            null
        } finally {
            fetchBatchAssembler.removeRequest(requestId, accumulator)
            fetchBatchAssembler.evictExpired()
            // Do NOT unregister unified BroadcastReceiver on timeout — late replies remain observable.
        }
    }

    fun parseSabreJson(rawJson: String, source: String = "SABRE"): List<RoadAlert> =
        Companion.parseSabreJson(rawJson, source)
}
