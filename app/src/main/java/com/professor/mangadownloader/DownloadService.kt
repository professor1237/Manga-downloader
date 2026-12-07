package com.professor.mangadownloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

class DownloadService : Service() {
    companion object {
        const val ACTION_START = "com.professor.mangadownloader.START"
        const val ACTION_PROGRESS = "com.professor.mangadownloader.PROGRESS"
        const val ACTION_FINISH = "com.professor.mangadownloader.FINISH"
        const val EXTRA_TITLE = "title"
        const val EXTRA_PROGRESS = "progress"
        private const val CHANNEL_ID = "manga_downloads_v2"
        private const val NOTIFICATION_ID = 41
    }

    private var currentTitle = "Preparing manga download"
    private var activeDownloads = 0
    private var foregroundStarted = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                activeDownloads++
                currentTitle = intent.getStringExtra(EXTRA_TITLE)?.take(120) ?: "Downloading manga"
                ensureForeground(0, true)
                acquireWakeLock()
            }
            ACTION_PROGRESS -> {
                if (activeDownloads == 0) activeDownloads = 1
                acquireWakeLock()
                intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }?.let { currentTitle = it.take(160) }
                val progress = intent.getIntExtra(EXTRA_PROGRESS, -1)
                ensureForeground(progress.coerceIn(0, 100), progress < 0)
            }
            ACTION_FINISH -> {
                activeDownloads = (activeDownloads - 1).coerceAtLeast(0)
                if (activeDownloads > 0) {
                    currentTitle = "$activeDownloads downloads still running"
                    ensureForeground(0, true)
                    return START_STICKY
                }
                releaseWakeLock()
                if (foregroundStarted) {
                    val manager = getSystemService(NotificationManager::class.java)
                    manager.notify(NOTIFICATION_ID, completedNotification())
                    stopForeground(STOP_FOREGROUND_DETACH)
                    // A start command already queued behind this one must call
                    // startForeground() again, not just notify().
                    foregroundStarted = false
                }
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            null -> {
                // Android recreated the service after process reclamation. The WebView
                // session itself cannot be reconstructed safely, so report interruption.
                activeDownloads = 0
                currentTitle = "Download interrupted — reopen the app to retry"
                ensureForeground(0, true)
                releaseWakeLock()
                // Replace the ongoing progress notification so it can be dismissed.
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, completedNotification(currentTitle))
                stopForeground(STOP_FOREGROUND_DETACH)
                foregroundStarted = false
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            else -> return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun ensureForeground(progress: Int, indeterminate: Boolean) {
        val notification = notification(currentTitle, progress, indeterminate)
        if (!foregroundStarted) {
            // targetSdk 35: the 2-arg startForeground throws MissingForegroundServiceTypeException.
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
            foregroundStarted = true
        } else {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun notification(title: String, progress: Int, indeterminate: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Manga Downloader+")
            .setContentText(title)
            .setContentIntent(pending)
            .setProgress(100, progress, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun completedNotification(text: String = "Download finished"): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Manga Downloader+")
            .setContentText(text)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val manager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:manga-download").apply {
            setReferenceCounted(false)
            acquire(3 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) { }
        wakeLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Manga download progress", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows active manga download progress and completion"
                setShowBadge(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    // Android 15+: dataSync foreground services have a time limit. The system calls
    // onTimeout() and the service must stop promptly or the app is killed with an error.
    override fun onTimeout(startId: Int, fgsType: Int) {
        activeDownloads = 0
        releaseWakeLock()
        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID,
            completedNotification("Download paused by Android's time limit — reopen the app to continue")
        )
        stopForeground(STOP_FOREGROUND_DETACH)
        foregroundStarted = false
        stopSelf()
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
