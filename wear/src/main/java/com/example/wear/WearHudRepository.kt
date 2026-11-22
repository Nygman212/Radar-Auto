package com.example.wear

import android.content.Context
import android.net.Uri
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Shared Wear-side state repository synced with [WearDataListenerService] and [WearMainActivity].
 * Handles optimistic 30-second tap-to-mute countdowns and Wearable MessageClient delivery back
 * to the paired phone.
 */
object WearHudRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _uiState = MutableStateFlow(WearHudUiState())
    val uiState: StateFlow<WearHudUiState> = _uiState.asStateFlow()

    @Volatile
    private var optimisticMutedAlertId: String? = null

    @Volatile
    private var optimisticMuteUntilMs: Long = 0L

    private var muteCountdownJob: Job? = null

    fun updateFromRemote(remote: WearHudUiState, nowMs: Long = System.currentTimeMillis()) {
        val localMuteActive = nowMs < optimisticMuteUntilMs &&
            (optimisticMutedAlertId == null || optimisticMutedAlertId == remote.alertId)
        val merged = if (localMuteActive && !remote.isMuted) {
            val remainingSec = ((optimisticMuteUntilMs - nowMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            remote.copy(
                isMuted = true,
                muteRemainingSec = maxOf(remote.muteRemainingSec, remainingSec),
                phoneConnected = true
            )
        } else {
            if (remote.isMuted && remote.muteRemainingSec > 0) {
                optimisticMutedAlertId = remote.alertId
                optimisticMuteUntilMs = maxOf(optimisticMuteUntilMs, nowMs + remote.muteRemainingSec * 1000L)
            } else if (!remote.alertActive) {
                optimisticMutedAlertId = null
                optimisticMuteUntilMs = 0L
            }
            remote.copy(phoneConnected = true)
        }
        _uiState.value = merged
    }

    fun applyOptimisticMute30Seconds(nowMs: Long = System.currentTimeMillis()) {
        val current = _uiState.value
        optimisticMutedAlertId = current.alertId
        optimisticMuteUntilMs = nowMs + WearContractPaths.MUTE_DURATION_SECONDS * 1000L
        _uiState.update {
            it.copy(
                isMuted = true,
                muteRemainingSec = WearContractPaths.MUTE_DURATION_SECONDS
            )
        }
        startLocalMuteCountdown()
    }

    fun requestMute30Seconds(context: Context) {
        val current = _uiState.value
        applyOptimisticMute30Seconds()
        WearHapticAndWakeController.cancelVibration(context)

        val payload = WearHudUiState.buildMuteCommandPayload(
            alertId = current.alertId,
            isRadar = current.alertIsRadar
        )
        scope.launch {
            sendMessageToPhoneNodes(context.applicationContext, WearContractPaths.PATH_CMD_MUTE_30S, payload)
        }
    }

    fun sendWatchPresence(context: Context, isForeground: Boolean) {
        val payload = WearHudUiState.buildWatchPresencePayload(isForeground)
        scope.launch {
            sendMessageToPhoneNodes(context.applicationContext, WearContractPaths.PATH_WATCH_PRESENCE, payload)
        }
    }

    fun loadInitialSnapshot(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching {
                val nodes = Wearable.getNodeClient(appContext).connectedNodes.await()
                val hasPhone = nodes.isNotEmpty()
                val uri = Uri.Builder()
                    .scheme("wear")
                    .path(WearContractPaths.PATH_HUD_STATE)
                    .build()
                val buffer = Wearable.getDataClient(appContext).getDataItems(uri).await()
                try {
                    var parsed: WearHudUiState? = null
                    for (item in buffer) {
                        val json = DataMapItem.fromDataItem(item).dataMap.getString(WearContractPaths.DATA_KEY_JSON)
                        if (!json.isNullOrBlank()) {
                            parsed = WearHudUiState.fromJsonString(json, phoneConnected = hasPhone)
                        }
                    }
                    if (parsed != null) {
                        updateFromRemote(parsed)
                    } else {
                        _uiState.update { it.copy(phoneConnected = hasPhone) }
                    }
                } finally {
                    buffer.release()
                }
            }
        }
    }

    private fun startLocalMuteCountdown() {
        muteCountdownJob?.cancel()
        muteCountdownJob = scope.launch {
            while (true) {
                val now = System.currentTimeMillis()
                val remainingMs = optimisticMuteUntilMs - now
                if (remainingMs <= 0L) {
                    optimisticMutedAlertId = null
                    optimisticMuteUntilMs = 0L
                    _uiState.update { it.copy(isMuted = false, muteRemainingSec = 0) }
                    break
                }
                val sec = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                _uiState.update { state ->
                    if (state.isMuted) state.copy(muteRemainingSec = sec) else state
                }
                delay(1000L)
            }
        }
    }

    private suspend fun sendMessageToPhoneNodes(context: Context, path: String, payload: ByteArray) {
        runCatching {
            val nodes = Wearable.getNodeClient(context).connectedNodes.await()
            val messageClient = Wearable.getMessageClient(context)
            nodes.forEach { node ->
                runCatching {
                    messageClient.sendMessage(node.id, path, payload).await()
                }
            }
        }
    }

    internal fun resetForTesting() {
        muteCountdownJob?.cancel()
        muteCountdownJob = null
        optimisticMutedAlertId = null
        optimisticMuteUntilMs = 0L
        _uiState.value = WearHudUiState()
    }
}
