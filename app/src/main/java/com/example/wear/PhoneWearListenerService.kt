package com.example.wear

import com.example.service.ServiceNotificationHelper
import com.example.state.RadarAppState
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/**
 * Receives commands from the paired Wear OS companion app:
 * - `/radarhud/cmd_mute_30s`: mutes the tapped alert for 30s on the phone & Uniden R8
 * - `/radarhud/watch_presence`: tracks whether the Wear HUD screen is actively visible so
 *   redundant bridged Wear notifications are suppressed while the watch app is open
 */
class PhoneWearListenerService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        when (messageEvent.path) {
            WearHudContract.PATH_CMD_MUTE_30S -> {
                handleMuteCommandPayload(
                    payload = messageEvent.data,
                    onCancelBridgedAlert = { ServiceNotificationHelper(applicationContext).cancelWearBridgedAlert() }
                )
            }
            WearHudContract.PATH_WATCH_PRESENCE -> {
                handleWatchPresencePayload(messageEvent.data)
            }
            else -> super.onMessageReceived(messageEvent)
        }
    }

    companion object {
        internal fun handleMuteCommandPayload(
            payload: ByteArray,
            nowMs: Long = System.currentTimeMillis(),
            onCancelBridgedAlert: () -> Unit = {}
        ) {
            val (alertId, isRadar) = WearHudContract.parseMuteCommandPayload(payload)
            if (!alertId.isNullOrBlank()) {
                RadarAppState.muteAlertOnTap(
                    alertId = alertId,
                    isRadar = isRadar,
                    durationMs = RadarAppState.MAX_MUTE_DURATION_MS,
                    nowMs = nowMs
                )
            } else {
                RadarAppState.activateInstantMute(
                    durationMs = RadarAppState.MAX_MUTE_DURATION_MS,
                    nowMs = nowMs
                )
            }
            onCancelBridgedAlert()
            RadarAppState.appendLog("WATCH", "Muted active alert for 30s from Google Watch")
        }

        internal fun handleWatchPresencePayload(payload: ByteArray) {
            val isForeground = WearHudContract.parseWatchPresencePayload(payload)
            val current = RadarAppState.wearNodeStatus.value
            RadarAppState.updateWearNodeStatus(
                current.copy(
                    watchAppInstalled = true,
                    watchAppForeground = isForeground,
                    lastSyncedAtMs = System.currentTimeMillis()
                )
            )
        }
    }
}
