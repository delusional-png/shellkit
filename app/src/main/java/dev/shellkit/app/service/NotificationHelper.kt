package dev.shellkit.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import dev.shellkit.app.MainActivity

object NotificationHelper {
    const val CHANNEL_PROGRESS = "shellkit_progress"
    const val CHANNEL_ALERTS = "shellkit_alerts"
    const val NOTIF_ID_PROGRESS = 1001
    const val NOTIF_ID_RESULT = 1002

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val progress = NotificationChannel(
            CHANNEL_PROGRESS,
            "Build Progress",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Ongoing game profile extraction progress"
            setSound(null, null)
        }
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "Build Completion & Alerts",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Notifications when a profile extraction finishes or needs attention"
        }
        manager.createNotificationChannel(progress)
        manager.createNotificationChannel(alerts)
    }

    fun buildProgressNotification(
        context: Context,
        title: String,
        stepText: String,
        stepIndex: Int,
        totalSteps: Int,
        subText: String? = null,
        expandedLines: List<String> = emptyList(),
    ): Notification {
        ensureChannels(context)
        val openIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val safeTotal = totalSteps.coerceAtLeast(1)
        val safeStep = stepIndex.coerceIn(0, safeTotal)
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(stepText)
            .setProgress(safeTotal, safeStep, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openIntent)
        if (!subText.isNullOrBlank()) {
            builder.setSubText(subText)
        }
        if (expandedLines.isNotEmpty() || !subText.isNullOrBlank()) {
            val body = buildString {
                append(stepText)
                if (!subText.isNullOrBlank()) {
                    append('\n')
                    append(subText)
                }
                if (expandedLines.isNotEmpty()) {
                    append('\n')
                    append(expandedLines.takeLast(3).joinToString("\n"))
                }
            }
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(body))
        }
        return builder.build()
    }

    fun showResultNotification(
        context: Context,
        title: String,
        message: String,
    ) {
        ensureChannels(context)
        val openIntent = PendingIntent.getActivity(
            context,
            1,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIF_ID_RESULT, notif)
    }
}
