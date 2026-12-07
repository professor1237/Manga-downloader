package com.professor.mangadownloader

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.work.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DownloadsActivity : AppCompatActivity() {
    private val dbExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var list: LinearLayout
    private lateinit var summary: TextView
    private var loading = false
    private val refresh = object : Runnable {
        override fun run() { loadJobs(); handler.postDelayed(this, 800) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(11, 16, 32)
        window.navigationBarColor = Color.rgb(11, 16, 32)
        buildScreen()
        loadJobs()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.rgb(11, 16, 32))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
            setBackgroundColor(Color.rgb(17, 26, 46))
        }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 34f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(38), dp(42)))
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(text("YOUR DOWNLOADS", 10f, 0xFF9AAED0.toInt(), true))
        titles.addView(text("Download manager", 21f, Color.WHITE, true))
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = rounded(0xFF18243B.toInt(), 18)
        }
        hero.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(14), dp(14), dp(14), dp(10))
        }
        hero.addView(text("Keep your chapters moving", 17f, Color.WHITE, true))
        summary = text("Loading your download queue…", 13f, 0xFFB8C6DF.toInt(), false)
        hero.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        root.addView(hero)

        val section = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        section.addView(text("DOWNLOAD QUEUE", 11f, 0xFF9AAED0.toInt(), true),
            LinearLayout.LayoutParams(0, -2, 1f))
        section.addView(text("Auto-updating", 11f, 0xFF7E8EAC.toInt(), false))
        root.addView(section)

        val scroll = ScrollView(this).apply { clipToPadding = false }
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(24))
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun loadJobs() {
        if (loading || isFinishing) return
        loading = true
        dbExecutor.execute {
            val jobs = try {
                kotlinx.coroutines.runBlocking { MangaDatabase.get(this@DownloadsActivity).jobs().getAll() }
            } catch (_: Exception) { emptyList() }
            runOnUiThread {
                loading = false
                if (!isFinishing) render(jobs)
            }
        }
    }

    private fun render(jobs: List<DownloadJobEntity>) {
        list.removeAllViews()
        jobs.filter { it.state == "running" }.forEach { updateRate(it) }
        val active = jobs.count { it.state in listOf("queued", "running", "retrying") }
        val paused = jobs.count { it.state == "paused" }
        summary.text = "$active active  •  $paused paused  •  ${jobs.size} total jobs"
        if (jobs.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(dp(24), dp(50), dp(24), dp(50))
                background = rounded(0xFF131E32.toInt(), 18)
            }
            empty.addView(text("↓", 42f, 0xFF8B7CFF.toInt(), true))
            empty.addView(text("No downloads yet", 18f, Color.WHITE, true))
            empty.addView(text("Choose chapters on a manga site and start a download. Your jobs will appear here.", 13f, 0xFF9AAED0.toInt(), false).apply { gravity = Gravity.CENTER })
            list.addView(empty)
            return
        }
        jobs.forEach { job -> list.addView(jobCard(job)) }
    }

    private fun jobCard(job: DownloadJobEntity): android.view.View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(14))
            background = rounded(0xFF151F35.toInt(), 16)
        }
        card.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(11) }
        val payload = try { JSONObject(job.payload) } catch (_: Exception) { JSONObject() }
        val chapters = payload.optJSONArray("chapters")
        val chapterCount = chapters?.length() ?: 0
        val title = chapters?.optJSONObject(0)?.optString("title")?.takeIf { it.isNotBlank() } ?: "Manga download"
        val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        heading.addView(text(title, 16f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        val statusText = when (job.state) {
            "running" -> if (job.totalImages > 0 && job.completedImages >= job.totalImages) "FINALIZING" else "DOWNLOADING"; "queued" -> "QUEUED"; "retrying" -> "RETRYING"
            "paused" -> "PAUSED"; "completed" -> "COMPLETED"
            "completed_with_errors" -> "FINISHED WITH ERRORS"; "cancelled" -> "CANCELLED"; else -> "FAILED"
        }
        val statusColor = when (job.state) {
            "running", "completed" -> 0xFF69D6B0.toInt()
            "failed", "completed_with_errors" -> 0xFFFFA078.toInt()
            "paused" -> 0xFFFFD27D.toInt(); else -> 0xFF9AAED0.toInt()
        }
        heading.addView(TextView(this).apply {
            text = statusText; textSize = 9f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(statusColor); setPadding(dp(8), dp(5), dp(8), dp(5))
            background = rounded(0xFF263653.toInt(), 20)
        })
        card.addView(heading)
        val mode = when (payload.optInt("mode", 1)) { 1 -> "Combined PDF"; 2 -> "Chapter ZIPs"; else -> "Chapter PDFs" }
        val total = job.totalImages.coerceAtLeast(0)
        val done = job.completedImages.coerceIn(0, total.coerceAtLeast(0))
        val percent = if (total > 0) (done * 100 / total).coerceIn(0, 100) else 0
        card.addView(text("$chapterCount chapters  •  $mode", 12f, 0xFF9AAED0.toInt(), false).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) }
        })
        val speedText = if (job.state == "running") {
            rate[job.id]?.takeIf { it > 0.05 }?.let { r ->
                val left = ((total - done) / r).toInt().coerceAtLeast(0)
                "  •  " + "%.1f".format(r) + " pages/s  •  " + formatEta(left) + " left"
            } ?: ""
        } else ""
        card.addView(text("$done / $total pages  •  $percent%$speedText", 12f, 0xFFDCE5FA.toInt(), true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(13) }
        })
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; this.progress = percent
            progressTintList = android.content.res.ColorStateList.valueOf(
                if (job.state == "completed") 0xFF69D6B0.toInt() else 0xFF8B7CFF.toInt()
            )
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFF263653.toInt())
        }
        card.addView(progress, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(7) })
        job.error?.takeIf { it.isNotBlank() }?.let { error ->
            val note = try { val arr = org.json.JSONArray(error); if (arr.length() > 0) arr.optString(0) else error } catch (_: Exception) { error }
            card.addView(text(note.take(150), 11f, 0xFFFFB18F.toInt(), false).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
            })
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val isActive = job.state in listOf("queued", "running", "retrying")
        if (isActive) actions.addView(actionButton("Ⅱ  Pause", 0xFF344463.toInt()) { pause(job.id) }, weightParams())
        else if (job.state == "paused" || job.state == "failed") actions.addView(actionButton("▶  Resume", 0xFF6758D8.toInt()) { resume(job.id) }, weightParams())
        if (job.state !in listOf("completed", "completed_with_errors", "cancelled")) {
            actions.addView(actionButton("×  Cancel", 0xFF563344.toInt()) { cancel(job.id) }, weightParams().apply { leftMargin = dp(8) })
        }
        if (actions.childCount > 0) card.addView(actions, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(14) })
        return card
    }

    private val lastSample = HashMap<String, Pair<Int, Long>>()
    private val rate = HashMap<String, Double>()
    private fun updateRate(job: DownloadJobEntity) {
        val now = android.os.SystemClock.elapsedRealtime()
        val prev = lastSample[job.id]
        if (prev == null || job.completedImages < prev.first) {
            lastSample[job.id] = job.completedImages to now
            return
        }
        val dt = now - prev.second
        if (job.completedImages > prev.first && dt >= 700L) {
            val instant = (job.completedImages - prev.first) * 1000.0 / dt
            rate[job.id] = rate[job.id]?.let { it * 0.7 + instant * 0.3 } ?: instant
            lastSample[job.id] = job.completedImages to now
        } else if (job.completedImages == prev.first && dt > 6000L) {
            rate[job.id] = 0.0
        }
    }
    private fun formatEta(seconds: Int): String =
        if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${seconds % 60}s"

    private fun pause(id: String) = mutate {
        MangaDatabase.get(this@DownloadsActivity).jobs().setStateKeepError(id, "paused")
        WorkManager.getInstance(this@DownloadsActivity).cancelUniqueWork("manga-download-$id").result.get()
    }
    private fun resume(id: String) = mutate {
        MangaDatabase.get(this@DownloadsActivity).jobs().setStateKeepError(id, "queued")
        val work = OneTimeWorkRequestBuilder<MangaDownloadWorker>()
            .setInputData(workDataOf("jobId" to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag("manga-download").build()
        WorkManager.getInstance(this@DownloadsActivity).enqueueUniqueWork(
            "manga-download-$id", ExistingWorkPolicy.REPLACE, work
        ).result.get()
    }
    private fun cancel(id: String) = mutate {
        MangaDatabase.get(this@DownloadsActivity).jobs().setState(id, "cancelled", "Cancelled by user")
        WorkManager.getInstance(this@DownloadsActivity).cancelUniqueWork("manga-download-$id").result.get()
        File(filesDir, "download-cache/$id").deleteRecursively()
    }
    private fun mutate(action: suspend () -> Unit) {
        dbExecutor.execute {
            try { kotlinx.coroutines.runBlocking { action() } }
            catch (error: Exception) { runOnUiThread { Toast.makeText(this, error.message ?: "Could not update download", Toast.LENGTH_LONG).show() } }
            runOnUiThread { loadJobs() }
        }
    }
    private fun actionButton(label: String, color: Int, click: () -> Unit) = TextView(this).apply {
        text = label; textSize = 12f; typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER; setTextColor(Color.WHITE); background = rounded(color, 10)
        setOnClickListener { click() }
    }
    private fun weightParams() = LinearLayout.LayoutParams(0, -1, 1f)
    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    override fun onResume() { super.onResume(); handler.post(refresh) }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }
    override fun onDestroy() { handler.removeCallbacksAndMessages(null); dbExecutor.shutdown(); super.onDestroy() }
}
