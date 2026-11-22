package com.example.wear

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.ambient.AmbientLifecycleObserver

/**
 * Main Wear OS entry point hosting the always-on OLED driving HUD, flashing radar/road alerts,
 * tap-to-mute 30s interaction, and live Wearable Data Layer synchronization with the phone.
 */
class WearMainActivity : ComponentActivity() {

    private var isAmbientMode by mutableStateOf(false)
    private var ambientNowMs by mutableLongStateOf(System.currentTimeMillis())

    private val ambientCallback = object : AmbientLifecycleObserver.AmbientLifecycleCallback {
        override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
            isAmbientMode = true
            ambientNowMs = System.currentTimeMillis()
        }

        override fun onUpdateAmbient() {
            ambientNowMs = System.currentTimeMillis()
        }

        override fun onExitAmbient() {
            isAmbientMode = false
            ambientNowMs = System.currentTimeMillis()
        }
    }

    private lateinit var ambientObserver: AmbientLifecycleObserver

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                WearHapticAndWakeController.updateOngoingActivity(
                    applicationContext,
                    WearHudRepository.uiState.value
                )
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)

        ambientObserver = AmbientLifecycleObserver(this, ambientCallback)
        lifecycle.addObserver(ambientObserver)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            val state by WearHudRepository.uiState.collectAsStateWithLifecycle()
            var lastVibratedKey by remember { mutableStateOf<String?>(null) }

            // Wake screen bright automatically during active unmuted alerts, allow dimmed ambient when quiet
            DisposableEffect(state.hasUnmutedActiveAlert) {
                if (state.hasUnmutedActiveAlert) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            // Trigger band-specific vibration if an unmuted alert arrives while watch HUD is open
            LaunchedEffect(state.alertId, state.alertSeverity, state.hasUnmutedActiveAlert) {
                if (state.hasUnmutedActiveAlert) {
                    val key = "${state.alertId}:${state.alertSeverity.name}"
                    if (key != lastVibratedKey) {
                        lastVibratedKey = key
                        WearHapticAndWakeController.vibrateForSeverity(this@WearMainActivity, state.alertSeverity)
                    }
                } else {
                    lastVibratedKey = null
                }
            }

            // Keep OngoingActivity status synced so driver can jump back from watch face in one tap
            LaunchedEffect(state.serviceRunning, state.hasUnmutedActiveAlert, state.isNavigating, state.speedMph) {
                WearHapticAndWakeController.updateOngoingActivity(this@WearMainActivity, state)
            }

            WearHudApp(
                state = state,
                isAmbient = isAmbientMode,
                onTapToMute30s = { WearHudRepository.requestMute30Seconds(this@WearMainActivity) },
                nowMs = if (isAmbientMode) ambientNowMs else System.currentTimeMillis()
            )
        }
    }

    override fun onStart() {
        super.onStart()
        WearHudRepository.loadInitialSnapshot(this)
    }

    override fun onResume() {
        super.onResume()
        WearHudRepository.sendWatchPresence(this, isForeground = true)
    }

    override fun onPause() {
        WearHudRepository.sendWatchPresence(this, isForeground = false)
        super.onPause()
    }
}
