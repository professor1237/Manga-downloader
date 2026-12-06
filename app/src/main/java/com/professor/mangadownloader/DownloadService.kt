package com.professor.mangadownloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat

class DownloadService : Service() {
    companion object {
        const val ACTION_START = "com.professor.mangadownloader.START"
        const val ACTION_PROGRESS = "com.professor.mangadownloader.PROGRESS"
        const val ACTION_FINISH = "com.professor.mangadownloader.FINISH"
        const val EXTRA_TITLE = "title"
        const val EXTRA_PROGRESS = "progress"
        private const val CHANNEL_ID = "manga_downloads"
        private const val NOTIFICATION_ID = 41
    }

    private val handler = Handler(Looper.getMainLooper())
    private var finishRunnable: Runnable? = null
    private var currentTitle = "Preparing manga download"

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                finishRunnable?.let(handler::removeCallbacks)
                currentTitle = intent.getStringExtra(EXTRA_TITLE)?.take(120) ?: "Downloading manga"
                startForeground(NOTIFICATION_ID, notification(currentTitle, 0, true))
            }
            ACTION_PROGRESS -> {
                val progress = intent.getIntExtra(EXTRA_PROGRESS, -1)
                intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }?.let { currentTitle = it.take(120) }
                val manager = getSystemService(NotificationManager::class.java)
                manager.notify(NOTIFICATION_ID, notification(currentTitle, progress.coerceIn(0, 100), progress < 0))
            }
            ACTION_FINISH -> {
                finishRunnable?.let(handler::removeCallbacks)
                finishRunnable = Runnable {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                handler.postDelayed(finishRunnable!!, 5000)
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(title: String, progress: Int, indeterminate: Boolean): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Manga Downloader+")
            .setContentText(title)
            .setProgress(100, progress, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Manga downloads", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        finishRunnable?.let(handler::removeCallbacks)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
