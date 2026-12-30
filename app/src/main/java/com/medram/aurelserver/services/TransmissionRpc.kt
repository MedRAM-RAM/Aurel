package com.medram.aurelserver.services

import android.content.Context
import com.medram.aurelserver.UnifiedAccount
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * One JSON-RPC call to the local Transmission daemon: signs in with the unified account, and handles the
 * CSRF handshake (HTTP 409 + `X-Transmission-Session-Id`) by repeating the call once with the new id.
 */
object TransmissionRpc {
    private val URL_RPC get() = "http://127.0.0.1:${Ports.transmission}/transmission/rpc"
    private const val SESSION_HEADER = "X-Transmission-Session-Id"

    @Volatile private var sessionId: String? = null

    class Reply(val code: Int, val body: String?)

    @JvmStatic
    @JvmOverloads
    fun call(ctx: Context, method: String, arguments: JSONObject?, readBody: Boolean = false,
             connectTimeoutMs: Int = 2500, readTimeoutMs: Int = 2500): Reply {
        if (QBit.enabled(ctx)) {
            val result = QBit(ctx).rpc(method, arguments ?: JSONObject())
            return Reply(200, if (readBody) JSONObject().put("result", "success").put("arguments", result).toString() else null)
        }
        val payload = JSONObject().put("method", method).apply { if (arguments != null) put("arguments", arguments) }.toString()
        var code = 0
        for (attempt in 0 until 2) {
            val conn = URL(URL_RPC).openConnection() as HttpURLConnection
            try {
                UnifiedAccount.authorize(conn, ctx)
                conn.requestMethod = "POST"
                conn.connectTimeout = connectTimeoutMs
                conn.readTimeout = readTimeoutMs
                conn.setRequestProperty("Content-Type", "application/json")
                sessionId?.let { conn.setRequestProperty(SESSION_HEADER, it) }
                conn.doOutput = true
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                code = conn.responseCode
                if (code == 409) {
                    val sid = conn.getHeaderField(SESSION_HEADER)
                    if (sid.isNullOrEmpty()) return Reply(code, null)
                    sessionId = sid
                    continue
                }
                val body = if (code == 200 && readBody) conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() } else null
                return Reply(code, body)
            } finally {
                conn.disconnect()
            }
        }
        return Reply(code, null)
    }
}
