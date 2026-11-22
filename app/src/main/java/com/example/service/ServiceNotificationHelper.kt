package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.car.app.notification.CarAppExtender
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.wear.WearAlertSeverity
import com.example.wear.WearHudSnapshot

/**
 * Manages the ongoing RadarHUD foreground notification channel, action buttons,
 * Android Auto CarAppExtender turn summaries, and update throttling.
 */
internal class ServiceNotificationHelper(
    private val context: Context
) {
    private var lastNavNotificationKey: String? = null

    fun createNotificationChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            RadarForegroundService.CHANNEL_ID,
            "RadarHUD Telemetry",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps Uniden R8 BLE, SABRE alerts, and Android Auto navigation active"
        }
        manager.createNotificationChannel(channel)

        val wearChannel = NotificationChannel(
            WEAR_ALERT_CHANNEL_ID,
            "Google Watch Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Bridged flashing radar, police, and turn alerts for Wear OS watches"
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 140L, 80L, 140L)
        }
        manager.createNotificationChannel(wearChannel)
    }

    fun updateNavigationNotification(step: NavStepPreview?) {
        if (!RadarAppState.serviceRunning.value) return
        val activeDest = RadarAppState.activeDestination.value
        val key = if (activeDest != null && step != null) {
            "${activeDest.placeId}|${step.roadName}|${step.instruction}|${step.distanceMeters / 30}"
        } else {
            "CRUISE"
        }
        if (key == lastNavNotificationKey) return
        lastNavNotificationKey = key

        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val contentText = if (activeDest != null && step != null) {
            val roadPart = step.roadName.takeIf { it.isNotBlank() }?.let { "$it • " }.orEmpty()
            "$roadPart${step.instruction}"
        } else {
            "Uniden R8 BLE, SABRE corridor & GPS active"
        }
        val title = if (activeDest != null && step != null) {
            val dist = com.example.auto.TurnManeuverHudView.formatCountdownDistance(step.distanceMeters)
            "$dist • ${step.roadName.ifBlank { activeDest.name }}"
        } else {
            "RadarHUD Active"
        }
        runCatching {
            manager.notify(
                RadarForegroundService.NOTIFICATION_ID,
                buildNotification(
                    contentText = contentText,
                    title = title,
                    isNavigating = activeDest != null && step != null
                )
            )
        }
    }

    fun buildNotification(
        contentText: String,
        title: String = "RadarHUD Active",
        isNavigating: Boolean = false
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val muteIntent = PendingIntent.getService(
            context,
            1,
            Intent(context, RadarForegroundService::class.java).apply {
                action = RadarForegroundService.ACTION_MUTE_R8
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            context,
            2,
            Intent(context, RadarForegroundService::class.java).apply {
                action = RadarForegroundService.ACTION_STOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(context, RadarForegroundService.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_radar_telemetry)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openAppIntent)
            .addAction(0, "Mute R8", muteIntent)
            .addAction(0, "Stop", stopIntent)

        if (isNavigating) {
            builder
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .extend(
                    CarAppExtender.Builder()
                        .setContentTitle(title)
                        .setContentText(contentText)
                        .setImportance(NotificationManager.IMPORTANCE_LOW)
                        .build()
                )
        }

        return builder.build()
    }

    fun postWearBridgedAlert(snapshot: WearHudSnapshot) {
        if (!snapshot.hasUnmutedActiveAlert) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val notification = buildWearBridgedAlertNotification(snapshot)
        runCatching {
            manager.notify(WEAR_ALERT_NOTIFICATION_ID, notification)
        }
    }

    internal fun buildWearBridgedAlertNotification(snapshot: WearHudSnapshot): Notification {
        val mutePendingIntent = PendingIntent.getService(
            context,
            30,
            Intent(context, RadarForegroundService::class.java).apply {
                action = RadarForegroundService.ACTION_MUTE_WEAR_ALERT
                putExtra(RadarForegroundService.EXTRA_WEAR_ALERT_ID, snapshot.alertId)
                putExtra(RadarForegroundService.EXTRA_WEAR_ALERT_IS_RADAR, snapshot.alertIsRadar)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openAppIntent = PendingIntent.getActivity(
            context,
            31,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val speedContext = "${snapshot.speedMph} mph" +
            (snapshot.speedLimitMph?.let { " / LIM $it" }.orEmpty())
        val turnContext = if (snapshot.isNavigating && snapshot.turnRoadName.isNotBlank()) {
            " • Next: ${snapshot.turnRoadName}"
        } else {
            ""
        }
        val title = snapshot.alertTitle.ifBlank { "RadarHUD Alert" }
        val body = buildString {
            if (snapshot.alertSubtitle.isNotBlank()) {
                append(snapshot.alertSubtitle)
                append(" • ")
            }
            append(speedContext)
            append(turnContext)
        }
        val vibration = when (snapshot.alertSeverity) {
            WearAlertSeverity.CRITICAL_KA_LASER -> longArrayOf(0L, 140L, 70L, 140L, 70L, 220L)
            WearAlertSeverity.WARNING_K_POLICE -> longArrayOf(0L, 110L, 80L, 130L)
            WearAlertSeverity.INFO_CAMERA_HAZARD -> longArrayOf(0L, 90L)
            WearAlertSeverity.NONE -> longArrayOf(0L)
        }

        val muteAction = NotificationCompat.Action.Builder(
            R.drawable.ic_radar_telemetry,
            "Mute 30s",
            mutePendingIntent
        ).build()

        return NotificationCompat.Builder(context, WEAR_ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_radar_telemetry)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setTimeoutAfter(15_000L)
            .setVibrate(vibration)
            .setContentIntent(openAppIntent)
            .addAction(muteAction)
            .extend(
                NotificationCompat.WearableExtender()
                    .addAction(muteAction)
                    .setContentAction(0)
            )
            .build()
    }

    fun cancelWearBridgedAlert() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(WEAR_ALERT_NOTIFICATION_ID) }
    }

    companion object {
        const val WEAR_ALERT_CHANNEL_ID = "radar_hud_wear_alerts"
        const val WEAR_ALERT_NOTIFICATION_ID = 4209
    }
}
