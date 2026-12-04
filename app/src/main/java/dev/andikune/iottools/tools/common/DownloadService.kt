package dev.andikune.iottools.tools.common

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.andikune.iottools.MainActivity

/**
 * Keeps active file transfers in a foreground service while the UI is backgrounded.
 * The actual transfer engines remain in their existing download managers.
 */
class DownloadService : Service() {
    private var activeTasks = 0
    private var currentTitle = "Unduhan IO Tools"
    private var currentMessage = "Menyiapkan unduhan..."
    private var downloadWakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                activeTasks += 1
                acquireDownloadWakeLock()
                currentTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Unduhan IO Tools" }
                currentMessage = "Unduhan berjalan di latar belakang"
                startForeground(NOTIFICATION_ID, buildNotification(currentTitle, currentMessage, null))
            }
            ACTION_UPDATE -> {
                currentTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { currentTitle }
                currentMessage = intent.getStringExtra(EXTRA_MESSAGE).orEmpty().ifBlank { currentMessage }
                val progress = intent.getIntExtra(EXTRA_PROGRESS, -1).takeIf { it in 0..100 }
                if (activeTasks > 0) {
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIFICATION_ID, buildNotification(currentTitle, currentMessage, progress))
                }
            }
            ACTION_STOP -> {
                activeTasks = (activeTasks - 1).coerceAtLeast(0)
                if (activeTasks == 0) {
                    releaseDownloadWakeLock()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseDownloadWakeLock()
        super.onDestroy()
    }

    private fun acquireDownloadWakeLock() {
        if (downloadWakeLock?.isHeld == true) return
        val powerManager = getSystemService(PowerManager::class.java)
        downloadWakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "IO-Tools:DownloadService"
        ).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseDownloadWakeLock() {
        downloadWakeLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        downloadWakeLock = null
    }

    private fun buildNotification(title: String, message: String, progress: Int?): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (progress == null) builder.setProgress(0, 0, true)
        else builder.setProgress(100, progress, false)
        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Unduhan IO Tools",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Menampilkan status unduhan yang berjalan di latar belakang"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL_ID = "io_tools_downloads"
        private const val NOTIFICATION_ID = 1407
        private const val ACTION_START = "dev.andikune.iottools.download.START"
        private const val ACTION_UPDATE = "dev.andikune.iottools.download.UPDATE"
        private const val ACTION_STOP = "dev.andikune.iottools.download.STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_MESSAGE = "message"
        private const val EXTRA_PROGRESS = "progress"

        fun start(context: Context, title: String) {
            val intent = Intent(context, DownloadService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_TITLE, title)
            ContextCompat.startForegroundService(context, intent)
        }

        fun update(context: Context, title: String, message: String, progress: Int? = null) {
            runCatching {
                val intent = Intent(context, DownloadService::class.java)
                    .setAction(ACTION_UPDATE)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_MESSAGE, message)
                    .putExtra(EXTRA_PROGRESS, progress ?: -1)
                context.startService(intent)
            }
        }

        fun finish(context: Context) {
            runCatching {
                context.startService(Intent(context, DownloadService::class.java).setAction(ACTION_STOP))
            }
        }
    }
}
