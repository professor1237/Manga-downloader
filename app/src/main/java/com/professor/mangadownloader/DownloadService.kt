package com.professor.mangadownloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.app.DownloadManager
import android.net.Uri
import androidx.core.app.NotificationCompat

class DownloadService : Service() {
    companion object {
        const val ACTION_ENQUEUE = "com.professor.mangadownloader.ENQUEUE"
        const val EXTRA_URL = "url"
        const val EXTRA_NAME = "name"
        const val EXTRA_REFERER = "referer"
        const val EXTRA_COOKIE = "cookie"
        private const val CHANNEL_ID = "manga_downloads"
        private const val NOTIFICATION_ID = 41
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, notification("Ready for downloads", 0, false))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ENQUEUE) {
            val url = intent.getStringExtra(EXTRA_URL).orEmpty()
            val name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "manga-image" }
            if (url.startsWith("https://") || url.startsWith("http://")) {
                enqueue(url, name, intent.getStringExtra(EXTRA_REFERER).orEmpty(), intent.getStringExtra(EXTRA_COOKIE).orEmpty())
            }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun enqueue(url: String, name: String, referer: String, cookie: String) {
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setDescription("Manga download")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(this, "MangaDownloader", name)
        if (referer.isNotBlank()) request.addRequestHeader("Referer", referer)
        if (cookie.isNotBlank()) request.addRequestHeader("Cookie", cookie)
        val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        manager.enqueue(request)
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, notification("Download queued: $name", 0, false))
    }

    private fun notification(message: String, progress: Int, indeterminate: Boolean): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Manga Downloader+")
            .setContentText(message)
            .setProgress(100, progress, indeterminate)
            .setOngoing(indeterminate)
            .setOnlyAlertOnce(true)
            .build()

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Manga downloads", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
