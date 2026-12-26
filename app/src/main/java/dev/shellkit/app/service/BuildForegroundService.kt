package dev.shellkit.app.service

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
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE, ACTION_START -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "ShellKit Build"
                val text = intent.getStringExtra(EXTRA_TEXT) ?: "Working..."
                val step = intent.getIntExtra(EXTRA_STEP, 0)
                val total = intent.getIntExtra(EXTRA_TOTAL, 6)
                val notif = NotificationHelper.buildProgressNotification(this, title, text, step, total)
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NotificationHelper.NOTIF_ID_PROGRESS, notif, type)
            }
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val ACTION_START = "dev.shellkit.action.START"
        private const val ACTION_UPDATE = "dev.shellkit.action.UPDATE"
        private const val ACTION_STOP = "dev.shellkit.action.STOP"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_TEXT = "extra_text"
        private const val EXTRA_STEP = "extra_step"
        private const val EXTRA_TOTAL = "extra_total"

        fun updateProgress(context: Context, title: String, text: String, step: Int, total: Int) {
            val intent = Intent(context, BuildForegroundService::class.java).apply {
                action = if (step == 0) ACTION_START else ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_STEP, step)
                putExtra(EXTRA_TOTAL, total)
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
            runCatching {
                context.stopService(Intent(context, BuildForegroundService::class.java))
            }
        }
    }
}
