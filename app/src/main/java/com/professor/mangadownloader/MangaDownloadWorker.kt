package com.professor.mangadownloader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import kotlin.random.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MangaDownloadWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {

    companion object {
        private const val CHANNEL = "manga_native_downloads"
        private const val NOTIFY = 704
        private const val MAX_IMAGE_BYTES = 32 * 1024 * 1024
        private const val PDF_PAGE_WIDTH = 1000
        private const val MAX_DECODE_PIXELS = 10_000_000L
        // One page that hits a rate limit or a dropped connection is retried on its own.
        // Failing the whole job here would hand it to WorkManager, which waits 30 s or more.
        private const val PAGE_ATTEMPTS = 4
    }

    private var activeNotificationId = NOTIFY

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString("jobId") ?: return@withContext Result.failure()
        // Each WorkManager job needs its own foreground/completion notification IDs.
        activeNotificationId = 1000 + (id.hashCode() and 0x3FFFFFFF)
        val dao = MangaDatabase.get(applicationContext).jobs()
        val record = dao.get(id) ?: return@withContext Result.failure()
        val job = JSONObject(record.payload)
        val mode = job.optInt("mode", 1)
        val chapters = job.getJSONArray("chapters")
        val total = record.totalImages.coerceAtLeast(1)
        val rateLimit = job.optJSONObject("rateLimit")
        val root = File(applicationContext.filesDir, "download-cache/$id").apply { mkdirs() }

        if (mode !in 1..3 || chapters.length() == 0) {
            dao.transitionIfActive(id, "failed", "Invalid download request")
            root.deleteRecursively()
            return@withContext Result.failure()
        }

        val failedChapters = mutableListOf<String>()
        try {
            val previousFailures = record.error?.let { org.json.JSONArray(it) }
            if (previousFailures != null) {
                for (index in 0 until previousFailures.length()) {
                    failedChapters.add(previousFailures.optString(index))
                }
            }
        } catch (_: Exception) {
            // A normal transient error message is not a serialized chapter-failure list.
        }
        try {
            if (dao.markRunning(id) == 0) return@withContext Result.failure()
            showProgress(notification("Preparing download", record.completedImages, total))
            // Reconcile durable page files after a process stop. A page may have
            // finished writing just before the last batched Room progress update.
            // Count progress from the pages that exist on disk plus the pages of chapters
            // already finished (or skipped) before this attempt. The stored counter can be
            // behind (batched writes) or ahead (cache deleted after a failure), which made
            // resumed jobs jump to "Building file" while pages were still downloading.
            val resumeChapter = if (mode == 1) 0 else record.chapterIndex.coerceIn(0, chapters.length())
            var finishedPages = 0
            for (index in 0 until resumeChapter) {
                finishedPages += chapters.getJSONObject(index).optJSONArray("urls")?.length() ?: 0
            }
            var done = (finishedPages + root.walkTopDown().count { it.isFile && it.extension == "img" })
                .coerceAtMost(total)

            if (mode == 1) {
                // A combined PDF needs all chapters before it can be finalized.
                for (chapterIndex in 0 until chapters.length()) {
                    done = downloadChapter(
                        id, chapters, chapterIndex, root, job.optString("userAgent"), rateLimit,
                        record, done, total
                    )
                }
                active()
                val output = File(root, "combined.tmp")
                showProgress(notification("Building PDF…", done, total))
                makePdf(chapters, root, output, null)
                publish(output, "Manga-Collection.pdf", "application/pdf")
            } else {
                // Separate PDFs and chapter ZIPs are finalized one chapter at a time.
                // Completed chapters are published and their image cache is deleted
                // before the next chapter starts, keeping disk and memory use bounded.
                val firstChapter = record.chapterIndex.coerceIn(0, chapters.length())
                for (chapterIndex in firstChapter until chapters.length()) {
                    active()
                    val chapter = chapters.getJSONObject(chapterIndex)
                    val title = safe(chapter.optString("title", "Chapter ${chapterIndex + 1}"))
                    val chapterFolder = File(root, chapterIndex.toString())
                    val output = File(root, "$chapterIndex.tmp")
                    var chapterSucceeded = false
                    val failurePrefix = "Chapter ${chapterIndex + 1} ($title):"
                    try {
                        done = downloadChapter(
                            id, chapters, chapterIndex, root, job.optString("userAgent"), rateLimit,
                        record, done, total
                        )

                        active()
                        if (mode == 2) {
                            makeZip(chapter, chapterFolder, output)
                            publish(output, "$title.zip", "application/zip")
                        } else {
                            makePdf(null, root, output, chapterIndex)
                            publish(output, "$title.pdf", "application/pdf")
                        }
                        chapterSucceeded = true

                        showProgress(notification("Saved $title (${chapterIndex + 1}/${chapters.length()} chapters)", done, total))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: IOException) {
                        throw error
                    } catch (error: Exception) {
                        // A bad/blocked page should fail only its own separate file.
                        // Continue with later chapters instead of abandoning the batch.
                        failedChapters.removeAll { it.startsWith(failurePrefix) }
                        failedChapters.add("$failurePrefix ${error.message ?: "chapter failed"}")
                        dao.setErrorIfActive(id, org.json.JSONArray(failedChapters).toString())
                        // Persist skipped chapter details before continuing; a process
                        // restart must not report an incomplete batch as successful.
                        // downloadChapter checkpoints pages as they arrive; reload that
                        // count because an exception prevents its updated return value.
                        done = MangaDatabase.get(applicationContext).jobs().get(id)?.completedImages ?: done
                        showProgress(notification("Skipped $title — chapter error", done, total))
                    } finally {
                        output.delete()
                    }

                    // If a retry succeeds after a previous attempt skipped this chapter,
                    // remove that stale failure entry before recording the checkpoint.
                    if (chapterSucceeded) {
                        failedChapters.removeAll { it.startsWith(failurePrefix) }
                        dao.setErrorIfActive(
                            id,
                            if (failedChapters.isEmpty()) null else org.json.JSONArray(failedChapters).toString()
                        )
                    }
                    // Persist success or skip before removing this chapter's cached pages.
                    dao.checkpoint(id, chapterIndex + 1, 0, done)
                    chapterFolder.deleteRecursively()
                }
            }

            val failureSummary = if (failedChapters.isEmpty()) null else
                org.json.JSONArray(failedChapters).toString()
            // transitionIfActive returns 0 when the user paused/cancelled meanwhile.
            val finished = dao.transitionIfActive(
                id,
                if (failedChapters.isEmpty()) "completed" else "completed_with_errors",
                failureSummary
            )
            root.deleteRecursively()
            if (finished > 0) manager().notify(
                activeNotificationId + 1,
                NotificationCompat.Builder(applicationContext, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Manga Downloader+")
                    .setContentText(
                        if (failedChapters.isEmpty()) "Download completed"
                        else "Finished with ${failedChapters.size} chapter(s) skipped"
                    )
                    .setAutoCancel(true)
                    .build()
            )
            Result.success()
        } catch (error: CancellationException) {
            // Keep checkpoints and cached pages so WorkManager/user recovery can resume.
            throw error
        } catch (error: IOException) {
            if (runAttemptCount < 5) {
                dao.transitionIfActive(
                    id,
                    "retrying",
                    if (failedChapters.isEmpty()) error.message else org.json.JSONArray(failedChapters).toString()
                )
                Result.retry()
            } else {
                dao.transitionIfActive(id, "failed", error.message)
                root.deleteRecursively()
                failure(error)
                Result.failure()
            }
        } catch (error: Exception) {
            dao.transitionIfActive(id, "failed", error.message ?: "Download failed")
            root.deleteRecursively()
            failure(error)
            Result.failure()
        }
    }

    private suspend fun downloadChapter(
        id: String,
        chapters: JSONArray,
        chapterIndex: Int,
        root: File,
        userAgent: String,
        rateLimit: JSONObject?,
        initialRecord: DownloadJobEntity,
        startingDone: Int,
        total: Int
    ): Int {
        active()
        val chapter = chapters.getJSONObject(chapterIndex)
        val urls = chapter.getJSONArray("urls")
        val referrer = chapter.getString("referrer")
        https(referrer)
        val folder = File(root, chapterIndex.toString()).apply { mkdirs() }

        // Download a small number of pages concurrently. This overlaps network
        // latency without creating an unbounded number of sockets or image buffers.
        val parallelism = Semaphore(5)
        val progressLock = Mutex()
        var done = startingDone
        var lastPersisted = startingDone
        var lastNotificationAt = 0L
        var lastPersistedAt = 0L

        coroutineScope {
            (0 until urls.length()).map { pageIndex ->
                async(Dispatchers.IO) {
                parallelism.withPermit {
                    active()
                    val image = File(folder, "$pageIndex.img")
                    if (!image.isFile || image.length() == 0L) {
                        val part = File(folder, "$pageIndex.part")
                        try {
                            val imageUrl = urls.getString(pageIndex)
                            var attempt = 0
                            while (true) {
                                waitForRateLimit(imageUrl, rateLimit)
                                active()
                                try {
                                    fetch(imageUrl, referrer, userAgent, part)
                                    break
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: IOException) {
                                    attempt++
                                    if (attempt >= PAGE_ATTEMPTS) throw error
                                    val backoff = (error as? TransientImageException)?.retryAfterMs
                                        ?: (700L shl (attempt - 1))
                                    // Slow every request to this host, not just this page.
                                    delayHost(imageUrl, backoff.coerceIn(500L, 30_000L))
                                }
                            }
                            if (imageExtension(part) == ".img") {
                                throw IllegalStateException("Server did not return a recognized image page")
                            }
                            if (imageUrl.contains("cspiclink")) {
                                val maps = chapter.optJSONObject("xformMaps")
                                    ?: throw IllegalStateException("Mangago image transformation data is missing")
                                transformMangagoImage(part, imageUrl, maps)
                            }
                            if (!part.renameTo(image)) throw IOException("Unable to checkpoint downloaded page")
                        } finally {
                            part.delete()
                        }

                        progressLock.withLock {
                            done++
                            val now = SystemClock.elapsedRealtime()
                            // Persist often enough for smooth progress (every few pages or
                            // ~0.4s). The page files themselves are the durable checkpoints.
                            if (done - lastPersisted >= 4 || now - lastPersistedAt >= 400L) {
                                MangaDatabase.get(applicationContext).jobs()
                                    .checkpoint(id, chapterIndex, pageIndex + 1, done)
                                lastPersisted = done
                                lastPersistedAt = now
                            }
                            if (now - lastNotificationAt >= 500L) {
                                showProgress(
                                    notification(
                                        "Downloading ${chapter.optString("title", "chapter")} (${done}/$total pages)",
                                        done,
                                        total
                                    )
                                )
                                lastNotificationAt = now
                            }
                        }
                    }
                    }
                }
            }.awaitAll()
        }

        // Always persist the final page count and latest progress after the
        // parallel group finishes, including when fewer than four pages were new.
        MangaDatabase.get(applicationContext).jobs()
            .checkpoint(id, chapterIndex, urls.length(), done)
        showProgress(
            notification(
                "Downloaded ${chapter.optString("title", "chapter")} (${urls.length()}/${urls.length()} pages)",
                done,
                total
            )
        )
        return done
    }

    private val nextRequestAt = mutableMapOf<String, Long>()
    private val rateLimitLock = Mutex()

    private suspend fun waitForRateLimit(rawUrl: String, rateLimit: JSONObject?) {
        val host = URL(rawUrl).host.lowercase()
        val minDelay = (rateLimit?.optLong("min", 100L) ?: 100L).coerceIn(0L, 5000L)
        val randomDelay = (rateLimit?.optLong("rand", 50L) ?: 50L).coerceIn(0L, 5000L)
        // Reserve this host's next request slot while holding the mutex,
        // but never suspend inside the lock. Holding it during delay serialized
        // every page request (even requests to different hosts), defeating the
        // bounded parallel downloader.
        val wait = rateLimitLock.withLock {
            val now = SystemClock.elapsedRealtime()
            val scheduled = maxOf(nextRequestAt[host] ?: now, now)
            val jitter = if (randomDelay > 0) Random.nextLong(randomDelay + 1L) else 0L
            nextRequestAt[host] = scheduled + minDelay + jitter
            (scheduled - now).coerceAtLeast(0L)
        }
        if (wait > 0) delay(wait)
    }

    // Push this host's next request slot back so every parallel page backs off together.
    private suspend fun delayHost(rawUrl: String, ms: Long) {
        val host = try { URL(rawUrl).host.lowercase() } catch (_: Exception) { return }
        rateLimitLock.withLock {
            val now = SystemClock.elapsedRealtime()
            nextRequestAt[host] = maxOf(nextRequestAt[host] ?: now, now + ms)
        }
    }

    private fun active() {
        if (isStopped) throw CancellationException("Download stopped")
    }

    private fun https(value: String): URL {
        val url = URL(value)
        require(url.protocol == "https" && url.userInfo == null) {
            "Only HTTPS download URLs are allowed"
        }
        val addresses = InetAddress.getAllByName(url.host)
        require(addresses.isNotEmpty() && addresses.all { address ->
            val bytes = address.address
            val carrierGradeNat = bytes.size == 4 &&
                (bytes[0].toInt() and 0xFF) == 100 &&
                (bytes[1].toInt() and 0xC0) == 64
            !address.isAnyLocalAddress && !address.isLoopbackAddress &&
                !address.isLinkLocalAddress && !address.isSiteLocalAddress &&
                !address.isMulticastAddress && !carrierGradeNat &&
                !(bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC)
        }) { "Private or local image host blocked" }
        return url
    }

    private fun fetch(raw: String, referrer: String, userAgent: String, output: File) {
        var url = https(raw)
        val referrerUrl = https(referrer)

        for (redirect in 0..5) {
            val connection = url.openConnection() as HttpURLConnection
            var reusable = false
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                connection.setRequestProperty("User-Agent", userAgent)
                val requestReferer = if (url.host.equals(referrerUrl.host, ignoreCase = true)) {
                    referrer
                } else {
                    "${referrerUrl.protocol}://${referrerUrl.authority}/"
                }
                connection.setRequestProperty("Referer", requestReferer)
                // Only send cookies scoped to the actual request host. Never copy
                // the manga site's session cookie to an unrelated CDN host.
                CookieManager.getInstance().getCookie(url.toString())?.takeIf { it.isNotBlank() }?.let {
                    connection.setRequestProperty("Cookie", it)
                }

                val status = connection.responseCode
                if (status in 300..399) {
                    if (redirect == 5) throw IOException("Too many image redirects")
                    val location = connection.getHeaderField("Location")
                        ?: throw IOException("Image redirect destination missing")
                    url = https(URL(url, location).toString())
                    continue
                }
                if (status == 408 || status == 429 || status >= 500) {
                    // Do not sleep on this thread; the caller waits and retries this page.
                    val retryAfterMs = connection.getHeaderField("Retry-After")?.toLongOrNull()
                        ?.coerceIn(1, 60)?.times(1000)
                    throw TransientImageException("Temporary image server response HTTP $status", retryAfterMs)
                }
                if (status !in 200..299) {
                    throw IllegalStateException("Image server returned HTTP $status")
                }
                if (connection.contentLengthLong > MAX_IMAGE_BYTES) {
                    throw IllegalStateException("Image exceeds 32 MB")
                }

                FileOutputStream(output).use { file ->
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > MAX_IMAGE_BYTES) throw IllegalStateException("Image exceeds 32 MB")
                            file.write(buffer, 0, count)
                        }
                    }
                }
                if (output.length() == 0L) throw IOException("Empty image response")
                // Fully read: leave the socket open so the next page reuses the TLS connection.
                reusable = true
                return
            } finally {
                if (!reusable) connection.disconnect()
            }
        }
        throw IOException("Unable to complete image request")
    }

    private fun transformMangagoImage(file: File, imageUrl: String, maps: JSONObject) {
        var map = maps.optString("default")
        val keys = maps.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key != "default" && imageUrl.contains(key)) {
                map = maps.optString(key)
            }
        }
        val positions = map.split("a").mapNotNull { it.toIntOrNull() }
        require(positions.size == 81 && positions.all { it in 0..80 } && positions.toSet().size == 81) {
            "Invalid Mangago image transformation map"
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("Unable to read Mangago image dimensions")
        }
        var sample = 1
        while ((bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > MAX_DECODE_PIXELS) {
            sample *= 2
        }
        val source = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: throw IllegalStateException("Unable to decode Mangago image")
        val transformed = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(transformed)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            for (x in 0 until 9) {
                for (y in 0 until 9) {
                    val destination = positions[y * 9 + x]
                    val dx = destination % 9
                    val dy = destination / 9
                    val sourceRect = Rect(
                        x * source.width / 9,
                        y * source.height / 9,
                        (x + 1) * source.width / 9,
                        (y + 1) * source.height / 9
                    )
                    val destinationRect = RectF(
                        dx * transformed.width / 9f,
                        dy * transformed.height / 9f,
                        (dx + 1) * transformed.width / 9f,
                        (dy + 1) * transformed.height / 9f
                    )
                    canvas.drawBitmap(source, sourceRect, destinationRect, paint)
                }
            }
            FileOutputStream(file, false).use { output ->
                if (!transformed.compress(Bitmap.CompressFormat.JPEG, 92, output)) {
                    throw IOException("Unable to encode transformed Mangago image")
                }
                output.fd.sync()
            }
        } finally {
            source.recycle()
            transformed.recycle()
        }
    }

    private fun makeZip(chapter: JSONObject, folder: File, output: File) {
        val urls = chapter.getJSONArray("urls")
        ZipOutputStream(FileOutputStream(output)).use { zip ->
            for (index in 0 until urls.length()) {
                active()
                val image = File(folder, "$index.img")
                if (!image.isFile) throw IOException("Missing page; refusing to create a partial ZIP")
                val number = (index + 1).toString().padStart(urls.length().toString().length, '0')
                zip.putNextEntry(ZipEntry(number + imageExtension(image)))
                image.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    private fun imageExtension(file: File): String {
        val header = ByteArray(12)
        file.inputStream().use { it.read(header) }
        return when {
            header[0] == 0x89.toByte() && header[1] == 0x50.toByte() -> ".png"
            header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() -> ".jpg"
            String(header, 0, 4) == "RIFF" && String(header, 8, 4) == "WEBP" -> ".webp"
            String(header, 0, 3) == "GIF" -> ".gif"
            header[0] == 0x42.toByte() && header[1] == 0x4D.toByte() -> ".bmp"
            header[0] == 0x49.toByte() && header[1] == 0x49.toByte() && header[2] == 42.toByte() -> ".tif"
            header[0] == 0x4D.toByte() && header[1] == 0x4D.toByte() && header[3] == 42.toByte() -> ".tif"
            String(header, 4, 4) == "ftyp" && String(header, 8, 4) in setOf("avif", "avis") -> ".avif"
            String(header, 4, 4) == "ftyp" && String(header, 8, 4).startsWith("hei") -> ".heic"
            String(header).trimStart().lowercase().let { it.startsWith("<svg") || (it.startsWith("<?xml") && it.contains("<svg")) } -> ".svg"
            else -> ".img"
        }
    }

    private fun makePdf(chapters: JSONArray?, root: File, output: File, onlyChapter: Int?) {
        val document = PdfDocument()
        try {
            val first = onlyChapter ?: 0
            val last = onlyChapter ?: ((chapters?.length() ?: 0) - 1)
            var pageNumber = 1

            for (chapterIndex in first..last) {
                val chapter = chapters?.getJSONObject(chapterIndex)
                val pageCount = chapter?.getJSONArray("urls")?.length()
                    ?: File(root, chapterIndex.toString()).listFiles()
                        ?.count { it.extension == "img" } ?: 0

                for (pageIndex in 0 until pageCount) {
                    active()
                    val imageFile = File(root, "$chapterIndex/$pageIndex.img")
                    if (!imageFile.isFile) throw IOException("Missing page; refusing to create a partial PDF")

                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(imageFile.absolutePath, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        throw IllegalStateException("Unsupported or corrupt image page ${pageIndex + 1}")
                    }

                    var sample = 1
                    while ((bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > MAX_DECODE_PIXELS ||
                        bounds.outWidth / sample > PDF_PAGE_WIDTH * 2
                    ) {
                        sample *= 2
                    }
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    val bitmap = BitmapFactory.decodeFile(imageFile.absolutePath, options)
                        ?: throw IllegalStateException("Unable to decode image page ${pageIndex + 1}")

                    try {
                        // Fit within the PDF page bounds without stretching tall manga strips.
                        val scale = minOf(
                            PDF_PAGE_WIDTH.toDouble() / bitmap.width,
                            14_000.0 / bitmap.height
                        )
                        val pageWidth = (bitmap.width * scale).toInt().coerceAtLeast(1)
                        val pageHeight = (bitmap.height * scale).toInt().coerceAtLeast(1)
                        val page = document.startPage(
                            PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber++).create()
                        )
                        page.canvas.drawBitmap(
                            bitmap,
                            null,
                            Rect(0, 0, pageWidth, pageHeight),
                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                        )
                        document.finishPage(page)
                    } finally {
                        bitmap.recycle()
                    }
                }
            }

            FileOutputStream(output).use { stream ->
                document.writeTo(stream)
                stream.fd.sync()
            }
        } finally {
            document.close()
        }
    }

    private fun publish(source: File, name: String, mimeType: String) {
        if (!source.isFile || source.length() == 0L) throw IOException("Empty output file")
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Manga Downloader")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = applicationContext.contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
        ) ?: throw IOException("Unable to create output file")

        try {
            val expectedBytes = source.length()
            val copiedBytes = source.inputStream().use { input ->
                applicationContext.contentResolver.openOutputStream(uri)?.use { output ->
                    input.copyTo(output)
                } ?: throw IOException("Unable to write output file")
            }
            if (copiedBytes != expectedBytes) throw IOException("Output copy verification failed")
            val storedBytes = applicationContext.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(16 * 1024)
                var count = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    count += read
                }
                count
            } ?: throw IOException("Unable to verify saved output")
            if (storedBytes != expectedBytes) throw IOException("Saved output verification failed")
            val updated = applicationContext.contentResolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                null,
                null
            )
            if (updated <= 0) throw IOException("Unable to finalize output file")
        } catch (error: Exception) {
            applicationContext.contentResolver.delete(uri, null, null)
            throw error
        } finally {
            source.delete()
        }
    }

    // Android 12+ refuses to start a foreground service for background work
    // (e.g. a WorkManager retry while the app is closed). That must not fail the
    // whole download: keep going and just post a normal progress notification.
    private suspend fun showProgress(info: ForegroundInfo) {
        try {
            setForeground(info)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            manager().notify(info.notificationId, info.notification)
        }
    }

    private fun notification(title: String, progress: Int, total: Int): ForegroundInfo {
        val notificationManager = manager()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Background manga downloads", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Manga Downloader+")
            .setContentText(title)
            .setProgress(total, progress.coerceIn(0, total), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return ForegroundInfo(
            activeNotificationId,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    private fun failure(error: Exception) {
        manager().notify(
            activeNotificationId + 1,
            NotificationCompat.Builder(applicationContext, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("Manga download failed")
                .setContentText(error.message?.take(100) ?: "Retry from the app")
                .setAutoCancel(true)
                .build()
        )
    }

    private fun manager() =
        applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun safe(value: String) =
        value.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").take(80).ifBlank { "Chapter" }
}

/** A rate-limit or server hiccup for one image; [retryAfterMs] comes from Retry-After when sent. */
private class TransientImageException(message: String, val retryAfterMs: Long?) : IOException(message)
