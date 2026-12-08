package com.professor.mangadownloader

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.*
import android.webkit.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.util.Base64
import org.json.JSONObject
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private data class BrowserTab(
        val id: Int,
        var webView: WebView,
        var url: String = "",
        var host: String? = null,
        var injectedUrl: String? = null,
        var manualHost: String? = null
    )

    private lateinit var addressBar: EditText
    private lateinit var tabsContainer: LinearLayout
    private lateinit var webContainer: FrameLayout
    private lateinit var downloadStatus: TextView
    private lateinit var downloadProgress: ProgressBar
    private val tabs = mutableListOf<BrowserTab>()
    private var activeTab: BrowserTab? = null
    private var nextTabId = 1
    private val bridgeExecutor = Executors.newFixedThreadPool(4)
    private val uiHandler = Handler(Looper.getMainLooper())
    // A chapter scan runs inside the page, and the page stops rendering (so lazy-loaded
    // images stop appearing) as soon as the screen turns off. Keep it on while scanning.
    private val releaseScreenLock = Runnable {
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private val supportedDomains = listOf(
        "mangakiss.org","toonily.com","toongod.org","manhuaplus.com","manhuaus.com",
        "mangakakalot.gg","manganato.gg","kiryuu.org","webtoons.com","mangatown.com",
        "klz9.com","fanfox.net","weebcentral.com","mangaball.net","mangabuddy.com",
        "mangak.io","mangago.me","mangafire.to","readsnk.com","readbleachmanga.com",
        "readblackclover.com","dbsmanga.com","readonepiece.com","readhaikyuu.com",
        "readmha.com","readjujutsukaisen.com","readchainsawman.com","demonslayermanga.com",
        "readdrstone.com","readnaruto.com","tokyoghoulre.com","readfairytail.com",
        "readkingdom.com","readkaguyasama.com","readsololeveling.org","readneverland.com",
        "readvinlandsaga.com","read7deadlysins.com","readhxh.com","readkagurabachimanga.com",
        "readichithewitch.com","bluelockread.com","readjojos.com","readsakadays.com",
        "readtokyorevengers.net","mangabolt.com","readopm.com","readberserk.com"
    )
    private val adHostMarkers = listOf(
        "doubleclick", "googlesyndication", "googleadservices", "adservice",
        "popads", "popcash", "exoclick", "onclick", "trafficjunky",
        "propellerads", "adsterra", "juicyads", "hilltopads", "adnxs",
        "taboola", "outbrain", "pushengage", "onesignal"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)

        addressBar = findViewById(R.id.addressBar)
        tabsContainer = findViewById(R.id.tabsContainer)
        webContainer = findViewById(R.id.webContainer)
        downloadStatus = findViewById(R.id.downloadStatus)
        downloadProgress = findViewById(R.id.downloadProgress)

        findViewById<Button>(R.id.goButton).setOnClickListener { loadAddress() }
        findViewById<Button>(R.id.downloadsButton).setOnClickListener {
            startActivity(Intent(this, DownloadsActivity::class.java))
        }
        findViewById<Button>(R.id.newTabButton).setOnClickListener { addTab("") }
        addressBar.setOnEditorActionListener { _, _, _ -> loadAddress(); true }
        (addressBar as? AutoCompleteTextView)?.apply {
            setAdapter(ArrayAdapter(this@MainActivity, R.layout.item_site, supportedDomains.sorted()))
            threshold = 0
            setOnItemClickListener { _, _, _, _ -> loadAddress() }
            val showAll = { if (text.isNullOrBlank()) showDropDown() }
            setOnClickListener { showAll() }
            setOnFocusChangeListener { _, focused -> if (focused) showAll() }
        }

        if (savedInstanceState == null) {
            val tabPreferences = getSharedPreferences("browser_tabs", MODE_PRIVATE)
            val savedActiveTab = tabPreferences.getInt("active_tab", 0)
            val savedTabs = tabPreferences.getString("tab_urls", null)
            val urls = try {
                if (savedTabs.isNullOrBlank()) emptyList()
                else JSONArray(savedTabs).let { array ->
                    (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }
                }
            } catch (_: Exception) { emptyList() }
            if (urls.isEmpty()) {
                addTab("")
            } else {
                urls.forEach { addTab(it) }
                val selected = savedActiveTab.coerceIn(0, tabs.lastIndex)
                switchTab(tabs[selected])
            }
        } else {
            val urls = savedInstanceState.getStringArrayList("tab_urls")
                ?.takeIf { it.isNotEmpty() } ?: arrayListOf("")
            urls.forEach { addTab(it) }
            val selected = savedInstanceState.getInt("active_tab", 0).coerceIn(0, tabs.lastIndex)
            switchTab(tabs[selected])
        }
        persistTabs()
        recoverQueuedDownloads()
    }

    private fun recoverQueuedDownloads() {
        bridgeExecutor.execute {
            try {
                val jobs = kotlinx.coroutines.runBlocking {
                    val dao = MangaDatabase.get(this@MainActivity).jobs()
                    dao.pruneFinished(System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000)
                    dao.getQueued()
                }
                val manager = androidx.work.WorkManager.getInstance(this@MainActivity)
                for (job in jobs) {
                    val work = androidx.work.OneTimeWorkRequestBuilder<MangaDownloadWorker>()
                        .setInputData(androidx.work.workDataOf("jobId" to job.id))
                        .setConstraints(
                            androidx.work.Constraints.Builder()
                                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                                .build()
                        )
                        .setBackoffCriteria(
                            androidx.work.BackoffPolicy.EXPONENTIAL,
                            30,
                            java.util.concurrent.TimeUnit.SECONDS
                        )
                        .addTag("manga-download")
                        .build()
                    manager.enqueueUniqueWork(
                        "manga-download-${job.id}",
                        androidx.work.ExistingWorkPolicy.KEEP,
                        work
                    ).result.get()
                }
            } catch (error: Exception) {
                android.util.Log.e("MangaDownloader", "Could not recover queued downloads", error)
            }
        }
    }

    private fun addTab(initialUrl: String) {
        val web = WebView(this)
        val tab = BrowserTab(nextTabId++, web, initialUrl)
        tabs.add(tab)
        webContainer.addView(web, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        configureWebView(tab)
        switchTab(tab)
        if (initialUrl.isNotBlank()) web.loadUrl(initialUrl)
        persistTabs()
    }

    private fun switchTab(tab: BrowserTab) {
        activeTab = tab
        tabs.forEach { it.webView.visibility = if (it === tab) View.VISIBLE else View.GONE }
        addressBar.setText(tab.url)
        renderTabs()
        persistTabs()
    }

    private fun closeTab(tab: BrowserTab) {
        if (tabs.size <= 1) {
            tab.webView.loadUrl("about:blank")
            tab.url = ""
            tab.host = null
            tab.injectedUrl = null
            persistTabs()
            return
        }
        val index = tabs.indexOf(tab)
        tabs.remove(tab)
        webContainer.removeView(tab.webView)
        tab.webView.stopLoading()
        tab.webView.removeAllViews()
        tab.webView.destroy()
        if (activeTab === tab) switchTab(tabs[(index - 1).coerceAtLeast(0)])
        else renderTabs()
        persistTabs()
    }

    private fun renderTabs() {
        tabsContainer.removeAllViews()
        val density = resources.displayMetrics.density
        fun px(value: Int) = (value * density).toInt()
        tabs.forEach { tab ->
            val active = tab === activeTab
            val label = tab.host?.removePrefix("www.") ?: "New tab"
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(px(14), 0, px(4), 0)
                setBackgroundResource(if (active) R.drawable.bg_tab_active else R.drawable.bg_tab)
                setOnClickListener { switchTab(tab) }
                setOnLongClickListener { closeTab(tab); true }
            }
            chip.addView(TextView(this).apply {
                text = label.take(18)
                textSize = 13f
                maxLines = 1
                if (active) typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(ContextCompat.getColor(this@MainActivity, if (active) R.color.md_text else R.color.md_text_dim))
            })
            chip.addView(TextView(this).apply {
                text = "×"
                textSize = 18f
                gravity = android.view.Gravity.CENTER
                contentDescription = "Close tab"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_text_dim))
                setOnClickListener { closeTab(tab) }
            }, LinearLayout.LayoutParams(px(32), ViewGroup.LayoutParams.MATCH_PARENT))
            tabsContainer.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, px(34)
            ).apply { marginEnd = px(8) })
        }
    }

    private fun persistTabs() {
        if (!::tabsContainer.isInitialized) return
        val urls = JSONArray()
        tabs.forEach { urls.put(it.url) }
        getSharedPreferences("browser_tabs", MODE_PRIVATE).edit()
            .putString("tab_urls", urls.toString())
            .putInt("active_tab", tabs.indexOf(activeTab).coerceAtLeast(0))
            .apply()
    }

    private fun configureWebView(tab: BrowserTab) {
        val web = tab.webView
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.loadsImagesAutomatically = true
        web.settings.javaScriptCanOpenWindowsAutomatically = false
        web.settings.setSupportMultipleWindows(false)
        web.settings.mediaPlaybackRequiresUserGesture = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.settings.allowFileAccessFromFileURLs = false
        web.settings.allowUniversalAccessFromFileURLs = false
        web.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        web.settings.safeBrowsingEnabled = true
        // Native WorkManager downloads do not depend on the WebView renderer.
        // Allow inactive tabs to be deprioritized so multiple tabs use less memory.
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val sub = assets.open("extractor/Scripts/mangafire_subframe.js")
                .bufferedReader().use { it.readText() }
            WebViewCompat.addDocumentStartJavaScript(
                web, sub, setOf("https://mangafire.to", "https://www.mangafire.to", "https://*.mangafire.to")
            )
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            val origins = supportedDomains.flatMap { listOf("https://$it", "https://*.$it") }.toSet()
            WebViewCompat.addWebMessageListener(web, "MangaNative", origins,
                object : WebViewCompat.WebMessageListener {
                    override fun onPostMessage(
                        view: WebView, message: WebMessageCompat, sourceOrigin: Uri,
                        isMainFrame: Boolean, replyProxy: JavaScriptReplyProxy
                    ) {
                        val sourceHost = sourceOrigin.host?.lowercase()
                        if (!isMainFrame || sourceOrigin.scheme != "https" ||
                            !isSupportedHost(sourceHost) || sourceHost != tab.host) return
                        val req = try { JSONObject(message.data ?: return) } catch (_: Exception) { return }
                        val id = req.optString("id")
                        if (id.isBlank()) return
                        when (req.optString("cmd")) {
                            "enqueueBatch" -> {
                                // Capture WebView-only values on this thread, then do DB/WorkManager
                                // work off the message path so a slow insert cannot ANR the UI.
                                val userAgent = view.settings.userAgentString
                                val pageHost = tab.host ?: return
                                bridgeExecutor.execute {
                                    var createdJobId: String? = null
                                    val result = try {
                                        val jobId = java.util.UUID.randomUUID().toString()
                                        createdJobId = jobId
                                        val chapters = req.optJSONArray("chapters")
                                            ?: throw IllegalArgumentException("No chapters selected")
                                        require(chapters.length() in 1..500) { "Select between 1 and 500 chapters" }
                                        val mode = req.optInt("mode", 1)
                                        require(mode in 1..3) { "Unsupported batch mode" }
                                        var totalImages = 0
                                        for (index in 0 until chapters.length()) {
                                            val chapter = chapters.getJSONObject(index)
                                            val chapterReferrer = URL(chapter.optString("referrer"))
                                            val normalizedPageHost = pageHost.lowercase().removePrefix("www.")
                                            val normalizedReferrerHost = chapterReferrer.host.lowercase().removePrefix("www.")
                                            require(
                                                chapterReferrer.protocol == "https" &&
                                                    chapterReferrer.userInfo == null &&
                                                    normalizedReferrerHost == normalizedPageHost
                                            ) { "Chapter source does not match the current manga site" }
                                            val urls = chapter.optJSONArray("urls")
                                                ?: throw IllegalArgumentException("Missing chapter images")
                                            require(urls.length() in 1..10000) { "Invalid chapter image count" }
                                            totalImages += urls.length()
                                            require(totalImages <= 50000) { "Batch too large; select fewer chapters" }
                                        }
                                        val requestedRateLimit = req.optJSONObject("rateLimit") ?: JSONObject()
                                        val rateLimit = JSONObject()
                                            .put("min", requestedRateLimit.optInt("min", 100).coerceIn(0, 5000))
                                            .put("rand", requestedRateLimit.optInt("rand", 50).coerceIn(0, 5000))
                                        val payload = JSONObject()
                                            .put("mode", mode)
                                            .put("userAgent", userAgent)
                                            .put("rateLimit", rateLimit)
                                            .put("chapters", chapters)
                                            .toString()
                                        kotlinx.coroutines.runBlocking {
                                            val jobs = MangaDatabase.get(this@MainActivity).jobs()
                                            jobs.pruneFinished(System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000)
                                            jobs.insert(DownloadJobEntity(jobId, payload, "queued", totalImages = totalImages))
                                        }
                                        val work = androidx.work.OneTimeWorkRequestBuilder<MangaDownloadWorker>()
                                            .setInputData(androidx.work.workDataOf("jobId" to jobId))
                                            .setConstraints(
                            androidx.work.Constraints.Builder()
                                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                                .build()
                        )
                        .setBackoffCriteria(
                                                androidx.work.BackoffPolicy.EXPONENTIAL,
                                                30,
                                                java.util.concurrent.TimeUnit.SECONDS
                                            )
                                            .addTag("manga-download")
                                            .build()
                                        androidx.work.WorkManager.getInstance(this@MainActivity)
                                            .enqueueUniqueWork(
                                                "manga-download-$jobId",
                                                androidx.work.ExistingWorkPolicy.KEEP,
                                                work
                                            ).result.get()
                                        JSONObject().put("id", id).put("ok", true).put("value", jobId)
                                    } catch (error: Exception) {
                                        createdJobId?.let { queuedId ->
                                            try {
                                                kotlinx.coroutines.runBlocking {
                                                    MangaDatabase.get(this@MainActivity).jobs()
                                                        .setState(queuedId, "failed", error.message ?: "Unable to queue")
                                                }
                                            } catch (_: Exception) { }
                                        }
                                        JSONObject().put("id", id).put("ok", false)
                                            .put("error", error.message ?: "Unable to queue")
                                    }
                                    runOnUiThread {
                                        try {
                                            replyProxy.postMessage(result.toString())
                                        } catch (_: Exception) { }
                                    }
                                }
                            }
                            "startDownload" -> {
                                val title = req.optString("title", "Manga download").take(120)
                                runOnUiThread { showDownloadProgress(title, 0) }
                                val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                                    action = DownloadService.ACTION_START
                                    putExtra(DownloadService.EXTRA_TITLE, title)
                                }
                                try {
                                    ContextCompat.startForegroundService(this@MainActivity, intent)
                                    replyProxy.postMessage(JSONObject().put("id", id).put("ok", true).toString())
                                } catch (error: Exception) {
                                    replyProxy.postMessage(JSONObject().put("id", id).put("ok", false)
                                        .put("error", error.message ?: "Unable to start download service").toString())
                                }
                            }
                            "finishDownload" -> {
                                try {
                                    startService(Intent(this@MainActivity, DownloadService::class.java).apply {
                                        action = DownloadService.ACTION_FINISH
                                    })
                                    replyProxy.postMessage(JSONObject().put("id", id).put("ok", true).toString())
                                } catch (error: Exception) {
                                    replyProxy.postMessage(JSONObject().put("id", id).put("ok", false)
                                        .put("error", error.message ?: "Unable to finish download service").toString())
                                }
                            }
                            "reportProgress" -> {
                                val progress = req.optInt("progress", -1).coerceIn(0, 100)
                                val detail = req.optString("detail")
                                runOnUiThread { showDownloadProgress(detail.ifBlank { "Downloading manga" }, progress) }
                                val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                                    action = DownloadService.ACTION_PROGRESS
                                    putExtra(DownloadService.EXTRA_PROGRESS, progress)
                                    putExtra(DownloadService.EXTRA_TITLE, detail)
                                }
                                try {
                                    ContextCompat.startForegroundService(this@MainActivity, intent)
                                    replyProxy.postMessage(JSONObject().put("id", id).put("ok", true).toString())
                                } catch (error: Exception) {
                                    replyProxy.postMessage(JSONObject().put("id", id).put("ok", false)
                                        .put("error", error.message ?: "Unable to update download service").toString())
                                }
                            }
                            "scanActive" -> {
                                val active = req.optBoolean("active", false)
                                runOnUiThread {
                                    uiHandler.removeCallbacks(releaseScreenLock)
                                    if (active) {
                                        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                                        // Safety net if the page goes away without reporting back.
                                        uiHandler.postDelayed(releaseScreenLock, 15 * 60 * 1000L)
                                    } else {
                                        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                                    }
                                }
                                try {
                                    replyProxy.postMessage(JSONObject().put("id", id).put("ok", true).toString())
                                } catch (_: Exception) { }
                            }
                            "fetchText", "fetchImage", "saveBegin", "saveChunk", "saveEnd", "saveAbort" -> {
                                // Capture WebView-only values on the UI thread before dispatching work.
                                val userAgent = view.settings.userAgentString
                                bridgeExecutor.execute {
                                    val result = try {
                                        val value = when (req.optString("cmd")) {
                                            "fetchText" -> requestUrl(req.optString("url"), req.optString("referrer"), false, tab.host, userAgent)
                                            "fetchImage" -> requestUrl(req.optString("url"), req.optString("referrer"), true, tab.host, userAgent)
                                            "saveBegin" -> { saveBegin(req.optString("sid"), req.optString("name"), req.optString("extension")); "ok" }
                                            "saveChunk" -> { saveChunk(req.optString("sid"), req.optString("base64")); "ok" }
                                            "saveEnd" -> { saveEnd(req.optString("sid")); "saved" }
                                            else -> { saveAbort(req.optString("sid")); "aborted" }
                                        }
                                        JSONObject().put("id", id).put("ok", true).put("value", value)
                                    } catch (error: Exception) {
                                        JSONObject().put("id", id).put("ok", false)
                                            .put("error", error.message ?: "Native request failed")
                                    }
                                    runOnUiThread {
                                        try {
                                            if (req.optString("cmd") == "saveEnd" && result.optBoolean("ok")) {
                                                showDownloadProgress("Saved to Downloads", 100)
                                                uiHandler.postDelayed({
                                                    if (!isFinishing) {
                                                        downloadStatus.visibility = View.GONE
                                                        downloadProgress.visibility = View.GONE
                                                    }
                                                }, 5000)
                                            } else if (!result.optBoolean("ok")) {
                                                showDownloadProgress("Download failed: " + result.optString("error"), 0)
                                            }
                                            replyProxy.postMessage(result.toString())
                                        } catch (_: Exception) { }
                                    }
                                }
                            }
                            else -> replyProxy.postMessage(
                                JSONObject().put("id", id).put("ok", false)
                                    .put("error", "Unsupported Android bridge command").toString()
                            )
                        }
                    }
                })
        } else {
            Toast.makeText(this, "Update Android System WebView to use the secure extractor.", Toast.LENGTH_LONG).show()
        }

        // One client only: a second assignment would silently replace the console logger.
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                val priority = when (message.messageLevel()) {
                    ConsoleMessage.MessageLevel.ERROR -> android.util.Log.ERROR
                    ConsoleMessage.MessageLevel.WARNING -> android.util.Log.WARN
                    else -> android.util.Log.DEBUG
                }
                android.util.Log.println(
                    priority,
                    "MangaExtractor",
                    "${message.message()} (${message.sourceId()}:${message.lineNumber()})"
                )
                return true
            }

            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                // Block ad pop-ups and unsolicited new-window redirects.
                return false
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val uri = request.url
                val scheme = uri.scheme?.lowercase()
                val host = uri.host?.lowercase()
                if (scheme != "https" && scheme != "http") return true
                if (host.isNullOrBlank() || isLikelyAdHost(host)) {
                    Toast.makeText(this@MainActivity, "Blocked an intrusive ad redirect", Toast.LENGTH_SHORT).show()
                    return true
                }
                if (scheme == "http" && isSupportedHost(host)) {
                    view.loadUrl(uri.buildUpon().scheme("https").build().toString())
                    return true
                }
                if (tab.manualHost == host) {
                    tab.manualHost = null
                    return false
                }
                val current = tab.host
                if (isSupportedHost(current) && host != current && !isSupportedHost(host)) {
                    Toast.makeText(this@MainActivity, "Blocked an external ad redirect", Toast.LENGTH_SHORT).show()
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (activeTab === tab) {
                    // A new page load ends any scan that was running in the old page.
                    uiHandler.removeCallbacks(releaseScreenLock)
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                tab.injectedUrl = null
                tab.host = try { Uri.parse(url).host?.lowercase() } catch (_: Exception) { null }
                tab.url = url
                persistTabs()
                if (activeTab === tab) {
                    addressBar.setText(url)
                    renderTabs()
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                tab.url = url
                persistTabs()
                if (activeTab === tab) addressBar.setText(url)
                if (isSupportedHost(tab.host) && url != tab.injectedUrl) {
                    tab.injectedUrl = url
                    injectExtractor(tab)
                    scheduleDownloadHint(tab, url)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && activeTab === tab) {
                    Toast.makeText(this@MainActivity, "Page load failed: " + error.description, Toast.LENGTH_LONG).show()
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // A renderer can be killed under memory pressure. Recreate only this tab
                // instead of leaving the browser permanently stuck on a dead WebView.
                val restoreUrl = tab.url
                if (!tabs.contains(tab)) return true
                webContainer.removeView(view)
                try {
                    view.stopLoading()
                    view.destroy()
                } catch (_: Exception) { }
                val replacement = WebView(this@MainActivity)
                replacement.visibility = if (activeTab === tab) View.VISIBLE else View.GONE
                tab.webView = replacement
                tab.host = null
                tab.injectedUrl = null
                webContainer.addView(
                    replacement,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                configureWebView(tab)
                if (restoreUrl.isNotBlank()) replacement.loadUrl(restoreUrl)
                if (activeTab === tab) switchTab(tab)
                Toast.makeText(this@MainActivity, "A browser tab was restarted after a memory interruption.", Toast.LENGTH_LONG).show()
                return true
            }
        }
    }

    private fun isLikelyAdHost(host: String): Boolean {
        val h = host.lowercase()
        return adHostMarkers.any { h.contains(it) } ||
            h.startsWith("ads.") || h.startsWith("ad.") || h.contains(".pop-")
    }

    private fun isSupportedHost(host: String?): Boolean =
        !host.isNullOrBlank() && supportedDomains.any { host == it || host.endsWith(".$it") }

    private fun loadAddress() {
        val tab = activeTab ?: return
        var url = addressBar.text.toString().trim()
        if (url.isBlank()) return
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
        val parsed = try { Uri.parse(url) } catch (_: Exception) { return }
        if (parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrBlank()) {
            Toast.makeText(this, "Enter a valid website address", Toast.LENGTH_SHORT).show()
            return
        }
        val secureUri = if (parsed.scheme == "http") {
            parsed.buildUpon().scheme("https").build()
        } else parsed
        tab.manualHost = secureUri.host!!.lowercase()
        tab.webView.loadUrl(secureUri.toString())
    }

    // Download buttons only exist on a series page (next to the chapter list).
    // If a supported site shows none after a few seconds, say why - once per site.
    private val hintedHosts = mutableSetOf<String>()
    private fun scheduleDownloadHint(tab: BrowserTab, url: String) {
        val host = tab.host ?: return
        uiHandler.postDelayed({
            if (isFinishing || !tabs.contains(tab) || activeTab !== tab || tab.url != url) return@postDelayed
            tab.webView.evaluateJavascript(
                "(function(){return document.querySelector('#md-batch-download-button')?1:0})()"
            ) { result ->
                if (result == "0" && hintedHosts.add(host)) {
                    Toast.makeText(
                        this,
                        "No download buttons yet. Open a series page (the chapter list). Still loading? Wait a few seconds.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }, 8000L)
    }

    private fun injectExtractor(tab: BrowserTab) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            // Keep the site-level download controls visible even on older
            // System WebView versions. The Android shim will report a clear
            // bridge-unavailable error when a download is actually requested.
            android.util.Log.w("MangaExtractor", "WebMessageListener unavailable; injecting UI without native download support")
        }
        android.util.Log.i("MangaExtractor", "Injecting extractor for ${tab.host} at ${tab.url}")
        val web = tab.webView
        val files = listOf(
            "extractor/External/fflate.min.js", "extractor/External/pdf-lib.min.js",
            "extractor/android-shim.js", "extractor/option_store.js", "extractor/functions.js",
            "extractor/Scripts/template.js", "extractor/Scripts/mangakiss.js",
            "extractor/Scripts/mangakakalot.js", "extractor/Scripts/readopm.js",
            "extractor/Scripts/readblackclover.js", "extractor/Scripts/kiryuu.js",
            "extractor/Scripts/webtoons.js", "extractor/Scripts/mangatown.js",
            "extractor/Scripts/loveheaven.js", "extractor/Scripts/fanfox.js",
            "extractor/Scripts/weebcentral.js", "extractor/Scripts/mangaball.js",
            "extractor/Scripts/mangabuddy.js", "extractor/Scripts/mangago.js",
            "extractor/Scripts/mangafire.js", "extractor/index.js"
        )
        try {
            val css = assets.open("extractor/Styles/md-style.css").bufferedReader().use { it.readText() }
            web.evaluateJavascript("(function(){var s=document.createElement('style');s.textContent=" +
                JSONObject.quote(css) + ";(document.head||document.documentElement).appendChild(s);})();", null)
            files.forEach { path ->
                val source = assets.open(path).bufferedReader().use { it.readText() }
                web.evaluateJavascript(source, null)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Extractor load failed: " + e.message, Toast.LENGTH_LONG).show()
        }
    }

    private fun showDownloadProgress(label: String, progress: Int) {
        downloadStatus.visibility = View.VISIBLE
        downloadProgress.visibility = View.VISIBLE
        downloadStatus.text = if (progress in 0..100) "$label — $progress%" else label
        downloadProgress.isIndeterminate = progress !in 0..100
        if (progress in 0..100) downloadProgress.progress = progress
    }

    private fun validReferer(referer: String, pageHost: String?): Boolean = try {
        val parsed = Uri.parse(referer)
        parsed.scheme == "https" && parsed.host.equals(pageHost, ignoreCase = true)
    } catch (_: Exception) { false }

    private fun isPublicHost(host: String): Boolean {
        if (host.isBlank() || host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".internal")) return false
        return try {
            InetAddress.getAllByName(host).all { !isPrivateAddress(it) }
        } catch (_: Exception) { false }
    }

    private fun requestUrl(rawUrl: String, referer: String, binary: Boolean, pageHost: String?, userAgent: String): String {
        if (!validReferer(referer, pageHost)) throw SecurityException("Invalid manga page origin")
        var target = URL(rawUrl)
        require(target.protocol == "https" && target.userInfo == null && isPublicHost(target.host)) {
            "Only public HTTPS download URLs are allowed"
        }
        for (redirect in 0..5) {
            val connection = (target.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 25000
                setRequestProperty("User-Agent", userAgent)
                val referrerUrl = URL(referer)
                val requestReferer = if (target.host.equals(referrerUrl.host, ignoreCase = true)) {
                    referer
                } else {
                    "${referrerUrl.protocol}://${referrerUrl.authority}/"
                }
                setRequestProperty("Referer", requestReferer)
                // Match browser credential scoping: only cookies for the target host.
                CookieManager.getInstance().getCookie(target.toString())?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("Cookie", it)
                }
            }
            var reusable = false
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    if (redirect == 5) throw IllegalStateException("Too many download redirects")
                    val location = connection.getHeaderField("Location") ?: throw IllegalStateException("Redirect destination missing")
                    target = URL(target, location)
                    require(target.protocol == "https" && target.userInfo == null && isPublicHost(target.host)) {
                        "Redirect to insecure or private address blocked"
                    }
                    continue
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code while fetching manga content")
                val maxBytes = if (binary) 16 * 1024 * 1024 else 8 * 1024 * 1024
                val bytes = connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > maxBytes) throw IllegalStateException("Download response exceeds the safety size limit")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                reusable = true
                return if (binary) Base64.encodeToString(bytes, Base64.NO_WRAP) else bytes.toString(Charsets.UTF_8)
            } finally {
                if (!reusable) connection.disconnect()
            }
        }
        throw IllegalStateException("Unable to complete download request")
    }

    private class SaveSession(val uri: Uri, val out: java.io.OutputStream) { var total = 0L }
    private val saves = java.util.concurrent.ConcurrentHashMap<String, SaveSession>()
    private val maxOutputBytes = 1024L * 1024 * 1024

    private fun isPrivateAddress(a: InetAddress): Boolean {
        if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress ||
            a.isSiteLocalAddress || a.isMulticastAddress) return true
        val b = a.address
        if (b.size == 4 && (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64) return true
        if (b.size == 16 && (b[0].toInt() and 0xFE) == 0xFC) return true
        return false
    }

    private fun saveBegin(sid: String, name: String, extension: String) {
        require(sid.isNotBlank() && !saves.containsKey(sid)) { "Bad save session" }
        val ext = extension.lowercase()
        require(ext == "pdf" || ext == "zip") { "Unsupported output format" }
        val safeName = name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").take(100).ifBlank { "manga" }
        val values = android.content.ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$safeName.$ext")
            put(MediaStore.Downloads.MIME_TYPE, if (ext == "pdf") "application/pdf" else "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Manga Downloader")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Unable to create output file")
        val out = contentResolver.openOutputStream(uri) ?: run {
            contentResolver.delete(uri, null, null)
            throw IllegalStateException("Unable to write output file")
        }
        saves[sid] = SaveSession(uri, out)
    }

    private fun saveChunk(sid: String, b64: String) {
        val s = saves[sid] ?: throw IllegalStateException("Unknown save session")
        try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            s.total += bytes.size
            require(s.total <= maxOutputBytes) { "Output file exceeds the 1 GB limit" }
            s.out.write(bytes)
        } catch (e: Exception) { saveAbort(sid); throw e }
    }

    private fun saveEnd(sid: String) {
        val s = saves.remove(sid) ?: throw IllegalStateException("Unknown save session")
        try {
            s.out.close()
            val storedBytes = contentResolver.openInputStream(s.uri)?.use { input ->
                val buffer = ByteArray(16 * 1024)
                var count = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    count += read
                }
                count
            } ?: throw IllegalStateException("Unable to verify saved output")
            if (storedBytes != s.total) throw IllegalStateException("Saved output verification failed")
            val updated = contentResolver.update(s.uri, android.content.ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }, null, null)
            if (updated <= 0) throw IllegalStateException("Unable to finalize the downloaded file")
        } catch (error: Exception) {
            try { s.out.close() } catch (_: Exception) { }
            contentResolver.delete(s.uri, null, null)
            throw error
        }
        runOnUiThread {
            Toast.makeText(this, "Saved to Downloads/Manga Downloader", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveAbort(sid: String) {
        saves.remove(sid)?.let {
            try { it.out.close() } catch (_: Exception) {}
            contentResolver.delete(it.uri, null, null)
        }
    }

    // Live progress for native background downloads, shown in the strip under the tabs.
    private var nativeProgressShown = false
    private val nativeProgressPoll = object : Runnable {
        override fun run() {
            try {
                bridgeExecutor.execute {
                    val jobs = try {
                        kotlinx.coroutines.runBlocking { MangaDatabase.get(this@MainActivity).jobs().getRecoverable() }
                    } catch (_: Exception) { emptyList() }
                    runOnUiThread { renderNativeProgress(jobs) }
                }
            } catch (_: Exception) { }
            uiHandler.postDelayed(this, 1000)
        }
    }

    private fun renderNativeProgress(jobs: List<DownloadJobEntity>) {
        if (isFinishing) return
        if (jobs.isEmpty()) {
            if (nativeProgressShown) {
                nativeProgressShown = false
                downloadStatus.visibility = View.GONE
                downloadProgress.visibility = View.GONE
            }
            return
        }
        val done = jobs.fold(0) { acc, job -> acc + job.completedImages }
        val total = jobs.fold(0) { acc, job -> acc + job.totalImages }
        val percent = if (total > 0) (done * 100 / total).coerceIn(0, 100) else 0
        nativeProgressShown = true
        val label = if (jobs.size == 1) "Downloading $done/$total pages" else "${jobs.size} downloads · $done/$total pages"
        if (total > 0 && done >= total) showDownloadProgress("Building file…", -1)
        else showDownloadProgress(label, percent)
    }

    override fun onResume() {
        super.onResume()
        downloadStatus.setOnClickListener { startActivity(Intent(this, DownloadsActivity::class.java)) }
        uiHandler.post(nativeProgressPoll)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(nativeProgressPoll)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList("tab_urls", ArrayList(tabs.map { it.url }))
        outState.putInt("active_tab", tabs.indexOf(activeTab).coerceAtLeast(0))
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        val web = activeTab?.webView
        if (web != null && web.canGoBack()) web.goBack()
        else if (tabs.size > 1 && activeTab != null) closeTab(activeTab!!)
        else super.onBackPressed()
    }

    override fun onDestroy() {
        saves.keys.toList().forEach { saveAbort(it) }
        // Native WorkManager downloads are independent of this Activity lifecycle.
        uiHandler.removeCallbacksAndMessages(null)
        bridgeExecutor.shutdownNow()
        tabs.forEach { it.webView.stopLoading(); it.webView.destroy() }
        tabs.clear()
        super.onDestroy()
    }
}
