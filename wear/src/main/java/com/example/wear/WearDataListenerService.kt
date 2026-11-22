package com.example.wear

import android.content.Intent
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/**
 * Receives live driving telemetry DataItems (`/radarhud/hud_state`) and urgent radar/road alert
 * bursts (`/radarhud/alert_pulse`) from the paired Android phone over Wearable Data Layer.
 */
class WearDataListenerService : WearableListenerService() {

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        for (event in dataEvents) {
            if (event.type == DataEvent.TYPE_CHANGED &&
                event.dataItem.uri.path == WearContractPaths.PATH_HUD_STATE
            ) {
                val json = DataMapItem.fromDataItem(event.dataItem)
                    .dataMap
                    .getString(WearContractPaths.DATA_KEY_JSON)
                if (!json.isNullOrBlank()) {
                    val state = WearHudUiState.fromJsonString(json, phoneConnected = true)
                    if (state != null) {
                        WearHudRepository.updateFromRemote(state)
                        WearHapticAndWakeController.updateOngoingActivity(applicationContext, state)
                    }
                }
            }
        }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path == WearContractPaths.PATH_ALERT_PULSE) {
            val json = String(messageEvent.data, Charsets.UTF_8)
            val state = WearHudUiState.fromJsonString(json, phoneConnected = true) ?: return
            WearHudRepository.updateFromRemote(state)
            WearHapticAndWakeController.updateOngoingActivity(applicationContext, state)

            if (state.hasUnmutedActiveAlert) {
                WearHapticAndWakeController.vibrateForSeverity(applicationContext, state.alertSeverity)
                WearHapticAndWakeController.wakeScreenBriefly(applicationContext)
                runCatching {
                    val launchIntent = Intent(applicationContext, WearMainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                    startActivity(launchIntent)
                }
            }
        } else {
            super.onMessageReceived(messageEvent)
        }
    }
}
