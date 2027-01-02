package dev.shellkit.app.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat

class BuildForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                isServiceRunning = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE, ACTION_START -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "ShellKit Build"
                val text = intent.getStringExtra(EXTRA_TEXT) ?: "Working..."
                val step = intent.getIntExtra(EXTRA_STEP, 0)
                val total = intent.getIntExtra(EXTRA_TOTAL, 100)
                val subText = intent.getStringExtra(EXTRA_SUBTEXT)
                val expanded = intent.getStringArrayListExtra(EXTRA_LINES) ?: emptyList()
                val notif = NotificationHelper.buildProgressNotification(
                    context = this,
                    title = title,
                    stepText = text,
                    stepIndex = step,
                    totalSteps = total,
                    subText = subText,
                    expandedLines = expanded,
                )
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NotificationHelper.NOTIF_ID_PROGRESS, notif, type)
                isServiceRunning = true
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isServiceRunning = false
        super.onDestroy()
    }

    companion object {
        private const val ACTION_START = "dev.shellkit.action.START"
        private const val ACTION_UPDATE = "dev.shellkit.action.UPDATE"
        private const val ACTION_STOP = "dev.shellkit.action.STOP"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_TEXT = "extra_text"
        private const val EXTRA_STEP = "extra_step"
        private const val EXTRA_TOTAL = "extra_total"
        private const val EXTRA_SUBTEXT = "extra_subtext"
        private const val EXTRA_LINES = "extra_lines"

        @Volatile
        private var isServiceRunning: Boolean = false

        fun updateProgress(
            context: Context,
            title: String,
            text: String,
            step: Int,
            total: Int,
            subText: String? = null,
            expandedLines: List<String> = emptyList(),
        ) {
            if (isServiceRunning) {
                runCatching {
                    val notif = NotificationHelper.buildProgressNotification(
                        context = context,
                        title = title,
                        stepText = text,
                        stepIndex = step,
                        totalSteps = total,
                        subText = subText,
                        expandedLines = expandedLines,
                    )
                    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    manager.notify(NotificationHelper.NOTIF_ID_PROGRESS, notif)
                }
                return
            }
            val intent = Intent(context, BuildForegroundService::class.java).apply {
                action = if (step == 0) ACTION_START else ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_STEP, step)
                putExtra(EXTRA_TOTAL, total)
                if (!subText.isNullOrBlank()) putExtra(EXTRA_SUBTEXT, subText)
                if (expandedLines.isNotEmpty()) putStringArrayListExtra(EXTRA_LINES, ArrayList(expandedLines.takeLast(3)))
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            isServiceRunning = false
            runCatching {
                context.stopService(Intent(context, BuildForegroundService::class.java))
            }
        }
    }
}
