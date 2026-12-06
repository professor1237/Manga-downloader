package com.professor.mangadownloader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private lateinit var browser: WebView
    private lateinit var addressBar: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }

        addressBar = findViewById(R.id.addressBar)
        browser = findViewById(R.id.browser)

        CookieManager.getInstance().setAcceptCookie(true)
        browser.settings.javaScriptEnabled = true
        browser.settings.domStorageEnabled = true
        browser.settings.loadsImagesAutomatically = true
        browser.webChromeClient = WebChromeClient()
        browser.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                addressBar.setText(url)
            }
        }
        browser.addJavascriptInterface(DownloadBridge(), "MangaDownloader")

        findViewById<Button>(R.id.goButton).setOnClickListener { loadAddress() }
        addressBar.setText("https://")
        if (savedInstanceState == null) browser.loadUrl("https://")
        else browser.restoreState(savedInstanceState)
    }

    private fun loadAddress() {
        var url = addressBar.text.toString().trim()
        if (url.isBlank()) return
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
        browser.loadUrl(url)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        browser.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onBackPressed() {
        if (::browser.isInitialized && browser.canGoBack()) browser.goBack() else super.onBackPressed()
    }

    inner class DownloadBridge {
        @JavascriptInterface
        fun enqueueImage(url: String, fileName: String, referer: String) {
            val cookies = CookieManager.getInstance().getCookie(url).orEmpty()
            val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                action = DownloadService.ACTION_ENQUEUE
                putExtra(DownloadService.EXTRA_URL, url)
                putExtra(DownloadService.EXTRA_NAME, fileName)
                putExtra(DownloadService.EXTRA_REFERER, referer)
                putExtra(DownloadService.EXTRA_COOKIE, cookies)
            }
            ContextCompat.startForegroundService(this@MainActivity, intent)
        }
    }
}
