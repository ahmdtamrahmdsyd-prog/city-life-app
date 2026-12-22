package com.mohmed.citylife

import android.content.Context
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceResponse
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.app.Activity
import java.net.URL

class MainActivity : Activity() {

    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.setBackgroundColor(Color.BLACK)
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.cacheMode = if (online()) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
        s.userAgentString = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        Log.i("CITYLIFE", "open " + SITE + " online=" + online() + " cache=" + s.cacheMode)

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                // Old WebViews miss a few built-ins the game uses; the game page is
                // served with a polyfill prepended so it runs there too.
                if (!u.contains("/play")) return null
                return try {
                    val conn = URL(u).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.setRequestProperty("User-Agent", web.settings.userAgentString)
                    if (conn.responseCode != 200) return null
                    val html = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                    val at = html.indexOf("<head", ignoreCase = true).let { i ->
                        if (i >= 0) html.indexOf('>', i) + 1 else 0
                    }
                    val out = html.substring(0, at) + "<script>" + polyfill() + "</script>" + html.substring(at)
                    Log.i("CITYLIFE", "play page served with polyfill (" + out.length + " bytes)")
                    WebResourceResponse("text/html", "utf-8", 200, "OK",
                        mapOf("Cache-Control" to "no-cache"), out.byteInputStream(Charsets.UTF_8))
                } catch (t: Throwable) {
                    Log.w("CITYLIFE", "polyfill inject failed: " + t.message)
                    null
                }
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                Log.i("CITYLIFE", "page finished: " + url)
                hideBars()
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                Log.w("CITYLIFE", "load error " + error?.errorCode + " " + error?.description + " for " + request?.url)
                if (request?.isForMainFrame == true && !triedCache) {
                    triedCache = true
                    web.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                    Log.i("CITYLIFE", "retrying from the WebView cache")
                    web.loadUrl(SITE)
                }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage?): Boolean {
                Log.i("CITYLIFE", "console: " + m?.message())
                return true
            }
        }
        setContentView(web)
        hideBars()
        web.loadUrl(SITE)
    }

    private var polyCache: String? = null
    private var triedCache = false

    private fun polyfill(): String {
        polyCache?.let { return it }
        val t = try {
            assets.open("polyfill.js").bufferedReader().use { it.readText() }
        } catch (e: Throwable) {
            ""
        }
        polyCache = t
        return t
    }

    private fun online(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (t: Throwable) {
            true
        }
    }

    private fun hideBars() {
        try {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
            if (Build.VERSION.SDK_INT >= 28) {
                window.attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        } catch (t: Throwable) {
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        try { web.destroy() } catch (t: Throwable) { }
        super.onDestroy()
    }

    companion object {
        const val SITE = "https://yalla-miami.mido-tamer.workers.dev/"
    }
}
