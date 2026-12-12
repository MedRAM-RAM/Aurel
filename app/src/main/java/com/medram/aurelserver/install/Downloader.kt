package com.medram.aurelserver.install

import android.os.SystemClock
import android.util.Log
import com.medram.aurelserver.util.Fmt
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Plain HTTP downloads for the installer: redirects followed by hand, progress, cancel. */
object Downloader {
    private const val TAG = "Downloader"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    interface Callback {
        fun onProgress(currentBytes: Long, totalBytes: Long, speedKbps: Double)
        fun isCancelled(): Boolean = false
    }

    @JvmStatic
    fun formatBytes(bytes: Long): String = Fmt.bytes(bytes)

    @JvmStatic
    fun formatSpeed(kbps: Double): String = when {
        kbps <= 0 -> "0 KB/s"
        kbps < 1024 -> String.format(Locale.US, "%.0f KB/s", kbps)
        else -> String.format(Locale.US, "%.1f MB/s", kbps / 1024.0)
    }

    /** Download URL of the first asset of a repository's latest release whose name contains [pattern] (not musl). */
    @JvmStatic
    fun gitHubAssetUrl(repoPath: String, pattern: String): String? {
        try {
            val conn = URL("https://api.github.com/repos/$repoPath/releases/latest").openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            if (conn.responseCode != 200) return null
            val json = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            val assets = JSONObject(json).optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name", "")
                if (name.contains(pattern) && !name.contains("musl")) {
                    return a.optString("browser_download_url", "").ifEmpty { a.optString("url", "") }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "GitHub asset lookup failed for $repoPath: " + t.message)
        }
        return null
    }

    @JvmStatic
    @Throws(Exception::class)
    fun download(initialUrl: String, dest: File, cb: Callback?) {
        var url = initialUrl
        var conn: HttpURLConnection? = null
        try {
            repeat(10) {
                if (cb?.isCancelled() == true) throw InterruptedException("Download cancelled by user")
                val c = URL(url).openConnection() as HttpURLConnection
                conn = c
                c.connectTimeout = 25000
                c.readTimeout = 35000
                c.setRequestProperty("User-Agent", UA)
                c.setRequestProperty(
                    "Accept",
                    if (url.contains("api.github.com") && url.contains("/assets/")) "application/octet-stream" else "*/*",
                )
                c.setRequestProperty("Accept-Encoding", "identity")
                c.setRequestProperty("Connection", "keep-alive")
                c.instanceFollowRedirects = false
                c.connect()

                val code = c.responseCode
                if (code in intArrayOf(301, 302, 303, 307, 308)) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrEmpty()) throw IOException("HTTP redirect $code without Location header")
                    url = if (loc.startsWith("/")) {
                        val prev = URL(url)
                        prev.protocol + "://" + prev.host + (if (prev.port > 0) ":" + prev.port else "") + loc
                    } else loc
                    return@repeat
                }
                if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP Error $code: " + c.responseMessage)

                val total = c.contentLengthLong
                if (dest.exists()) dest.delete()
                dest.parentFile?.mkdirs()
                try {
                    BufferedInputStream(c.inputStream, 131072).use { input ->
                        BufferedOutputStream(FileOutputStream(dest), 131072).use { out ->
                            val buf = ByteArray(131072)
                            var done = 0L
                            var lastTime = 0L
                            var lastDone = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                if (cb?.isCancelled() == true) throw InterruptedException("Download cancelled by user")
                                out.write(buf, 0, n)
                                done += n
                                val now = SystemClock.uptimeMillis()
                                if (cb != null && (now - lastTime >= 150 || (total > 0 && done == total) || lastTime == 0L)) {
                                    val dt = now - lastTime
                                    val speed = if (dt > 0 && lastTime > 0) (done - lastDone) * 1000.0 / (dt * 1024.0) else 0.0
                                    lastTime = now
                                    lastDone = done
                                    cb.onProgress(done, total, speed)
                                }
                            }
                            out.flush()
                            cb?.onProgress(done, if (total > 0) total else done, 0.0)
                        }
                    }
                } catch (ie: InterruptedException) {
                    dest.delete()
                    throw ie
                }
                if (dest.length() < 1024) throw IOException("Downloaded file is corrupt or empty (${dest.length()} bytes)")
                return
            }
            throw IOException("Too many redirects (exceeded 10 hops)")
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
