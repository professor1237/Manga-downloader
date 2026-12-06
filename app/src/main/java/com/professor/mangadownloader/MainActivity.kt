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
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private data class BrowserTab(
        val id: Int,
        val webView: WebView,
        var url: String = "https://",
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
    private val bridgeExecutor = Executors.newFixedThreadPool(3)
    private val uiHandler = Handler(Looper.getMainLooper())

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
        findViewById<Button>(R.id.newTabButton).setOnClickListener { addTab("https://") }
        addressBar.setOnEditorActionListener { _, _, _ -> loadAddress(); true }

        if (savedInstanceState == null) {
            addTab("https://")
        } else {
            val urls = savedInstanceState.getStringArrayList("tab_urls") ?: arrayListOf("https://")
            urls.forEach { addTab(it) }
            val selected = savedInstanceState.getInt("active_tab", 0).coerceIn(0, tabs.lastIndex)
            switchTab(tabs[selected])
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
    }

    private fun switchTab(tab: BrowserTab) {
        activeTab = tab
        tabs.forEach { it.webView.visibility = if (it === tab) View.VISIBLE else View.GONE }
        addressBar.setText(tab.url)
        renderTabs()
    }

    private fun closeTab(tab: BrowserTab) {
        if (tabs.size <= 1) {
            tab.webView.loadUrl("https://")
            tab.url = "https://"
            tab.host = null
            tab.injectedUrl = null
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
    }

    private fun renderTabs() {
        tabsContainer.removeAllViews()
        tabs.forEach { tab ->
            val label = tab.host?.removePrefix("www.") ?: "New tab"
            val button = Button(this).apply {
                text = (if (tab === activeTab) "● " else "") + label.take(17) + "  ×"
                isAllCaps = false
                textSize = 12f
                setOnClickListener { switchTab(tab) }
                setOnLongClickListener { closeTab(tab); true }
            }
            tabsContainer.addView(button, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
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
                            "startDownload" -> {
                                val title = req.optString("title", "Manga download").take(120)
                                runOnUiThread { showDownloadProgress(title, 0) }
                                val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                                    action = DownloadService.ACTION_START
                                    putExtra(DownloadService.EXTRA_TITLE, title)
                                }
                                ContextCompat.startForegroundService(this@MainActivity, intent)
                                replyProxy.postMessage(JSONObject().put("id", id).put("ok", true).toString())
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
                                ContextCompat.startForegroundService(this@MainActivity, intent)
                                replyProxy.postMessage(JSONObject().put("id", id).put("ok", true).toString())
                            }
                            "fetchText", "fetchImage", "saveFile" -> {
                                // Capture WebView-only values on the UI thread before dispatching work.
                                val userAgent = view.settings.userAgentString
                                bridgeExecutor.execute {
                                    val result = try {
                                        val value = when (req.optString("cmd")) {
                                            "fetchText" -> requestUrl(req.optString("url"), req.optString("referrer"), false, tab.host, userAgent)
                                            "fetchImage" -> requestUrl(req.optString("url"), req.optString("referrer"), true, tab.host, userAgent)
                                            else -> {
                                                saveOutputFile(req.optString("base64"), req.optString("name"), req.optString("extension"))
                                                "saved"
                                            }
                                        }
                                        JSONObject().put("id", id).put("ok", true).put("value", value)
                                    } catch (error: Exception) {
                                        JSONObject().put("id", id).put("ok", false)
                                            .put("error", error.message ?: "Native request failed")
                                    }
                                    runOnUiThread {
                                        try {
                                            if (req.optString("cmd") == "saveFile" && result.optBoolean("ok")) {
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

        web.webChromeClient = object : WebChromeClient() {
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
                tab.injectedUrl = null
                tab.host = try { Uri.parse(url).host?.lowercase() } catch (_: Exception) { null }
                tab.url = url
                if (activeTab === tab) {
                    addressBar.setText(url)
                    renderTabs()
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                tab.url = url
                if (activeTab === tab) addressBar.setText(url)
                if (isSupportedHost(tab.host) && url != tab.injectedUrl) {
                    tab.injectedUrl = url
                    injectExtractor(tab)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && activeTab === tab) {
                    Toast.makeText(this@MainActivity, "Page load failed: " + error.description, Toast.LENGTH_LONG).show()
                }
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
        tab.manualHost = parsed.host!!.lowercase()
        tab.webView.loadUrl(url)
    }

    private fun injectExtractor(tab: BrowserTab) {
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
            web.evaluateJavascript(
                "window.downloadFile=function(body,filename,extension){var blob=body instanceof Blob?body:new Blob([body]);blob.arrayBuffer().then(function(buf){var bytes=new Uint8Array(buf),bin='';for(var i=0;i<bytes.length;i+=0x8000){bin+=String.fromCharCode.apply(null,bytes.subarray(i,i+0x8000));}return MangaNativeBridge.send('saveFile',{base64:btoa(bin),name:filename,extension:extension});}).catch(function(e){console.error(e);alert('Android save failed: '+e);});};",
                null
            )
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
            InetAddress.getAllByName(host).all { address ->
                !address.isAnyLocalAddress && !address.isLoopbackAddress &&
                    !address.isLinkLocalAddress && !address.isSiteLocalAddress && !address.isMulticastAddress
            }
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
                setRequestProperty("Referer", referer)
                if (target.host.equals(URL(referer).host, ignoreCase = true)) {
                    CookieManager.getInstance().getCookie(target.toString())?.let { setRequestProperty("Cookie", it) }
                }
            }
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
                return if (binary) Base64.encodeToString(bytes, Base64.NO_WRAP) else bytes.toString(Charsets.UTF_8)
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException("Unable to complete download request")
    }

    private fun saveOutputFile(base64: String, name: String, extension: String) {
        // Base64 expands files by roughly 4/3. Keep a strict upper bound so a
        // single bridge message cannot exhaust the app (or System UI) heap.
        require(base64.length <= 48 * 1024 * 1024) { "Output file is too large for safe on-device processing (36 MB limit)" }
        val safeName = name.replace(Regex("[^a-zA-Z0-9._ -]"), "_").take(100).ifBlank { "manga" }
        val ext = extension.lowercase()
        require(ext == "pdf" || ext == "zip") { "Unsupported output format" }
        val mime = if (ext == "pdf") "application/pdf" else "application/zip"
        val values = android.content.ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$safeName.$ext")
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Manga Downloader")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Unable to create output file")
        try {
            // Feed the existing Base64 String directly to the decoder. Converting
            // it to a second byte[] would add another large allocation at save time.
            val asciiSource = object : java.io.InputStream() {
                private var index = 0
                override fun read(): Int =
                    if (index >= base64.length) -1 else base64[index++].code
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (length == 0) return 0
                    if (index >= base64.length) return -1
                    val count = minOf(length, base64.length - index)
                    for (i in 0 until count) buffer[offset + i] = base64[index++].code.toByte()
                    return count
                }
            }
            val input = android.util.Base64InputStream(asciiSource, Base64.DEFAULT)
            var total = 0L
            contentResolver.openOutputStream(uri)?.use { output ->
                input.use { source ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 36L * 1024 * 1024) { "Output file exceeds the 36 MB safety limit" }
                        output.write(buffer, 0, count)
                    }
                }
            } ?: throw IllegalStateException("Unable to write output file")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val completed = android.content.ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                contentResolver.update(uri, completed, null, null)
            }
            runOnUiThread {
                Toast.makeText(this, "Saved: $safeName.$ext", Toast.LENGTH_SHORT).show()
                startService(Intent(this, DownloadService::class.java).apply { action = DownloadService.ACTION_FINISH })
            }
        } catch (error: Exception) {
            contentResolver.delete(uri, null, null)
            throw error
        }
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
        bridgeExecutor.shutdownNow()
        tabs.forEach { it.webView.stopLoading(); it.webView.destroy() }
        tabs.clear()
        super.onDestroy()
    }
}
