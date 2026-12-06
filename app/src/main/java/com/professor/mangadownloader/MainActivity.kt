package com.professor.mangadownloader
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.content.Intent
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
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
    private lateinit var browser: WebView
    private lateinit var addressBar: EditText
    private var injectedUrl: String? = null
    @Volatile private var currentPageHost: String? = null
    private val bridgeExecutor = Executors.newFixedThreadPool(3)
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        addressBar = findViewById(R.id.addressBar)
        browser = findViewById(R.id.browser)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(browser, true)
        browser.settings.javaScriptEnabled = true
        browser.settings.domStorageEnabled = true
        browser.settings.loadsImagesAutomatically = true
        browser.settings.javaScriptCanOpenWindowsAutomatically = true
        browser.webChromeClient = WebChromeClient()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            val origins = supportedDomains.flatMap { listOf("https://$it", "https://*.$it") }.toSet()
            WebViewCompat.addWebMessageListener(browser, "MangaNative", origins,
                object : WebViewCompat.WebMessageListener {
                    override fun onPostMessage(view: WebView, message: WebMessageCompat, sourceOrigin: Uri,
                        isMainFrame: Boolean, replyProxy: JavaScriptReplyProxy) {
                        val sourceHost = sourceOrigin.host?.lowercase()
                        if (!isMainFrame || sourceOrigin.scheme != "https" || !isSupportedHost(sourceHost) || sourceHost != currentPageHost) return
                        val req = try { JSONObject(message.data ?: return) } catch (_: Exception) { return }
                        val id = req.optString("id")
                        if (id.isBlank()) return
                        when (req.optString("cmd")) {
                            "startDownload" -> {
                                val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                                    action = DownloadService.ACTION_START
                                    putExtra(DownloadService.EXTRA_TITLE, req.optString("title", "Manga download"))
                                }
                                ContextCompat.startForegroundService(this@MainActivity, intent)
                                replyProxy.postMessage(JSONObject().put("id",id).put("ok",true).toString())
                            }
                            "reportProgress" -> {
                                val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                                    action = DownloadService.ACTION_PROGRESS
                                    putExtra(DownloadService.EXTRA_PROGRESS, req.optInt("progress",0))
                                }
                                startService(intent)
                                replyProxy.postMessage(JSONObject().put("id",id).put("ok",true).toString())
                            }
                            "fetchText","fetchImage","saveFile" -> bridgeExecutor.execute {
                                val result = try {
                                    val value = when(req.optString("cmd")) {
                                        "fetchText" -> requestUrl(req.optString("url"),req.optString("referrer"),false)
                                        "fetchImage" -> requestUrl(req.optString("url"),req.optString("referrer"),true)
                                        else -> { saveOutputFile(req.optString("base64"),req.optString("name"),req.optString("extension")); "saved" }
                                    }
                                    JSONObject().put("id",id).put("ok",true).put("value",value)
                                } catch(e:Exception) {
                                    JSONObject().put("id",id).put("ok",false).put("error",e.message ?: "Native request failed")
                                }
                                runOnUiThread { try { replyProxy.postMessage(result.toString()) } catch (_:Exception) {} }
                            }
                            else -> replyProxy.postMessage(JSONObject().put("id",id).put("ok",false).put("error","Unsupported command").toString())
                        }
                    }
                })
        } else Toast.makeText(this,"Update Android System WebView to use the secure extractor.",Toast.LENGTH_LONG).show()
        browser.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView,url: String,favicon: android.graphics.Bitmap?) {
                injectedUrl=null
                currentPageHost=try { Uri.parse(url).host?.lowercase() } catch (_:Exception) { null }
            }
            override fun onPageFinished(view: WebView,url: String) {
                addressBar.setText(url)
                if (isSupportedHost(currentPageHost) && url != injectedUrl) { injectedUrl=url; injectExtractor() }
            }
        }
        findViewById<Button>(R.id.goButton).setOnClickListener { loadAddress() }
        addressBar.setText("https://")
        if(savedInstanceState==null) browser.loadUrl("https://") else browser.restoreState(savedInstanceState)
    }
    private fun isSupportedHost(host:String?):Boolean = !host.isNullOrBlank() && supportedDomains.any { host==it || host.endsWith(".$it") }
    private fun loadAddress() {
        var url=addressBar.text.toString().trim()
        if(url.isBlank()) return
        if(!url.startsWith("http://") && !url.startsWith("https://")) url="https://$url"
        browser.loadUrl(url)
    }
    private fun injectExtractor() {
        val files=listOf("extractor/External/fflate.min.js","extractor/External/pdf-lib.min.js","extractor/android-shim.js","extractor/option_store.js","extractor/functions.js",
            "extractor/Scripts/template.js","extractor/Scripts/mangakiss.js","extractor/Scripts/mangakakalot.js","extractor/Scripts/readopm.js","extractor/Scripts/readblackclover.js",
            "extractor/Scripts/kiryuu.js","extractor/Scripts/webtoons.js","extractor/Scripts/mangatown.js","extractor/Scripts/loveheaven.js","extractor/Scripts/fanfox.js",
            "extractor/Scripts/weebcentral.js","extractor/Scripts/mangaball.js","extractor/Scripts/mangabuddy.js","extractor/Scripts/mangago.js","extractor/Scripts/mangafire.js","extractor/index.js")
        try {
            val css=assets.open("extractor/Styles/md-style.css").bufferedReader().use{it.readText()}
            browser.evaluateJavascript("(function(){var s=document.createElement('style');s.textContent="+JSONObject.quote(css)+";(document.head||document.documentElement).appendChild(s);})();",null)
            files.forEach { path -> browser.evaluateJavascript(assets.open(path).bufferedReader().use{it.readText()},null) }
            browser.evaluateJavascript(
                "window.downloadFile=function(body,filename,extension){var blob=body instanceof Blob?body:new Blob([body]);blob.arrayBuffer().then(function(buf){var bytes=new Uint8Array(buf),bin='';for(var i=0;i<bytes.length;i+=0x8000){bin+=String.fromCharCode.apply(null,bytes.subarray(i,i+0x8000));}return MangaNativeBridge.send('saveFile',{base64:btoa(bin),name:filename,extension:extension});}).catch(function(e){alert('Android save failed: '+e);});};"+
                "(function(){document.addEventListener('click',function(e){var b=e.target.closest('button');if(b&&(/pdf|zip|download/i).test(b.textContent||''))MangaNativeBridge.send('startDownload',{title:(b.textContent||'Manga download').trim()});},true);var obs=new MutationObserver(function(){var p=document.querySelector('.md-progress-bar');if(p&&p.offsetParent!==null)MangaNativeBridge.send('reportProgress',{progress:Math.round(parseFloat(p.style.width)||0)});});obs.observe(document.documentElement,{subtree:true,childList:true,attributes:true,attributeFilter:['style','class']});})();",null)
        } catch(e:Exception) { Toast.makeText(this,"Extractor load failed: "+e.message,Toast.LENGTH_LONG).show() }
    }
    private fun validReferer(ref:String):Boolean = try { Uri.parse(ref).let { it.scheme=="https" && it.host.equals(currentPageHost,true) } } catch(_:Exception){false}
    private fun isPublicHost(host:String):Boolean {
        if(host.isBlank() || host=="localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")) return false
        return try { InetAddress.getAllByName(host).all { !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isSiteLocalAddress && !it.isMulticastAddress } } catch(_:Exception){false}
    }
    private fun requestUrl(raw:String,ref:String,binary:Boolean):String {
        if(!validReferer(ref)) throw SecurityException("Invalid manga page origin")
        var target=URL(raw)
        require(target.protocol=="https" && target.userInfo==null && isPublicHost(target.host)) { "Only public HTTPS download URLs are allowed" }
        for (redirect in 0..5) {
            val connection=(target.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects=false; connectTimeout=15000; readTimeout=25000
                setRequestProperty("User-Agent",browser.settings.userAgentString); setRequestProperty("Referer",ref)
                if(target.host.equals(URL(ref).host,true)) CookieManager.getInstance().getCookie(target.toString())?.let{setRequestProperty("Cookie",it)}
            }
            try {
                val code=connection.responseCode
                if(code in 300..399) {
                    if(redirect==5) throw IllegalStateException("Too many redirects")
                    val location=connection.getHeaderField("Location") ?: throw IllegalStateException("Redirect destination missing")
                    target=URL(target,location)
                    require(target.protocol=="https" && target.userInfo==null && isPublicHost(target.host)) { "Redirect to insecure or private address blocked" }
                    continue
                }
                if(code !in 200..299) throw IllegalStateException("HTTP $code while fetching manga content")
                val limit=if(binary)45*1024*1024 else 8*1024*1024
                val bytes=connection.inputStream.use { input ->
                    val out=ByteArrayOutputStream(); val buffer=ByteArray(8192); var total=0
                    while(true){val n=input.read(buffer);if(n<0)break;total+=n;if(total>limit)throw IllegalStateException("Response exceeds safety size limit");out.write(buffer,0,n)}
                    out.toByteArray()
                }
                return if(binary) Base64.encodeToString(bytes,Base64.NO_WRAP) else bytes.toString(Charsets.UTF_8)
            } finally { connection.disconnect() }
        }
        throw IllegalStateException("Unable to complete download request")
    }
    private fun saveOutputFile(base64:String,name:String,extension:String) {
        require(base64.length<=65*1024*1024) { "Output exceeds safety size limit" }
        val safe=name.replace(Regex("[^a-zA-Z0-9._ -]"),"_").take(100).ifBlank{"manga"}
        val ext=extension.lowercase(); require(ext=="pdf" || ext=="zip") { "Unsupported output format" }
        val bytes=Base64.decode(base64,Base64.DEFAULT)
        val values=android.content.ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME,"$safe.$ext")
            put(MediaStore.Downloads.MIME_TYPE,if(ext=="pdf")"application/pdf" else "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH,"Download/Manga Downloader")
        }
        val uri=contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values) ?: throw IllegalStateException("Unable to create output file")
        try {
            contentResolver.openOutputStream(uri)?.use{it.write(bytes)} ?: throw IllegalStateException("Unable to write output file")
            runOnUiThread {
                Toast.makeText(this,"Saved: $safe.$ext",Toast.LENGTH_SHORT).show()
                startService(Intent(this,DownloadService::class.java).apply{action=DownloadService.ACTION_FINISH})
            }
        } catch(e:Exception) { contentResolver.delete(uri,null,null); throw e }
    }
    override fun onSaveInstanceState(outState:Bundle){browser.saveState(outState);super.onSaveInstanceState(outState)}
    @Deprecated("Deprecated in Android API")
    override fun onBackPressed(){if(::browser.isInitialized && browser.canGoBack())browser.goBack() else super.onBackPressed()}
    override fun onDestroy(){bridgeExecutor.shutdownNow();super.onDestroy()}
}
