package com.medram.aurelserver.services

import android.util.Log
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Small JSON-over-HTTP helpers for the local Radarr / Sonarr / Prowlarr APIs. The API key travels in the URL query
 * (`apiKey=`) and is moved to the `X-Api-Key` header; it is never logged (URLs in log lines are cut at the `?`).
 */
object ArrHttp {
    private const val TAG = "ArrHttp"

    @JvmStatic
    fun extractApiKey(url: String?): String? {
        if (url == null) return null
        val idx = url.indexOf("apiKey=")
        if (idx == -1) return null
        var end = url.indexOf('&', idx)
        if (end == -1) end = url.length
        return url.substring(idx + 7, end)
    }

    @JvmStatic
    fun readStreamSafe(stream: InputStream?): String {
        if (stream == null) return ""
        return try {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { br ->
                val sb = StringBuilder()
                var l = br.readLine()
                while (l != null) { sb.append(l); l = br.readLine() }
                sb.toString()
            }
        } catch (t: Throwable) {
            ""
        }
    }

    private fun open(url: String, method: String, timeoutMs: Int, json: Boolean): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = method
        if (json) conn.setRequestProperty("Content-Type", "application/json")
        extractApiKey(url)?.let { conn.setRequestProperty("X-Api-Key", it) }
        return conn
    }

    private fun safe(url: String): String = url.substringBefore('?')

    @JvmStatic
    @Throws(Exception::class)
    fun get(url: String): String {
        val conn = open(url, "GET", 3000, false)
        try {
            val br = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
            val sb = StringBuilder()
            var line = br.readLine()
            while (line != null) { sb.append(line); line = br.readLine() }
            return sb.toString()
        } finally {
            conn.disconnect()
        }
    }

    private fun send(method: String, url: String, body: String, timeoutMs: Int): Boolean =
        submit(method, url, body, timeoutMs) == null

    /** Sends [body]; null when the server accepted it, otherwise the reason (the server's validation message). */
    @JvmStatic
    fun submit(method: String, url: String, body: String, timeoutMs: Int = 15000): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = open(url, method, timeoutMs, true)
            conn.doOutput = true
            conn.outputStream.write(body.toByteArray(Charsets.UTF_8))
            val code = conn.responseCode
            if (code < 200 || code >= 300) {
                val err = readStreamSafe(conn.errorStream)
                Log.w(TAG, "${method.lowercase()}Json failed HTTP $code for ${safe(url)} (response: $err)")
                reason(code, err)
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "${method.lowercase()}Json error: ${safe(url)}", e)
            e.message ?: e.javaClass.simpleName
        } finally {
            conn?.disconnect()
        }
    }

    /** "HTTP 400: Cannot use Category and Directory" from a Servarr validation array, or the raw text. */
    internal fun reason(code: Int, err: String): String {
        val msgs = try {
            val a = org.json.JSONArray(err)
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("errorMessage")?.takeIf { m -> m.isNotBlank() } }
        } catch (_: Exception) {
            emptyList()
        }
        return "HTTP $code" + (if (msgs.isNotEmpty()) ": " + msgs.joinToString("; ") else if (err.isNotBlank()) ": " + err.take(200) else "")
    }

    @JvmStatic
    @JvmOverloads
    fun post(url: String, body: String, timeoutMs: Int = 15000): Boolean = send("POST", url, body, timeoutMs)

    @JvmStatic
    fun put(url: String, body: String): Boolean = send("PUT", url, body, 5000)

    /** POST and return the response body when it succeeded, otherwise null. */
    @JvmStatic
    fun postForResponse(url: String, body: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = open(url, "POST", 5000, true)
            conn.doOutput = true
            conn.outputStream.write(body.toByteArray(Charsets.UTF_8))
            if (conn.responseCode in 200..299) readStreamSafe(conn.inputStream) else null
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    @JvmStatic
    fun delete(url: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = open(url, "DELETE", 5000, false)
            conn.responseCode in 200..299
        } catch (e: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }
}
