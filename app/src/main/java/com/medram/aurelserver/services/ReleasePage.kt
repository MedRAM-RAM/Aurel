package com.medram.aurelserver.services

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * The text of a release's page on its site (description, file list), read to find its subtitles and dubs. Read
 * straight from the site; [solver] also tries the in-app Cloudflare solver when the site is protected.
 */
internal object ReleasePage {
    private const val UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
    private const val MAX = 1 shl 20

    fun text(url: String?, solver: Boolean): String? {
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) return null
        direct(url)?.let { return htmlToText(it) }
        return if (solver) viaSolver(url)?.let { htmlToText(it) } else null
    }

    private fun direct(url: String): String? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 6000
            c.readTimeout = 8000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "text/html")
            if (c.responseCode != 200) return null
            val html = read(c.inputStream.bufferedReader(Charsets.UTF_8))
            html.takeUnless { challenge(it) }
        } catch (_: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }

    private fun viaSolver(url: String): String? {
        var c: HttpURLConnection? = null
        return try {
            c = URL("http://127.0.0.1:${Ports.solver}/v1").openConnection() as HttpURLConnection
            c.connectTimeout = 3000
            c.readTimeout = 45000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(JSONObject().put("cmd", "request.get").put("url", url).put("maxTimeout", 40000).toString().toByteArray()) }
            if (c.responseCode != 200) return null
            JSONObject(read(c.inputStream.bufferedReader(Charsets.UTF_8))).optJSONObject("solution")?.optString("response")
        } catch (_: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }

    private fun read(r: java.io.Reader): String = r.use {
        val sb = StringBuilder()
        val buf = CharArray(8192)
        while (sb.length < MAX) {
            val n = it.read(buf)
            if (n < 0) break
            sb.append(buf, 0, n)
        }
        sb.toString()
    }

    private fun challenge(html: String) = html.contains("<title>Just a moment", true) || html.contains("cf-chl-", true)

    private val DROP = Regex("<(script|style|noscript|svg)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val BREAK = Regex("<(br|/p|/div|/tr|/li|/h[1-6]|/td|/dd|/dt|/pre)\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val TAG = Regex("<[^>]+>")

    /** Readable lines of a page: no scripts or tags, one line per block or table cell. */
    fun htmlToText(html: String): String {
        val t = TAG.replace(BREAK.replace(DROP.replace(html, " "), "\n"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'")
        return t.lines().map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }
}
