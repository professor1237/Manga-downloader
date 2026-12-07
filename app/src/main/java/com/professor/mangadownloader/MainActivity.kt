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
        val webView: WebView,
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
    private val bridgeExecutor = Executors.newFixedThreadPool(2)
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
        findViewById<Button>(R.id.newTabButton).setOnClickListener { addTab("") }
        addressBar.setOnEditorActionListener { _, _, _ -> loadAddress(); true }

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
    }

    private fun addTab(url: String) {
        val web = WebView(this)
        val tab = BrowserTab(nextTabId++, web)
        configureWebView(tab)
        tabs.add(tab)
        webContainer.addView(web, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        switchTab(tab)
        if (url.isNotBlank()) loadUrl(tab, url) else {
            tab.url = ""
            addressBar.setText("")
        }
        persistTabs()
    }

    private fun switchTab(tab: BrowserTab) {
        activeTab = tab
        tabs.forEach { it.webView.visibility = if (it === tab) View.VISIBLE else View.GONE }
        addressBar.setText(tab.url)
        renderTabs()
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
