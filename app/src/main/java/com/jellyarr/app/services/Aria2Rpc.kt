package com.jellyarr.app.services

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** JSON-RPC to the local aria2 (127.0.0.1:6800 only, no secret: the port is not reachable from the network). */
object Aria2Rpc {
    const val PORT = 6800
    private const val URL_RPC = "http://127.0.0.1:$PORT/jsonrpc"

    /** The `result` of one call, or null when aria2 is not running or answers with an error. */
    @JvmStatic
    fun call(method: String, params: JSONArray = JSONArray(), timeoutMs: Int = 2500): Any? {
        val payload = JSONObject().put("jsonrpc", "2.0").put("id", "j").put("method", method).put("params", params).toString()
        val conn = URL(URL_RPC).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode != 200) return null
            JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }).opt("result")
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Paths (files and the torrent's own folder) of every download that is not finished: active, waiting, paused and
     * stopped with an error, so nothing half-done is imported. A finished download is not listed.
     */
    @JvmStatic
    fun unfinishedPaths(): List<String> {
        val out = ArrayList<String>()
        for (d in Aria2Downloads.list() ?: return out) {
            if (d.finished || d.isMetadataOnly) continue
            if (d.dir.isNotEmpty() && d.name.isNotEmpty()) out.add(File(d.dir, d.name).absolutePath)
            out.addAll(d.files)
        }
        return out
    }
}
