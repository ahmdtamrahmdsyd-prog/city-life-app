package com.mohmed.citylife

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class MainActivity : Activity() {

    private lateinit var web: WebView
    private var lastRemoteError = ""
    private var lastHttpError: String? = null
    private lateinit var www: File
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("kornish", Context.MODE_PRIVATE) }
    private var server: LocalServer? = null
    private var errorView: TextView? = null
    @Volatile
    private var usingLocal = false
    @Volatile
    private var updating = false
    @Volatile
    private var lastCheck = 0L

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        POLYFILL_JS = polyfillSource()
        Log.i("KORNISH", "polyfill bytes=" + POLYFILL_JS.length)
        Log.i("KORNISH", "CITY LIFE build " + packageManager.getPackageInfo(packageName, 0).versionName + " (" + packageManager.getPackageInfo(packageName, 0).versionCode + ")")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        www = File(filesDir, "www")

        web = WebView(this)
        web.setBackgroundColor(Color.BLACK)
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.overScrollMode = View.OVER_SCROLL_NEVER
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.allowFileAccess = true
        s.allowContentAccess = true
        s.mediaPlaybackRequiresUserGesture = false
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.displayZoomControls = false
        if (Build.VERSION.SDK_INT >= 16) {
            s.allowFileAccessFromFileURLs = true
            s.allowUniversalAccessFromFileURLs = true
        }
        if (Build.VERSION.SDK_INT >= 21) {
            s.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage?): Boolean {
                Log.i("KORNISH", "console: ${m?.message()} @${m?.sourceId()}:${m?.lineNumber()}")
                return true
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                if (!request.isForMainFrame) return null
                if (!url.startsWith(REMOTE)) return null
                return try {
                    val bytes = httpGet(URL(url), 20000) ?: return null
                    val html = String(bytes, Charsets.UTF_8)
                    val head = html.indexOf("<head", ignoreCase = true)
                    val at = if (head >= 0) html.indexOf('>', head) + 1 else 0
                    val injected = html.substring(0, at) + "<script>" + DIAGNOSTICS_JS + "</script>" + html.substring(at)
                    WebResourceResponse("text/html", "utf-8", 200, "OK",
                        mapOf("Cache-Control" to "no-cache"), injected.byteInputStream(Charsets.UTF_8))
                } catch (t: Throwable) {
                    Log.w("KORNISH", "intercept failed: " + t.message)
                    null
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                view?.evaluateJavascript(POLYFILL_JS, null)
                super.onPageStarted(view, url, favicon)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                Log.i("KORNISH", "page finished: $url")
                hideSystemBars()
                if (prefs.getBoolean("pendingVerify", false)) verifyUpdate(view)
                if (intent?.getBooleanExtra("autoplay", false) == true) {
                    view?.evaluateJavascript(AUTOPLAY_JS, null)
                }
            }

            override fun onReceivedError(view: WebView?, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?) {
                Log.e("KORNISH", "load error ${error?.errorCode} ${error?.description} for ${request?.url}")
                if (request?.isForMainFrame == true) {
                    if (!usingLocal && !web.url.isNullOrEmpty()) {
                        startLocalFallback()
                    } else {
                        showError("${error?.errorCode} ${error?.description}")
                    }
                }
            }

            override fun onReceivedHttpError(view: WebView?, request: android.webkit.WebResourceRequest?, response: android.webkit.WebResourceResponse?) {
                Log.e("KORNISH", "http ${response?.statusCode} for ${request?.url}")
            }
        }
        val root = FrameLayout(this)
        root.addView(web, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        errorView = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#051c2a"))
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(48, 48, 48, 48)
            visibility = View.GONE
        }
        root.addView(errorView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)

        // Local first: the copy packed inside the APK opens instantly and works
        // without internet. A background check then pulls any newer build from
        // the site and reloads, so an update shows up on the next open.
        io.execute {
            val ready = try {
                applyPendingUpdate()
                if (prefs.getInt("assets", 0) != ASSET_VERSION || !File(www, "index.html").isFile) {
                    extractBundled()
                }
                true
            } catch (t: Throwable) {
                Log.w("KORNISH", "bundled copy failed: " + t.message)
                false
            }
            if (!ready) {
                main.post { web.loadUrl(REMOTE) }
                return@execute
            }
            val srv = LocalServer(www, orderedSources(), { remotePath(it) })
            server = srv
            val port = try { srv.start() } catch (t: Throwable) { -1 }
            if (port <= 0) {
                main.post { web.loadUrl(REMOTE) }
                return@execute
            }
            main.post {
                Log.i("KORNISH", "opening bundled copy on port $port")
                web.loadUrl("http://127.0.0.1:$port/index.html")
                main.postDelayed({ scheduleUpdate() }, 5000)
            }
        }
    }

    private fun startLocalFallback() {
        if (usingLocal) return
        usingLocal = true
        io.execute {
            val ready = try {
                if (!File(www, "index.html").isFile) extractBundled()
                true
            } catch (t: Throwable) {
                false
            }
            if (!ready) {
                main.post { showError("مفيش نسخة محفوظة جوه التطبيق") }
                return@execute
            }
            val srv = LocalServer(www, orderedSources(), { remotePath(it) })
            server = srv
            val port = try { srv.start() } catch (t: Throwable) { -1 }
            if (port <= 0) {
                main.post { showError("مش قادر أشغّل النسخة المحفوظة") }
                return@execute
            }
            main.post {
                Log.i("KORNISH", "falling back to bundled copy on port $port")
                web.loadUrl("http://127.0.0.1:$port/index.html")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (System.currentTimeMillis() - lastCheck > 5 * 60 * 1000L) scheduleUpdate()
    }

    override fun onDestroy() {
        try { server?.stop() } catch (t: Throwable) { }
        try { web.destroy() } catch (t: Throwable) { }
        io.shutdownNow()
        super.onDestroy()
    }

    /**
     * A build pulled from the server is only kept if the page comes up healthy.
     * If the game cannot find its canvas or controls, the previous copy goes back.
     */
    private fun verifyUpdate(view: WebView?) {
        main.postDelayed({
            val check = "(function(){try{var d=document;" +
                "try{var f=document.getElementById('g');if(f&&f.contentDocument)d=f.contentDocument}catch(e){}" +
                "var c=d.querySelector('canvas');var im=d.querySelector('img');" +
                "var t=(d.body&&d.body.innerText||'');" +
                "return (c||im||t.length>0)?'ok':'bad'}catch(e){return 'bad'}})()"
            try {
                view?.evaluateJavascript(check) { res ->
                    val ok = res != null && res.contains("ok")
                    Log.i("KORNISH", "update health: " + res)
                    if (ok) {
                        prefs.edit().putBoolean("pendingVerify", false).apply()
                        File(filesDir, "www.old").deleteRecursively()
                    } else {
                        rollbackUpdate("health check failed")
                    }
                }
            } catch (t: Throwable) {
                rollbackUpdate("health check threw " + t.message)
            }
        }, 25000)
    }

    private fun rollbackUpdate(reason: String) {
        val old = File(filesDir, "www.old")
        if (!old.isDirectory) {
            Log.w("KORNISH", "rollback skipped, no previous copy: " + reason)
            return
        }
        Log.w("KORNISH", "rollback to previous copy: " + reason)
        val bad = File(filesDir, "www.bad")
        bad.deleteRecursively()
        if (www.renameTo(bad)) {
            old.renameTo(www)
            bad.deleteRecursively()
        } else {
            old.copyRecursively(www, true)
            old.deleteRecursively()
        }
        prefs.edit()
            .putBoolean("pendingVerify", false)
            .putString("blockedHash", prefs.getString("lastRemoteHash", ""))
            .apply()
        main.post { web.reload() }
    }

    private fun scheduleUpdate() {
        if (updating) return
        updating = true
        io.execute {
            try { checkUpdates() } catch (t: Throwable) { } finally { updating = false }
        }
    }

    private fun showError(detail: String) {
        main.post {
            errorView?.apply {
                text = "التطبيق مش قادر يشغّل اللعبة\n\n" +
                    (if (lastRemoteError.isNotEmpty()) "آخر محاولة: " + lastRemoteError + "\n\n" else "") +
                    "إصدار WebView: " + webViewVersionText() + "\n" +
                    "التفاصيل: " + detail + "\n\n" +
                    "حدّث «Android System WebView» من Google Play وجرّب تاني."
                visibility = View.VISIBLE
            }
        }
    }

    private fun webViewVersionText(): String {
        return try {
            val pkg = WebView.getCurrentWebViewPackage()
            if (pkg == null) "غير معروف" else pkg.packageName + " " + pkg.versionName
        } catch (t: Throwable) {
            "غير معروف"
        }
    }

    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
            )
    }

    // ---- bundled, encrypted game files -------------------------------------

    private fun extractBundled() {
        if (www.exists()) www.deleteRecursively()
        www.mkdirs()
        var failed = 0
        assets.open("manifest.txt").bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val parts = line.split('|')
                if (parts.size < 4) continue
                val name = parts[0]
                if (name.contains("..") || name.startsWith("/")) continue
                try {
                    val bytes = Vault.decrypt(assets, parts[3] + ".bin")
                    val out = File(www, name)
                    out.parentFile?.mkdirs()
                    out.writeBytes(bytes)
                } catch (t: Throwable) {
                    failed++
                    Log.e("KORNISH", "extract failed for $name: " + t.message)
                }
            }
        }
        Log.i("KORNISH", "extracted, failures=$failed")
        val index = File(www, "index.html")
        if (!index.isFile) throw IOException("no index")
        // Hash the file as it came from the server, before the polyfill is added,
        // otherwise the very first launch looks like a server update.
        val serverHash = sha256(index.readBytes())
        patchIndex(index)
        // The game runs inside an iframe, so it needs the polyfills in its own page.
        patchIndex(File(www, "play.html"))
        prefs.edit()
            .putInt("assets", ASSET_VERSION)
            .putString("indexHash", serverHash)
            .remove("etags")
            .apply()
    }

    /** Packs are cached on disk; a new game build invalidates them. */
    private fun dropStalePacks() {
        val code = File(www, "game.js")
        if (!code.isFile) return
        val hash = sha256(code.readBytes())
        if (hash == prefs.getString("gameHash", "")) return
        var removed = 0
        www.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("pack-")) {
                if (f.delete()) removed++
            }
        }
        prefs.edit().putString("gameHash", hash).apply()
        Log.i("KORNISH", "packs cache reset, removed $removed")
    }

    /** Swap in a copy downloaded during an earlier session. */
    private fun applyPendingUpdate() {
        if (!prefs.getBoolean("pendingApply", false)) return
        val fresh = File(filesDir, "www.new")
        if (!File(fresh, "index.html").isFile) {
            fresh.deleteRecursively()
            prefs.edit().putBoolean("pendingApply", false).apply()
            return
        }
        Log.i("KORNISH", "update: applying the downloaded copy")
        // Keep anything the old copy has that the update does not carry - above
        // all the downloaded pack cache, which must survive an update.
        try {
            www.listFiles()?.forEach { f ->
                val target = File(fresh, f.name)
                if (f.isFile && !target.exists()) f.copyTo(target, overwrite = false)
            }
        } catch (t: Throwable) {
            Log.w("KORNISH", "update: could not carry over cached files: " + t.message)
        }
        val old = File(filesDir, "www.old")
        old.deleteRecursively()
        if (www.isDirectory && !www.renameTo(old)) {
            Log.w("KORNISH", "update: could not move the old copy, keeping it")
            fresh.deleteRecursively()
            prefs.edit().putBoolean("pendingApply", false).apply()
            return
        }
        if (!fresh.renameTo(www)) {
            old.renameTo(www)
            prefs.edit().putBoolean("pendingApply", false).apply()
            return
        }
        shrinkBigImages(www)
        prefs.edit().putBoolean("pendingApply", false).putBoolean("pendingVerify", true).apply()
    }

    /** Where a bundled file lives on the site (the site serves / and /play). */
    private fun remotePath(local: String): String = when (local) {
        "index.html" -> ""
        "play.html" -> "play"
        else -> local
    }

    // ---- server update check ----------------------------------------------

    private fun checkUpdates() {
        lastCheck = System.currentTimeMillis()
        val remoteIndex = remoteGet("index.html", 20000) ?: return
        val hash = sha256(remoteIndex)

        val paths = LinkedHashSet<String>()
        assets.open("manifest.txt").bufferedReader().useLines { lines ->
            lines.forEach { if (it.isNotBlank()) paths.add(it.substringBefore('|')) }
        }
        paths.addAll(parseRefs(remoteIndex))

        val etags = HashMap<String, String>()
        prefs.getString("etags", "")?.lineSequence()?.forEach { line ->
            val cut = line.indexOf('|')
            if (cut > 0) etags[line.substring(0, cut)] = line.substring(cut + 1)
        }

        if (hash == prefs.getString("blockedHash", "")) {
            Log.w("KORNISH", "update: server build marked bad, staying on packaged copy")
            return
        }
        // A change to app.js alone would not move the index hash, so the two files
        // that carry the game are also compared by their server tags.
        val mainTags = StringBuilder()
        for (name in arrayOf("index.html", "play.html", "game.js")) {
            val tag = remoteEtag(remotePath(name)) ?: ""
            mainTags.append(name).append('|').append(tag).append('\n')
        }
        val tagsSame = mainTags.toString() == prefs.getString("mainTags", "")
        if (hash == prefs.getString("indexHash", "") && tagsSame) {
            // Nothing changed. If we never recorded the server's file tags, record
            // them now (headers only, no file bodies) so the next real update only
            // downloads the files that actually changed.
            if (etags.isEmpty()) {
                val primed = StringBuilder()
                for (path in paths) {
                    val tag = remoteEtag(remotePath(path)) ?: continue
                    primed.append(path).append('|').append(tag).append('\n')
                }
                if (primed.isNotEmpty()) prefs.edit().putString("etags", primed.toString()).apply()
                prefs.edit().putString("mainTags", mainTags.toString()).apply()
            }
            return
        }

        Log.i("KORNISH", "update: server changed, syncing all files (webview major=" + webViewMajor() + ")")

        val tmp = File(filesDir, "www.new")
        tmp.deleteRecursively()
        if (!tmp.mkdirs()) return
        val fresh = StringBuilder()
        for (path in paths) {
            val dest = File(tmp, path)
            dest.parentFile?.mkdirs()
            val current = File(www, path)
            val tag = remoteEtag(remotePath(path))
            if (tag != null && tag == etags[path] && current.isFile) {
                current.copyTo(dest, overwrite = true)
            } else {
                val bytes = remoteGet(remotePath(path), 60000)
                if (bytes == null) {
                    tmp.deleteRecursively()
                    return
                }
                dest.writeBytes(bytes)
                if (path == "index.html" || path == "play.html") patchIndex(dest)
            }
            if (tag != null) fresh.append(path).append('|').append(tag).append('\n')
        }

        // Never swap files under a running page: the game is reading packs from
        // this folder. The new copy is applied on the next cold start instead,
        // which is also what the user expects ("close and open to update").
        prefs.edit().putString("indexHash", hash).putString("etags", fresh.toString())
            .putString("mainTags", mainTags.toString())
            .putString("lastRemoteHash", hash).putBoolean("pendingApply", true).apply()
        Log.i("KORNISH", "update: downloaded " + paths.size + " files, applying on next open")
    }

    /**
     * Old Android WebViews miss a few newer built-ins the game uses. The page is
     * patched once, in place, so the polyfill also covers files pulled from the
     * server later on.
     */
    private fun polyfillSource(): String {
        return try {
            assets.open("polyfill.js").bufferedReader().use { it.readText() }
        } catch (t: Throwable) {
            Log.w("KORNISH", "polyfill asset missing: " + t.message)
            ""
        }
    }

    private fun patchIndex(file: File) {
        try {
            val text = file.readText(Charsets.UTF_8)
            if (text.contains(POLYFILL_MARK)) return
            // The page has no <head>, so the script goes right after <html ...>;
            // putting it before the doctype makes the browser drop it.
            val htmlTag = text.indexOf("<html", ignoreCase = true)
            val headTag = text.indexOf("<head", ignoreCase = true)
            val at = when {
                htmlTag >= 0 -> text.indexOf('>', htmlTag) + 1
                headTag >= 0 -> text.indexOf('>', headTag) + 1
                else -> 0
            }
            val script = "<script>" + POLYFILL_JS + "</script>"
            val patched = text.substring(0, at) + script + text.substring(at)
            file.writeText(patched, Charsets.UTF_8)
        } catch (t: Throwable) {
            Log.w("KORNISH", "polyfill patch failed: " + t.message)
        }
    }

    private fun parseRefs(index: ByteArray): List<String> {
        val html = String(index, Charsets.UTF_8)
        val out = ArrayList<String>()
        val re = Regex("(?:src|href)\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val raw = m.groupValues[1]
            if (raw.startsWith("http://") || raw.startsWith("https://") || raw.startsWith("data:") || raw.startsWith("#")) continue
            val clean = raw.substringBefore('?').substringBefore('#').trimStart('/')
            if (clean.isNotEmpty() && !clean.contains("..")) out.add(clean)
        }
        return out
    }

    private fun headers(conn: HttpURLConnection) {
        // The game host only answers browser-shaped requests; without these it
        // returns a 403 "not available" page instead of the real file.
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Referer", REMOTE)
        conn.setRequestProperty("Accept", "*/*")
        conn.setRequestProperty("Accept-Language", "ar-EG,ar;q=0.9,en;q=0.8")
        conn.setRequestProperty("Sec-Fetch-Dest", "script")
        conn.setRequestProperty("Sec-Fetch-Mode", "no-cors")
        conn.setRequestProperty("Sec-Fetch-Site", "same-origin")
        val sess = prefs.getString("sess", "")
        if (!sess.isNullOrEmpty()) conn.setRequestProperty("Cookie", "sf_sess=$sess")
    }

    private fun rememberSession(conn: HttpURLConnection) {
        for (h in 1..12) {
            val raw = conn.getHeaderField("Set-Cookie") ?: break
            if (raw.contains("sf_sess=")) {
                val v = raw.substringAfter("sf_sess=").substringBefore(';')
                if (v.isNotEmpty()) prefs.edit().putString("sess", v).apply()
                return
            }
        }
        val all = conn.headerFields?.entries?.firstOrNull { it.key?.equals("Set-Cookie", true) == true }?.value
        if (all != null) for (raw in all) {
            if (raw.contains("sf_sess=")) {
                val v = raw.substringAfter("sf_sess=").substringBefore(';')
                if (v.isNotEmpty()) prefs.edit().putString("sess", v).apply()
                return
            }
        }
    }

    /** Try every mirror in turn; remember the one that answered. */
    private fun remoteGet(path: String, timeout: Int): ByteArray? {
        val order = orderedSources()
        for (base in order) {
            val url = base + path
            val bytes = httpGet(URL(url), timeout)
            if (bytes != null && bytes.isNotEmpty()) {
                if (prefs.getString("goodSource", "") != base) {
                    prefs.edit().putString("goodSource", base).apply()
                    Log.i("KORNISH", "source switched to " + base)
                }
                return bytes
            }
            Log.w("KORNISH", "source failed: " + url)
            lastRemoteError = url + " | " + (lastHttpError ?: "no response")
        }
        return null
    }

    private fun orderedSources(): List<String> {
        val good = prefs.getString("goodSource", "") ?: ""
        val list = ArrayList<String>()
        if (good.isNotEmpty() && SOURCES.contains(good)) list.add(good)
        for (s0 in SOURCES) if (!list.contains(s0)) list.add(s0)
        return list
    }

    private fun remoteEtag(path: String): String? {
        for (base in orderedSources()) {
            val tag = httpEtag(URL(base + path))
            if (tag != null) return tag
        }
        return null
    }


    private fun httpGet(url: URL, timeout: Int): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = timeout
            conn.readTimeout = timeout
            conn.instanceFollowRedirects = true
            headers(conn)
            conn.setRequestProperty("Cache-Control", "no-cache")
            val code = conn.responseCode
            if (code != 200) {
                lastHttpError = "HTTP " + code
                return null
            }
            rememberSession(conn)
            conn.inputStream.use { it.readBytes() }
        } catch (t: Throwable) {
            lastHttpError = (t.javaClass.simpleName + ": " + t.message)
            null
        } finally {
            try { conn?.disconnect() } catch (t: Throwable) { }
        }
    }

    private fun httpEtag(url: URL): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "HEAD"
            conn.connectTimeout = 12000
            conn.readTimeout = 12000
            conn.instanceFollowRedirects = true
            headers(conn)
            if (conn.responseCode != 200) return null
            conn.getHeaderField("ETag") ?: conn.getHeaderField("etag")
        } catch (t: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (t: Throwable) { }
        }
    }

    /**
     * Some WebViews cannot decode very large WebP images. Any .webp over 400 KB
     * is re-encoded once as a JPEG (max 1024 px wide) under the same file name;
     * LocalServer serves it with the matching content type.
     */
    private fun shrinkBigImages(dir: File) {
        try {
            val files = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".webp") && it.length() > 400_000 }.toList()
            for (f in files) {
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(f.absolutePath, bounds)
                    if (bounds.outWidth <= 0) continue
                    var sample = 1
                    while (bounds.outWidth / sample > 1024) sample *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val bmp: Bitmap = BitmapFactory.decodeFile(f.absolutePath, opts) ?: continue
                    FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 85, out) }
                    bmp.recycle()
                    Log.i("KORNISH", "shrunk " + f.name + " -> " + f.length() + " bytes")
                } catch (t: Throwable) {
                    Log.w("KORNISH", "shrink failed for " + f.name + ": " + t.message)
                }
            }
        } catch (t: Throwable) {
            Log.w("KORNISH", "shrink pass failed: " + t.message)
        }
    }

    private fun webViewMajor(): Int {
        return try {
            val ua = WebSettings.getDefaultUserAgent(this)
            val m = Regex("Chrome/(\\d+)").find(ua)
            m?.groupValues?.get(1)?.toIntOrNull() ?: 0
        } catch (t: Throwable) {
            0
        }
    }

    private fun sha256(bytes: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(d.size * 2)
        for (b in d) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    companion object {
        const val REMOTE = "https://yalla-miami.mido-tamer.workers.dev/"
        // The workers.dev domain is blocked by some Egyptian carriers, so every
        // request walks this list and the first source that answers is kept.
        val SOURCES = arrayOf(
            "https://yalla-miami.mido-tamer.workers.dev/",
            "https://raw.githubusercontent.com/ahmdtamrahmdsyd-prog/city-life-mirror/main/",
            "https://cdn.jsdelivr.net/gh/ahmdtamrahmdsyd-prog/city-life-mirror@main/"
        )
        const val ASSET_VERSION = 1
        const val DIAGNOSTICS_JS = "(function(){try{" +
            "var d=function(o,k,v){try{Object.defineProperty(o,k,{value:v,writable:true,configurable:true})}catch(e){o[k]=v}};" +
            "if(!Array.prototype.at)d(Array.prototype,'at',function(n){n=Math.trunc(n)||0;if(n<0)n+=this.length;return(n<0||n>=this.length)?undefined:this[n]});" +
            "if(!String.prototype.at)d(String.prototype,'at',function(n){n=Math.trunc(n)||0;if(n<0)n+=this.length;return(n<0||n>=this.length)?undefined:this[n]});" +
            "if(!Object.hasOwn)d(Object,'hasOwn',function(o,k){return Object.prototype.hasOwnProperty.call(o,k)});" +
            "if(!String.prototype.replaceAll)d(String.prototype,'replaceAll',function(a,b){return this.split(a).join(b)});" +
            "if(!Array.prototype.findLast)d(Array.prototype,'findLast',function(f){for(var i=this.length-1;i>=0;i--){if(f(this[i],i,this))return this[i]}});" +
            "if(!Array.prototype.findLastIndex)d(Array.prototype,'findLastIndex',function(f){for(var i=this.length-1;i>=0;i--){if(f(this[i],i,this))return i}return -1});" +
            "if(!Object.fromEntries)d(Object,'fromEntries',function(e){var o={};for(var i=0;i<e.length;i++){o[e[i][0]]=e[i][1]}return o});" +
            "if(!Promise.allSettled)d(Promise,'allSettled',function(ps){return Promise.all(ps.map(function(p){return Promise.resolve(p).then(function(v){return{status:'fulfilled',value:v}},function(e){return{status:'rejected',reason:e}})}))});" +
            "if(!Promise.any)d(Promise,'any',function(ps){return new Promise(function(ok,no){var n=0,errs=[];if(!ps.length)no(new Error('AggregateError'));for(var i=0;i<ps.length;i++){(function(i){Promise.resolve(ps[i]).then(ok,function(e){errs[i]=e;if(++n===ps.length)no(new Error('AggregateError'))})})(i)}})});" +
            "var rc=function(){while(this.firstChild)this.removeChild(this.firstChild);for(var i=0;i<arguments.length;i++){var n=arguments[i];this.appendChild(typeof n==='string'?document.createTextNode(n):n)}};" +
            "if(!Node.prototype.replaceChildren)d(Node.prototype,'replaceChildren',rc);" +
            "if(!Element.prototype.replaceChildren)d(Element.prototype,'replaceChildren',rc);" +
            "if(window.Document&&!Document.prototype.replaceChildren)d(Document.prototype,'replaceChildren',rc);" +
            "if(window.DocumentFragment&&!DocumentFragment.prototype.replaceChildren)d(DocumentFragment.prototype,'replaceChildren',rc);" +
            "if(!Element.prototype.append)d(Element.prototype,'append',function(){for(var i=0;i<arguments.length;i++){var n=arguments[i];this.appendChild(typeof n==='string'?document.createTextNode(n):n)}});" +
            "if(!Element.prototype.prepend)d(Element.prototype,'prepend',function(){for(var i=arguments.length-1;i>=0;i--){var n=arguments[i];this.insertBefore(typeof n==='string'?document.createTextNode(n):n,this.firstChild)}});" +
            "if(typeof structuredClone==='undefined')d(window,'structuredClone',function(v){try{return JSON.parse(JSON.stringify(v))}catch(e){return v}});" +
            "if(!window.crypto)window.crypto={};" +
            "if(!crypto.randomUUID)d(crypto,'randomUUID',function(){var b=new Uint8Array(16);(crypto.getRandomValues?crypto.getRandomValues(b):b.forEach(function(_,i){b[i]=Math.random()*256|0}));b[6]=b[6]&15|64;b[8]=b[8]&63|128;var h='';for(var i=0;i<16;i++){h+=('0'+b[i].toString(16)).slice(-2);if(i===3||i===5||i===7||i===9)h+='-'}return h});" +
            "if(!CanvasRenderingContext2D.prototype.roundRect)d(CanvasRenderingContext2D.prototype,'roundRect',function(x,y,w,h,r){var rr=Math.min(typeof r==='number'?r:(r&&r[0])||0,Math.abs(w)/2,Math.abs(h)/2);this.moveTo(x+rr,y);this.lineTo(x+w-rr,y);this.quadraticCurveTo(x+w,y,x+w,y+rr);this.lineTo(x+w,y+h-rr);this.quadraticCurveTo(x+w,y+h,x+w-rr,y+h);this.lineTo(x+rr,y+h);this.quadraticCurveTo(x,y+h,x,y+h-rr);this.lineTo(x,y+rr);this.quadraticCurveTo(x,y,x+rr,y);return this});" +
            "if(!navigator.share)d(navigator,'share',function(){return Promise.reject(new Error('not supported'))});" +
            "if(!navigator.vibrate)d(navigator,'vibrate',function(){return false});" +
            "if(typeof WeakRef==='undefined')d(window,'WeakRef',function(o){this.deref=function(){return o}});" +
            "if(typeof FinalizationRegistry==='undefined')d(window,'FinalizationRegistry',function(){this.register=function(){};this.unregister=function(){};this.cleanupSome=function(){}});" +
            "if(!Intl.Segmenter)d(Intl,'Segmenter',function(){this.segment=function(s){var out=[];for(var i=0;i<s.length;i++)out.push({segment:s[i],index:i,input:s});out[Symbol.iterator]=function(){var k=0;return{next:function(){return k<out.length?{value:out[k++],done:false}:{value:undefined,done:true}}}};return out}});" +
            "if(typeof globalThis==='undefined'){try{window.globalThis=window}catch(e){}}" +
            "console.log('KORNISH-POLYFILL-READY');" +
            "window.addEventListener('error',function(e){console.log('KORNISH-ERR:'+e.message+' @'+(e.filename||'')+':'+e.lineno+':'+e.colno+' STACK:'+((e.error&&e.error.stack)||'').slice(0,700))});" +
            "window.addEventListener('unhandledrejection',function(e){var r=e.reason;console.log('KORNISH-REJ:'+(r&&(r.stack||r.message||r)))});" +
            "}catch(err){console.log('KORNISH-DIAGFAIL:'+err)}})();"
        const val AUTOPLAY_JS = "(function(){var step=0,clicked=0;" +
            "function frame(){try{var f=document.getElementById('g');return f&&f.contentDocument?f.contentDocument:null}catch(e){return null}}" +
            "function findPlay(d){var all=d.querySelectorAll('button,[role=button],a,div,span');for(var i=0;i<all.length;i++){var el=all[i];" +
            "var tx=(el.innerText||el.textContent||'').replace(/\\s+/g,' ').trim();if(!/^PLAY/i.test(tx))continue;" +
            "var r=el.getBoundingClientRect();if(r.width>20&&r.height>12)return el}return null}" +
            "var t=setInterval(function(){step++;var d=frame()||document;" +
            "if(step===1){console.log('CITY-VIEW:w='+window.innerWidth+' h='+window.innerHeight+' dpr='+window.devicePixelRatio)}" +
            "if(step>2&&!clicked){var hit=findPlay(d);if(hit){var r=hit.getBoundingClientRect();var px=r.left+r.width/2,py=r.top+r.height/2;" +
            "['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(tp){var ev;" +
            "if(tp.indexOf('pointer')===0){ev=new PointerEvent(tp,{bubbles:true,cancelable:true,clientX:px,clientY:py,pointerId:9,isPrimary:true,pointerType:'touch'})}" +
            "else{ev=new MouseEvent(tp,{bubbles:true,cancelable:true,clientX:px,clientY:py})}hit.dispatchEvent(ev)});" +
            "clicked=1;console.log('CITY-STEP:play step='+step+' rect='+Math.round(r.left)+','+Math.round(r.top)+' '+Math.round(r.width)+'x'+Math.round(r.height))}" +
            "else if(step%5===0){console.log('CITY-STEP:waiting step='+step+' els='+d.querySelectorAll('*').length)}}" +
            "if(step>2){var c=d.querySelector('canvas');console.log('CITY-CANVAS:'+(c?c.width+'x'+c.height:'none')+' TITLE:'+document.title+' CLICKED:'+clicked)}" +
            "if(step>=30){clearInterval(t);console.log('CITY-STEP:done clicked='+clicked)}},1000)})();"
        const val MIN_MODERN_WEBVIEW = 85
        const val POLYFILL_MARK = "__KORNISH_POLYFILL__"
        var POLYFILL_JS: String = ""
        const val UA = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
