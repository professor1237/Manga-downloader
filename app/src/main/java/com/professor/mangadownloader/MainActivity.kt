package com.professor.mangadownloader

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.content.Intent
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import android.util.Base64
import java.net.HttpURLConnection
import java.net.URL
import java.io.ByteArrayOutputStream

class MainActivity : AppCompatActivity() {
    private lateinit var browser: WebView
    private lateinit var addressBar: EditText
    private var injectedUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)

        addressBar = findViewById(R.id.addressBar)
        browser = findViewById(R.id.browser)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(browser, true)
        browser.settings.javaScriptEnabled = true
        browser.settings.domStorageEnabled = true
        browser.settings.loadsImagesAutomatically = true
        browser.settings.javaScriptCanOpenWindowsAutomatically = true
        browser.webChromeClient = WebChromeClient()
        browser.addJavascriptInterface(ExtractorBridge(), "MangaNative")
        browser.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                addressBar.setText(url)
                if (url != injectedUrl && (url.startsWith("https://") || url.startsWith("http://"))) {
                    injectedUrl = url
                    injectExtractor()
                }
            }
        }
        findViewById<Button>(R.id.goButton).setOnClickListener { loadAddress() }
        addressBar.setText("https://")
        if (savedInstanceState == null) browser.loadUrl("https://") else browser.restoreState(savedInstanceState)
    }

    private fun loadAddress() {
        var url = addressBar.text.toString().trim()
        if (url.isBlank()) return
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
        browser.loadUrl(url)
    }

    private fun injectExtractor() {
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
            browser.evaluateJavascript("(function(){var s=document.createElement('style');s.textContent=" + org.json.JSONObject.quote(css) + ";(document.head||document.documentElement).appendChild(s);})();", null)
            files.forEach { path ->
                val source = assets.open(path).bufferedReader().use { it.readText() }
                browser.evaluateJavascript(source, null)
            }
            browser.evaluateJavascript(
                "window.downloadFile=function(body,filename,extension){var bytes=body instanceof Uint8Array?body:new Uint8Array(body);var bin='';for(var i=0;i<bytes.length;i+=0x8000){bin+=String.fromCharCode.apply(null,bytes.subarray(i,i+0x8000));}MangaNative.saveFile(btoa(bin),filename,extension);};" +
                "(function(){document.addEventListener('click',function(e){var b=e.target.closest('button');if(b&&(/pdf|zip|download/i).test(b.textContent||'')){MangaNative.startDownload((b.textContent||'Manga download').trim());}},true);var obs=new MutationObserver(function(){var p=document.querySelector('.md-progress-bar');if(p&&p.offsetParent!==null){var n=parseFloat(p.style.width)||0;MangaNative.reportProgress(Math.round(n));}});obs.observe(document.documentElement,{subtree:true,childList:true,attributes:true,attributeFilter:['style','class']});})();",
                null
            )
        } catch (e: Exception) {
            Toast.makeText(this, "Extractor load failed: " + e.message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        browser.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (::browser.isInitialized && browser.canGoBack()) browser.goBack() else super.onBackPressed()
    }

    inner class ExtractorBridge {
        @JavascriptInterface fun fetchText(url: String, referer: String): String = request(url, referer, false)
        @JavascriptInterface fun fetchImage(url: String, referer: String): String = request(url, referer, true)

        private fun request(url: String, referer: String, binary: Boolean): String {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20000
                readTimeout = 30000
                setRequestProperty("User-Agent", browser.settings.userAgentString)
                if (referer.isNotBlank()) setRequestProperty("Referer", referer)
                CookieManager.getInstance().getCookie(url)?.let { setRequestProperty("Cookie", it) }
            }
            return try {
                val code = connection.responseCode
                if (code !in 200..299) throw IllegalStateException("HTTP " + code + " for " + url)
                connection.getHeaderFields()["Set-Cookie"]?.forEach { CookieManager.getInstance().setCookie(url, it) }
                val bytes = connection.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    input.copyTo(out)
                    out.toByteArray()
                }
                if (binary) Base64.encodeToString(bytes, Base64.NO_WRAP) else bytes.toString(Charsets.UTF_8)
            } finally { connection.disconnect() }
        }

        @JavascriptInterface fun saveFile(base64: String, name: String, extension: String) {
            try {
                val safeName = name.replace(Regex("[^a-zA-Z0-9._ -]"), "_").take(100).ifBlank { "manga" }
                val ext = extension.lowercase()
                val mime = if (ext == "pdf") "application/pdf" else "application/zip"
                val values = android.content.ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "$safeName.$ext")
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Downloads.RELATIVE_PATH, "Download/Manga Downloader")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Unable to create output file")
                contentResolver.openOutputStream(uri)?.use { it.write(Base64.decode(base64, Base64.DEFAULT)) }
                    ?: throw IllegalStateException("Unable to write output file")
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Saved: $safeName.$ext", Toast.LENGTH_SHORT).show()
                    val done = Intent(this@MainActivity, DownloadService::class.java).apply { action = DownloadService.ACTION_FINISH }
                    startService(done)
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this@MainActivity, "Save failed: " + e.message, Toast.LENGTH_LONG).show() }
            }
        }
    }
}
