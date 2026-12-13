package com.medram.aurelserver.services

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Explicit user reports only: no telemetry IDs, logs, tokens or storage paths. */
object UserFeedback {
    const val ENDPOINT = "https://dashboard.medram.win/feedback"
    const val MAX_LENGTH = 4000
    enum class Result { SENT, RATE_LIMITED, FAILED }

    fun validBody(body: String) = body.trim().length in 10..MAX_LENGTH

    fun submit(payload: JSONObject): Result {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(ENDPOINT).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            when (connection.responseCode) {
                200, 201 -> {
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val data = JSONObject(response)
                    if (data.optBoolean("ok") && data.optString("id") == payload.getString("id")) Result.SENT else Result.FAILED
                }
                429 -> Result.RATE_LIMITED
                else -> Result.FAILED
            }
        } catch (_: Exception) {
            Result.FAILED
        } finally {
            connection?.disconnect()
        }
    }
}
