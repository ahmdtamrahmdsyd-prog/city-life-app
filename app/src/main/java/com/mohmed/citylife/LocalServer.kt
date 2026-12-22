package com.mohmed.citylife

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL

/**
 * Serves the decrypted game files from the app's private storage to the WebView
 * over 127.0.0.1. A plain file:// page cannot use fetch(), so the game is served
 * over http on the loopback interface instead.
 */
internal class LocalServer(private val root: File, private val remoteBases: List<String> = emptyList(), private val remotePathOf: (String) -> String = { it }) {

    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(10)
    private val running = AtomicBoolean(true)

    fun start(): Int {
        var port = FIRST_PORT
        while (true) {
            try {
                serverSocket = ServerSocket(port, 64, InetAddress.getByName("127.0.0.1"))
                break
            } catch (e: Exception) {
                port++
                if (port > FIRST_PORT + 40) throw IOException("no free port")
            }
        }
        val ss = serverSocket!!
        pool.execute {
            while (running.get()) {
                try {
                    val client = ss.accept()
                    pool.execute { handle(client) }
                } catch (e: Exception) {
                    if (!running.get()) break
                }
            }
        }
        return port
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (e: Exception) { }
        pool.shutdownNow()
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = 15000
            val input = socket.getInputStream()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0]
            var target = parts[1]
            // drain headers
            var range: String? = null
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                if (line.lowercase().startsWith("range:")) range = line.substring(6).trim()
            }
            val out = BufferedOutputStream(socket.getOutputStream())
            if (method != "GET" && method != "HEAD") {
                writeStatus(out, 405, "Method Not Allowed")
                return
            }
            var path = target.substringBefore('?').substringBefore('#')
            path = URLDecoder.decode(path, "UTF-8")
            // A pack URL carries the game's build tag (?v=N). Key the cache on it
            // so a new pack version is fetched once and an old one is not reused.
            val query = target.substringAfter('?', "")
            var cacheTag = ""
            if (query.isNotEmpty()) {
                for (kv in query.split('&')) {
                    if (kv.startsWith("v=")) {
                        val v = kv.substring(2).filter { it.isLetterOrDigit() || it == '.' || it == '-' }
                        if (v.isNotEmpty()) cacheTag = "@v" + v
                    }
                }
            }
            if (path == "/" || path.isEmpty()) path = "/index.html"
            var file = File(root, path.trimStart('/'))
            if (!isInsideRoot(file)) {
                writeStatus(out, 404, "Not Found")
                return
            }
            if (!file.isFile && remoteBases.isNotEmpty()) {
                val rel = path.trimStart('/')
                file.parentFile?.mkdirs()
                fetchChunked(remoteBases, remotePathOf(rel), file)
            }
            if (!file.isFile) {
                Log.w("KORNISH", "404 $path")
                writeStatus(out, 404, "Not Found")
                return
            }
            val total = file.length()
            var start = 0L
            var end = total - 1
            var partial = false
            if (range != null && range.startsWith("bytes=")) {
                val spec = range.removePrefix("bytes=").split(',').first().trim()
                val dash = spec.indexOf('-')
                if (dash >= 0) {
                    val a = spec.substring(0, dash).trim()
                    val b = spec.substring(dash + 1).trim()
                    try {
                        if (a.isEmpty()) {
                            val len = b.toLong()
                            start = maxOf(0L, total - len)
                        } else {
                            start = a.toLong()
                            if (b.isNotEmpty()) end = minOf(total - 1, b.toLong())
                        }
                        partial = true
                    } catch (e: Exception) {
                        start = 0L; end = total - 1; partial = false
                    }
                }
            }
            if (start > end || start >= total) {
                writeStatus(out, 416, "Range Not Satisfiable")
                return
            }
            val length = end - start + 1
            val header = StringBuilder()
            header.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            header.append("Content-Type: ").append(mimeOf(file.name, file)).append("\r\n")
            header.append("Content-Length: ").append(length).append("\r\n")
            header.append("Accept-Ranges: bytes\r\n")
            if (partial) header.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(total).append("\r\n")
            header.append("Cache-Control: no-cache\r\n")
            header.append("Access-Control-Allow-Origin: *\r\n")
            header.append("Connection: close\r\n\r\n")
            out.write(header.toString().toByteArray())
            Log.i("KORNISH", "serve $path $length bytes")
            if (method == "GET") {
                FileInputStream(file).use { fis ->
                    var skipped = 0L
                    while (skipped < start) {
                        val s = fis.skip(start - skipped)
                        if (s <= 0) break
                        skipped += s
                    }
                    val buf = ByteArray(64 * 1024)
                    var remaining = length
                    while (remaining > 0) {
                        val read = fis.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        remaining -= read
                    }
                }
            }
            out.flush()
        } catch (e: Exception) {
            Log.w("KORNISH", "serve failed: " + e.message)
        } finally {
            try { socket.close() } catch (e: Exception) { }
        }
    }

    private fun isInsideRoot(file: File): Boolean {
        return try {
            val rootPath = root.canonicalPath + File.separator
            file.canonicalPath.startsWith(rootPath)
        } catch (e: Exception) {
            false
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) return null
        }
    }

    private fun writeStatus(out: BufferedOutputStream, code: Int, text: String) {
        val body = "$code $text".toByteArray()
        val head = "HTTP/1.1 $code $text\r\nContent-Type: text/plain\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray())
        out.write(body)
        out.flush()
    }

    // Big WebP files are downscaled to JPEG on disk (see MainActivity); the name
    // stays the same, so the type has to follow the bytes that are really there.
    private fun webpMime(file: File): String {
        return try {
            FileInputStream(file).use { fis ->
                val b = ByteArray(3)
                if (fis.read(b) == 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()) "image/jpeg" else "image/webp"
            }
        } catch (t: Throwable) {
            "image/webp"
        }
    }

    private fun mimeOf(name: String, file: File): String {
        val n = name.lowercase()
        return when {
            n.endsWith(".html") -> "text/html; charset=utf-8"
            n.endsWith(".js") -> "application/javascript; charset=utf-8"
            n.endsWith(".css") -> "text/css; charset=utf-8"
            n.endsWith(".json") -> "application/json; charset=utf-8"
            n.endsWith(".webp") -> webpMime(file)
            n.endsWith(".png") -> "image/png"
            n.endsWith(".jpg") || n.endsWith(".jpeg") -> "image/jpeg"
            n.endsWith(".svg") -> "image/svg+xml"
            n.endsWith(".woff2") -> "font/woff2"
            n.endsWith(".woff") -> "font/woff"
            n.endsWith(".mp3") -> "audio/mpeg"
            n.endsWith(".wav") -> "audio/wav"
            n.endsWith(".ogg") -> "audio/ogg"
            n.endsWith(".mp4") -> "video/mp4"
            else -> "application/octet-stream"
        }
    }

    private fun httpGet(url: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 120000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "*/*")
            conn.inputStream.use { it.readBytes() }
        } catch (t: Throwable) {
            Log.w("KORNISH", "remote fetch failed for $url: " + t.message)
            null
        } finally {
            try { conn?.disconnect() } catch (t: Throwable) { }
        }
    }

    /**
     * Pull a file from the site in small ranged chunks, keeping whatever arrived
     * on disk. A dropped connection only costs the chunk that was in flight, so a
     * weak link finishes the file instead of starting over.
     */
    private fun fetchChunked(bases: List<String>, path: String, dest: File): Boolean {
        val part = File(dest.path + ".part")
        if (dest.isFile && dest.length() > 0) return true
        var attempt = 0
        while (attempt < 40) {
            var have = if (part.isFile) part.length() else 0L
            var conn: HttpURLConnection? = null
            val url = bases[attempt % bases.size] + path
            try {
                conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 45000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", UA)
                conn.setRequestProperty("Accept", "*/*")
                if (have > 0) conn.setRequestProperty("Range", "bytes=" + have + "-")
                val code = conn.responseCode
                if (code == 200 && have > 0) {
                    Log.i("KORNISH", "pack " + dest.name + ": server ignores Range, restarting")
                    part.delete()
                    have = 0
                } else if (code != 200 && code != 206) {
                    throw java.io.IOException("HTTP " + code)
                }
                val total = if (code == 206) {
                    val cr = conn.getHeaderField("Content-Range") ?: ""
                    val slash = cr.lastIndexOf('/')
                    if (slash > 0) cr.substring(slash + 1).trim().toLongOrNull() ?: -1L else -1L
                } else conn.contentLengthLong
                java.io.FileOutputStream(part, true).use { out ->
                    conn.inputStream.use { input ->
                        val buf = ByteArray(64 * 1024)
                        var lastLog = System.currentTimeMillis()
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            have += n
                            val now = System.currentTimeMillis()
                            if (now - lastLog > 2000) {
                                lastLog = now
                                Log.i("KORNISH", "pack " + dest.name + ": " + have + "/" + total + " bytes")
                            }
                        }
                    }
                }
                if (total <= 0 || have >= total) {
                    if (dest.exists()) dest.delete()
                    if (part.renameTo(dest)) {
                        Log.i("KORNISH", "pack " + dest.name + " ready (" + dest.length() + " bytes)")
                        return true
                    }
                    throw java.io.IOException("rename failed")
                }
                throw java.io.IOException("short read " + have + "/" + total)
            } catch (t: Throwable) {
                attempt++
                Log.w("KORNISH", "pack " + dest.name + " attempt " + attempt + " failed at " + (if (part.isFile) part.length() else 0) + " via " + url + ": " + t.message)
                try { conn?.disconnect() } catch (e: Throwable) { }
                try { Thread.sleep(minOf(8000L, 300L * attempt)) } catch (e: InterruptedException) { return false }
            }
        }
        return false
    }

    companion object {
        const val FIRST_PORT = 8731
        private const val UA = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
