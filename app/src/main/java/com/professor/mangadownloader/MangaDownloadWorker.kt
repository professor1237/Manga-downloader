package com.professor.mangadownloader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.provider.MediaStore
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MangaDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object { private const val CHANNEL = "manga_native_downloads"; private const val NOTIFICATION = 704; private const val MAX_IMAGE_BYTES = 33554432 }
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString("jobId") ?: return@withContext Result.failure()
        val jobFile = java.io.File(applicationContext.filesDir, "background_jobs/" + id + ".json")
        if (!jobFile.isFile) return@withContext Result.failure()
        try {
            val job = JSONObject(jobFile.readText()); val mode = job.optInt("mode", 1)
            val chapters = job.getJSONArray("chapters")
            val total = (0 until chapters.length()).sumOf { chapters.getJSONObject(it).getJSONArray("urls").length() }
            require(total > 0) { "No images in selected chapters" }
            setForeground(foreground("Preparing " + total + " pages", 0, total))
            var done = 0
            val merged = if (mode == 1) PdfDocument() else null
            try {
                for (ci in 0 until chapters.length()) {
                    if (isStopped) throw InterruptedException()
                    val chapter = chapters.getJSONObject(ci)
                    val title = safeName(chapter.optString("title", "Chapter " + (ci + 1)))
                    val referrer = chapter.optString("referrer"); val urls = chapter.getJSONArray("urls")
                    val zipBytes = if (mode == 2) ByteArrayOutputStream() else null
                    val zip = zipBytes?.let { ZipOutputStream(it) }
                    val chapterPdf = if (mode == 3) PdfDocument() else null
                    try {
                        for (pi in 0 until urls.length()) {
                            if (isStopped) throw InterruptedException()
                            val bytes = fetch(urls.getString(pi), referrer, job.optString("userAgent"))
                            if (mode == 2) {
                                val png = bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()
                                val ext = if (png) "png" else "jpg"
                                val digits = urls.length().toString().length
                                zip!!.putNextEntry(ZipEntry(title + "/" + (pi + 1).toString().padStart(digits, '0') + "." + ext))
                                zip.write(bytes); zip.closeEntry()
                            } else {
                                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("Could not decode image in " + title)
                                try { addPdfPage(if (mode == 1) merged!! else chapterPdf!!, bitmap, done + 1) }
                                finally { bitmap.recycle() }
                            }
                            done++
                            setForeground(foreground("Downloading " + title + " (" + done + "/" + total + ")", done, total))
                        }
                    } finally { zip?.close() }
                    if (mode == 2) save(title + ".zip", "application/zip", zipBytes!!.toByteArray())
                    if (mode == 3) { savePdf(title + ".pdf", chapterPdf!!); chapterPdf.close() }
                }
                if (mode == 1) savePdf("Manga-Collection.pdf", merged!!)
            } finally { merged?.close() }
            jobFile.delete()
            manager().notify(NOTIFICATION + 1, NotificationCompat.Builder(applicationContext, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("Manga Downloader+")
                .setContentText("Background download completed").setAutoCancel(true).build())
            Result.success()
        } catch (e: InterruptedException) { jobFile.delete(); Result.failure() }
        catch (e: Exception) {
            manager().notify(NOTIFICATION + 1, NotificationCompat.Builder(applicationContext, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_error).setContentTitle("Manga download failed")
                .setContentText(e.message?.take(120) ?: "Please retry").setAutoCancel(true).build())
            Result.failure()
        }
    }
    private fun addPdfPage(doc: PdfDocument, bitmap: android.graphics.Bitmap, number: Int) {
        val w = 1000; val h = (bitmap.height.toDouble() * w / bitmap.width).toInt().coerceIn(1, 14000)
        val page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, number).create())
        page.canvas.drawBitmap(bitmap, null, Rect(0, 0, w, h), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        doc.finishPage(page)
    }
    private fun savePdf(name: String, doc: PdfDocument) { val out = ByteArrayOutputStream(); doc.writeTo(out); save(name, "application/pdf", out.toByteArray()) }
    private fun save(name: String, mime: String, bytes: ByteArray) {
        val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, mime); put(MediaStore.Downloads.RELATIVE_PATH, "Download/Manga Downloader"); put(MediaStore.Downloads.IS_PENDING, 1) }
        val uri = applicationContext.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create " + name)
        try {
            applicationContext.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Could not write " + name)
            applicationContext.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { applicationContext.contentResolver.delete(uri, null, null); throw e }
    }
    private fun fetch(raw: String, referrer: String, agent: String): ByteArray {
        var target = URL(raw)
        require(target.protocol == "https" && target.userInfo == null && URL(referrer).protocol == "https") { "Only HTTPS images are allowed" }
        for (redirect in 0..5) {
            val c = (target.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false; connectTimeout = 20000; readTimeout = 30000
                setRequestProperty("User-Agent", agent); setRequestProperty("Referer", referrer)
                CookieManager.getInstance().getCookie(target.toString())?.let { setRequestProperty("Cookie", it) }
            }
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    if (redirect == 5) error("Too many redirects")
                    target = URL(target, c.getHeaderField("Location") ?: error("Missing redirect location"))
                    require(target.protocol == "https" && target.userInfo == null) { "Unsafe redirect" }; continue
                }
                if (code !in 200..299) error("Image server returned HTTP " + code)
                val out = ByteArrayOutputStream(); c.inputStream.use { input ->
                    val buffer = ByteArray(16384)
                    while (true) { val n = input.read(buffer); if (n < 0) break; if (out.size() + n > MAX_IMAGE_BYTES) error("Image exceeds 32 MB"); out.write(buffer, 0, n) }
                }; return out.toByteArray()
            } finally { c.disconnect() }
        }
        error("Image download failed")
    }
    private fun foreground(text: String, progress: Int, total: Int): ForegroundInfo {
        val mgr = manager()
        if (Build.VERSION.SDK_INT >= 26) mgr.createNotificationChannel(NotificationChannel(CHANNEL, "Background manga downloads", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Manga Downloader+").setContentText(text).setProgress(total, progress, false)
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_PROGRESS).build()
        return ForegroundInfo(NOTIFICATION, n)
    }
    private fun manager() = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun safeName(s: String) = s.replace(Regex("[^a-zA-Z0-9._ -]"), "_").take(80).ifBlank { "Chapter" }
}
