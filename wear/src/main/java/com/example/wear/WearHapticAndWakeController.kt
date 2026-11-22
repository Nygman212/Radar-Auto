package com.example.wear

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status

/**
 * Distinct band-specific vibration waveforms, brief screen wake on urgent alerts,
 * and Wear OS Ongoing Activity management for quick return from the watch face.
 */
object WearHapticAndWakeController {
    private const val ONGOING_CHANNEL_ID = "radar_hud_wear_ongoing"
    private const val ONGOING_NOTIFICATION_ID = 5201
    private const val WAKE_LOCK_TIMEOUT_MS = 4_000L

    fun vibrationPatternFor(severity: WearAlertSeverity): LongArray = when (severity) {
        WearAlertSeverity.CRITICAL_KA_LASER -> longArrayOf(0L, 140L, 70L, 140L, 70L, 220L)
        WearAlertSeverity.WARNING_K_POLICE -> longArrayOf(0L, 110L, 80L, 130L)
        WearAlertSeverity.INFO_CAMERA_HAZARD -> longArrayOf(0L, 90L)
        WearAlertSeverity.NONE -> longArrayOf()
    }

    fun vibrateForSeverity(context: Context, severity: WearAlertSeverity) {
        val pattern = vibrationPatternFor(severity)
        if (pattern.isEmpty()) return
        runCatching {
            val vibrator = resolveVibrator(context) ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }

    fun cancelVibration(context: Context) {
        runCatching {
            resolveVibrator(context)?.cancel()
        }
    }

    @Suppress("DEPRECATION")
    fun wakeScreenBriefly(context: Context) {
        runCatching {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val flags = PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP
            val wakeLock = powerManager.newWakeLock(flags, "RadarHUDWear:AlertWake")
            wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    fun updateOngoingActivity(context: Context, state: WearHudUiState) {
        if (!state.serviceRunning) {
            clearOngoingActivity(context)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        runCatching {
            ensureOngoingChannel(context)
            val touchIntent = PendingIntent.getActivity(
                context,
                ONGOING_NOTIFICATION_ID,
                Intent(context, WearMainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val statusText = when {
                state.hasUnmutedActiveAlert -> state.alertTitle.ifBlank { "ALERT" }
                state.isNavigating -> "${state.speedMph} MPH • ${WearHudUiState.formatCountdownDistance(state.turnDistanceMeters)}"
                else -> "${state.speedMph} MPH"
            }

            val builder = NotificationCompat.Builder(context, ONGOING_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_watch_radar)
                .setContentTitle(context.getString(R.string.wear_ongoing_title))
                .setContentText(statusText)
                .setOngoing(true)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(touchIntent)

            val ongoingStatus = Status.Builder()
                .addTemplate(statusText)
                .build()

            val ongoingActivity = OngoingActivity.Builder(context, ONGOING_NOTIFICATION_ID, builder)
                .setStaticIcon(R.drawable.ic_watch_radar)
                .setTouchIntent(touchIntent)
                .setStatus(ongoingStatus)
                .build()
            ongoingActivity.apply(context)

            NotificationManagerCompat.from(context).notify(ONGOING_NOTIFICATION_ID, builder.build())
        }
    }

    fun clearOngoingActivity(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(ONGOING_NOTIFICATION_ID)
        }
    }

    private fun ensureOngoingChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(ONGOING_CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                ONGOING_CHANNEL_ID,
                context.getString(R.string.wear_ongoing_title),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.wear_ongoing_text)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveVibrator(context: Context): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }
}
