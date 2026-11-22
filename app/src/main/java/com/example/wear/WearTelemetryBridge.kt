package com.example.wear

import android.content.Context
import com.example.service.ServiceNotificationHelper
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.ThreatBanner
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlin.math.abs

/**
 * Streams throttled live driving telemetry (speed, next turn arrow, Uniden R8 & SABRE alerts)
 * from the phone's foreground service to paired Wear OS watches over Google Play Services
 * Wearable Data Layer, with automatic Wear-bridged notification fallback when the watch HUD
 * app is not actively open.
 */
internal class WearTelemetryBridge(
    private val context: Context,
    private val scope: CoroutineScope,
    private val notificationHelper: ServiceNotificationHelper
) {
    private val dataClient by lazy { Wearable.getDataClient(context) }
    private val messageClient by lazy { Wearable.getMessageClient(context) }
    private val nodeClient by lazy { Wearable.getNodeClient(context) }
    private val capabilityClient by lazy { Wearable.getCapabilityClient(context) }

    private var syncJob: Job? = null
    private var lastPushedSnapshot: WearHudSnapshot? = null
    private var lastPushAtMs: Long = 0L
    private var lastUrgentAlertKey: String? = null
    private var lastBridgedAlertKey: String? = null

    fun start() {
        if (syncJob?.isActive == true) return
        refreshConnectedWatchNodes()
        syncJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                evaluateAndSync(forceUrgent = false)
                delay(SYNC_TICK_MS)
            }
        }
    }

    fun stop() {
        syncJob?.cancel()
        syncJob = null
        lastUrgentAlertKey = null
        lastBridgedAlertKey = null
        notificationHelper.cancelWearBridgedAlert()
        // Send final inactive state so watch clears ongoing activity cleanly
        val nowMs = System.currentTimeMillis()
        val stopped = WearHudSnapshot(serviceRunning = false, timestampMs = nowMs)
        RadarAppState.updateLatestWearSnapshot(stopped)
        if (RadarAppState.settings.value.wearCompanionEnabled) {
            scope.launch(Dispatchers.IO) {
                pushDataItemSafely(stopped, urgent = false)
            }
        }
    }

    fun refreshConnectedWatchNodes() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val nodes = nodeClient.connectedNodes.await()
                val capInfo = runCatching {
                    capabilityClient
                        .getCapability(WearHudContract.CAPABILITY_WATCH, CapabilityClient.FILTER_REACHABLE)
                        .await()
                }.getOrNull()
                val installedWatchNodes = capInfo?.nodes.orEmpty()
                val primaryName = installedWatchNodes.firstOrNull()?.displayName
                    ?: nodes.firstOrNull()?.displayName
                val current = RadarAppState.wearNodeStatus.value
                RadarAppState.updateWearNodeStatus(
                    current.copy(
                        connectedNodeCount = nodes.size,
                        primaryWatchName = primaryName,
                        watchAppInstalled = installedWatchNodes.isNotEmpty(),
                        lastSyncSummary = when {
                            installedWatchNodes.isNotEmpty() ->
                                "Connected to ${primaryName ?: "Google Watch"} (RadarHUD Watch Ready)"
                            nodes.isNotEmpty() ->
                                "Paired with ${primaryName ?: "Google Watch"} • Install Watch module or use bridged alerts"
                            else -> "No Google Watch connected • Bridged alerts armed"
                        }
                    )
                )
            }.onFailure {
                val current = RadarAppState.wearNodeStatus.value
                RadarAppState.updateWearNodeStatus(
                    current.copy(
                        connectedNodeCount = 0,
                        watchAppInstalled = false,
                        lastSyncSummary = "Wearable Play Services unavailable on this device (Preview active)"
                    )
                )
            }
        }
    }

    /**
     * Triggers a realistic Ka-band alert pulse to both the paired watch and the phone's live
     * circular Watch HUD preview so the user can test flashing, haptics, and 30s tap-to-mute.
     */
    fun triggerTestKaAlert(nowMs: Long = System.currentTimeMillis()) {
        val alertId = "wear_test_ka_${nowMs / 1000L}"
        RadarAppState.postThreatBanner(
            ThreatBanner(
                id = alertId,
                title = "KA FRONT • 34.700 GHz",
                subtitle = "Test Watch Flash • Tap Watch to Mute 30s",
                isRadar = true,
                isCritical = true,
                isSilent = false,
                createdAtMs = nowMs,
                radarBand = RadarBand.KA,
                radarFrequencyGhz = 34.700,
                radarSignalBars = 7,
                radarMaxBars = 8,
                radarDirection = com.example.state.RadarDirection.FRONT
            )
        )
        scope.launch(Dispatchers.Default) {
            evaluateAndSync(forceUrgent = true)
        }
    }

    internal suspend fun evaluateAndSync(
        forceUrgent: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val settings = RadarAppState.settings.value
        val activeRadar = RadarAppState.activeRadarAlert.value
        val activeBanner = RadarAppState.activeThreatEvent.value
        val imminentSabre = RadarAppState.filteredSabreAlerts.value
            .firstOrNull { it.distanceMiles <= settings.alertThresholdMiles.toDouble() }
        val activeAlertId = activeRadar?.id ?: activeBanner?.id ?: imminentSabre?.id
        val isAlertMuted = activeAlertId != null && RadarAppState.isAlertMuted(activeAlertId, nowMs)
        val isGlobalMuted = RadarAppState.isInstantMuteActive(nowMs) || RadarAppState.isManualMuteActive(nowMs)
        val effectiveMuted = isAlertMuted || isGlobalMuted
        val remainingMuteSec = maxOf(
            if (activeAlertId != null) RadarAppState.remainingAlertMuteSeconds(activeAlertId, nowMs) else 0,
            RadarAppState.remainingInstantMuteSeconds(nowMs),
            RadarAppState.remainingManualMuteSeconds(nowMs)
        )

        val snapshot = WearHudContract.buildSnapshot(
            speedMph = RadarAppState.currentSpeedMph.value,
            speedLimitMph = RadarAppState.speedLimitMph.value,
            navStep = RadarAppState.navStepPreview.value,
            activeRadar = activeRadar,
            activeBanner = activeBanner,
            imminentSabre = imminentSabre,
            isMuted = effectiveMuted,
            muteRemainingSec = remainingMuteSec,
            serviceRunning = RadarAppState.serviceRunning.value,
            nowMs = nowMs
        )

        // Always update local state so the Devices tab live circular Watch Preview stays 100% in sync
        RadarAppState.updateLatestWearSnapshot(snapshot)

        if (!settings.wearCompanionEnabled) return

        val decision = decideSyncAction(
            previous = lastPushedSnapshot,
            current = snapshot,
            lastPushAtMs = lastPushAtMs,
            nowMs = nowMs,
            forceUrgent = forceUrgent
        )
        if (!decision.shouldPushDataItem && !decision.shouldSendUrgentPulse) return

        lastPushedSnapshot = snapshot
        lastPushAtMs = nowMs

        scope.launch(Dispatchers.IO) {
            if (decision.shouldPushDataItem) {
                pushDataItemSafely(snapshot, urgent = decision.shouldSendUrgentPulse)
            }
            if (decision.shouldSendUrgentPulse) {
                val pulseKey = "${snapshot.alertId}:${snapshot.alertSeverity.name}"
                if (forceUrgent || pulseKey != lastUrgentAlertKey) {
                    lastUrgentAlertKey = pulseKey
                    sendUrgentPulseSafely(snapshot)
                }
            } else if (!snapshot.hasUnmutedActiveAlert) {
                lastUrgentAlertKey = null
            }

            // Bridged Watch notification fallback when watch HUD app isn't actively open
            val watchStatus = RadarAppState.wearNodeStatus.value
            val shouldBridge = shouldPostBridgedWatchNotification(
                bridgedAlertsEnabled = settings.wearBridgedAlertsEnabled,
                watchAppForeground = watchStatus.watchAppForeground,
                snapshot = snapshot
            )
            if (shouldBridge) {
                val bridgeKey = "${snapshot.alertId}:${snapshot.alertSeverity.name}"
                if (forceUrgent || bridgeKey != lastBridgedAlertKey) {
                    lastBridgedAlertKey = bridgeKey
                    notificationHelper.postWearBridgedAlert(snapshot)
                }
            } else if (!snapshot.hasUnmutedActiveAlert) {
                if (lastBridgedAlertKey != null) {
                    lastBridgedAlertKey = null
                    notificationHelper.cancelWearBridgedAlert()
                }
            }
        }
    }

    private suspend fun pushDataItemSafely(snapshot: WearHudSnapshot, urgent: Boolean) {
        runCatching {
            val req = PutDataMapRequest.create(WearHudContract.PATH_HUD_STATE).apply {
                dataMap.putString(WearHudContract.DATA_KEY_JSON, snapshot.toJsonString())
                dataMap.putLong(WearHudContract.DATA_KEY_TIMESTAMP, snapshot.timestampMs)
            }.asPutDataRequest()
            if (urgent) req.setUrgent()
            dataClient.putDataItem(req).await()
            val cur = RadarAppState.wearNodeStatus.value
            RadarAppState.updateWearNodeStatus(cur.copy(lastSyncedAtMs = snapshot.timestampMs))
        }
    }

    private suspend fun sendUrgentPulseSafely(snapshot: WearHudSnapshot) {
        runCatching {
            val nodes = nodeClient.connectedNodes.await()
            val payload = snapshot.toByteArray()
            nodes.forEach { node ->
                runCatching {
                    messageClient.sendMessage(node.id, WearHudContract.PATH_ALERT_PULSE, payload).await()
                }
            }
        }
    }

    internal data class SyncDecision(
        val shouldPushDataItem: Boolean,
        val shouldSendUrgentPulse: Boolean
    )

    companion object {
        private const val SYNC_TICK_MS = 500L
        internal const val ROUTINE_THROTTLE_MS = 750L

        internal fun decideSyncAction(
            previous: WearHudSnapshot?,
            current: WearHudSnapshot,
            lastPushAtMs: Long,
            nowMs: Long,
            forceUrgent: Boolean = false
        ): SyncDecision {
            if (previous == null) {
                return SyncDecision(
                    shouldPushDataItem = true,
                    shouldSendUrgentPulse = current.hasUnmutedActiveAlert || forceUrgent
                )
            }

            val alertOnset = current.hasUnmutedActiveAlert &&
                (!previous.hasUnmutedActiveAlert ||
                    previous.alertId != current.alertId ||
                    previous.alertSeverity != current.alertSeverity)
            val alertClearedOrMuted = previous.alertActive != current.alertActive ||
                previous.isMuted != current.isMuted ||
                previous.muteRemainingSec != current.muteRemainingSec
            val maneuverChanged = previous.isNavigating != current.isNavigating ||
                previous.maneuverDirection != current.maneuverDirection ||
                previous.turnRoadName != current.turnRoadName
            val serviceChanged = previous.serviceRunning != current.serviceRunning

            if (forceUrgent || alertOnset) {
                return SyncDecision(shouldPushDataItem = true, shouldSendUrgentPulse = true)
            }
            if (alertClearedOrMuted || maneuverChanged || serviceChanged) {
                return SyncDecision(shouldPushDataItem = true, shouldSendUrgentPulse = false)
            }

            val elapsed = nowMs - lastPushAtMs
            val speedChanged = previous.speedMph != current.speedMph ||
                previous.speedLimitMph != current.speedLimitMph
            val distanceChanged = abs(previous.turnDistanceMeters - current.turnDistanceMeters) >= 15
            val barsChanged = previous.signalBars != current.signalBars

            val shouldPushRoutine = elapsed >= ROUTINE_THROTTLE_MS &&
                (speedChanged || distanceChanged || barsChanged)
            return SyncDecision(shouldPushDataItem = shouldPushRoutine, shouldSendUrgentPulse = false)
        }

        internal fun shouldPostBridgedWatchNotification(
            bridgedAlertsEnabled: Boolean,
            watchAppForeground: Boolean,
            snapshot: WearHudSnapshot
        ): Boolean {
            if (!bridgedAlertsEnabled) return false
            if (watchAppForeground) return false
            return snapshot.hasUnmutedActiveAlert
        }
    }
}
