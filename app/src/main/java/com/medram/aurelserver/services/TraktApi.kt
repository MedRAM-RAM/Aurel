package com.medram.aurelserver.services

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Trakt for the app itself: the user's own Trakt API application (Client ID only, PKCE sign-in, no secret), the
 * sign-in, token refresh and authenticated calls. Tokens live only in this app's private preferences and are never
 * written to a log line or a URL.
 */
object TraktApi {
    private const val TAG = "TraktApi"
    private const val AUTH = "https://auth.trakt.tv"
    private const val API = "https://api.trakt.tv"

    /** Redirect that brings the browser back to the app (registered by `TraktCallbackActivity`). */
    const val REDIRECT_APP = "jellyarr://trakt"

    /** Fallback redirect: Trakt shows the code on its page and the user pastes it. */
    const val REDIRECT_OOB = "urn:ietf:wg:oauth:2.0:oob"
    const val NEW_APP_PAGE = "https://developer.trakt.tv/apps/new"
    private const val PREFS = "trakt"
    private const val B64 = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

    private class Resp(val code: Int, val body: String)

    @JvmStatic
    fun prefs(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ settings

    @JvmStatic
    fun getClientId(c: Context): String = prefs(c).getString("client_id", "") ?: ""

    /** Saves the Client ID of the user's Trakt application; a different one signs the account out. */
    @JvmStatic
    fun setClientId(c: Context, id: String?) {
        val v = id?.trim() ?: ""
        if (v != getClientId(c)) {
            prefs(c).edit().putString("client_id", v).remove("access").remove("refresh").remove("expires").remove("user").apply()
        }
    }

    @JvmStatic
    fun isConnected(c: Context): Boolean = getClientId(c).isNotEmpty() && str(c, "refresh").isNotEmpty()

    /** Trakt username of the linked account, or "". */
    @JvmStatic
    fun getUser(c: Context): String = str(c, "user")

    private fun str(c: Context, key: String): String = prefs(c).getString(key, "") ?: ""

    @JvmStatic
    fun disconnect(c: Context) {
        val token = str(c, "access")
        val id = getClientId(c)
        prefs(c).edit().remove("access").remove("refresh").remove("expires").remove("user").remove("verifier").remove("state").apply()
        if (token.isNotEmpty() && id.isNotEmpty()) {
            Thread({
                try {
                    request("POST", "$AUTH/oauth/revoke", JSONObject().put("token", token).put("client_id", id).toString(), id, null)
                } catch (_: Throwable) {
                }
            }, "trakt-revoke").start()
        }
    }

    // ------------------------------------------------------------------ sign-in (PKCE)

    private fun randomToken(bytes: Int): String {
        val b = ByteArray(bytes)
        SecureRandom().nextBytes(b)
        return Base64.encodeToString(b, B64)
    }

    private fun challenge(verifier: String): String =
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII)), B64)

    /**
     * The page where the user allows the app. [redirect] is [REDIRECT_APP] (back to the app by itself)
     * or [REDIRECT_OOB] (Trakt shows a code). Both must be listed in the user's Trakt application.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun authorizeUrl(c: Context, redirect: String): String {
        val id = getClientId(c)
        if (id.isEmpty()) throw Exception("Enter the Client ID of your Trakt application first.")
        val verifier = randomToken(48)
        val state = randomToken(16)
        prefs(c).edit().putString("verifier", verifier).putString("state", state).putString("redirect", redirect).apply()
        return "$AUTH/oauth/authorize?response_type=code&client_id=${Uri.encode(id)}" +
            "&redirect_uri=${Uri.encode(redirect)}&state=${Uri.encode(state)}" +
            "&code_challenge=${Uri.encode(challenge(verifier))}&code_challenge_method=S256"
    }

    /** Completes the sign-in from the redirect `jellyarr://trakt?code=...&state=...`. Null on success. Blocking. */
    @JvmStatic
    fun finishFromRedirect(c: Context, uri: Uri?): String? {
        if (uri == null) return "Trakt did not send a code."
        val err = uri.getQueryParameter("error")
        if (err != null) return "Trakt: $err"
        val state = uri.getQueryParameter("state")
        if (state == null || state != str(c, "state")) return "This sign-in was not started here. Try again."
        return exchange(c, uri.getQueryParameter("code"))
    }

    /** Completes the sign-in with a code (or the whole address) the user pasted. Null on success. Blocking. */
    @JvmStatic
    fun finishFromPaste(c: Context, pasted: String?): String? {
        var code = pasted?.trim() ?: ""
        val i = code.indexOf("code=")
        if (i >= 0) code = code.substring(i + 5).substringBefore('&')
        return exchange(c, code)
    }

    private fun exchange(c: Context, code: String?): String? {
        try {
            if (code.isNullOrEmpty()) return "No code."
            val verifier = str(c, "verifier")
            if (verifier.isEmpty()) return "Start the sign-in again."
            val id = getClientId(c)
            val body = JSONObject()
                .put("code", code)
                .put("client_id", id)
                .put("redirect_uri", prefs(c).getString("redirect", REDIRECT_APP))
                .put("grant_type", "authorization_code")
                .put("code_verifier", verifier)
            val r = request("POST", "$AUTH/oauth/token", body.toString(), id, null)
            if (r.code != 200) return "Trakt refused the sign-in (HTTP ${r.code})${errorText(r.body)}"
            saveTokens(c, JSONObject(r.body))
            prefs(c).edit().remove("verifier").remove("state").apply()
            try {
                val u = JSONObject(get(c, "/users/settings")).optJSONObject("user")
                if (u != null) prefs(c).edit().putString("user", u.optString("username", "")).apply()
            } catch (_: Throwable) {
            }
            return null
        } catch (t: Throwable) {
            return "Sign-in failed: ${t.message}"
        }
    }

    private fun errorText(body: String): String = try {
        val o = JSONObject(body)
        val d = o.optString("error_description", o.optString("error", ""))
        if (d.isEmpty()) "" else ": $d"
    } catch (_: Throwable) {
        ""
    }

    private fun saveTokens(c: Context, t: JSONObject) {
        val access = t.getString("access_token")
        val refresh = t.optString("refresh_token", "")
        val created = t.optLong("created_at", System.currentTimeMillis() / 1000)
        val expires = (created + t.optLong("expires_in", 7 * 86400L)) * 1000L
        val e = prefs(c).edit().putString("access", access).putLong("expires", expires)
        if (refresh.isNotEmpty()) e.putString("refresh", refresh)
        e.apply()
    }

    /** Refresh tokens are single-use: the new pair replaces the old one. */
    @Synchronized
    private fun refresh(c: Context): Boolean {
        try {
            val rt = str(c, "refresh")
            if (rt.isEmpty()) return false
            val id = getClientId(c)
            val body = JSONObject()
                .put("refresh_token", rt)
                .put("client_id", id)
                .put("redirect_uri", prefs(c).getString("redirect", REDIRECT_APP))
                .put("grant_type", "refresh_token")
            val r = request("POST", "$AUTH/oauth/token", body.toString(), id, null)
            if (r.code == 200) {
                saveTokens(c, JSONObject(r.body))
                return true
            }
            Log.w(TAG, "refresh: HTTP ${r.code}")
            if (r.code == 400 || r.code == 401) prefs(c).edit().remove("access").remove("refresh").apply()
            return false
        } catch (t: Throwable) {
            Log.w(TAG, "refresh: ${t.message}")
            return false
        }
    }

    private fun token(c: Context): String {
        val exp = prefs(c).getLong("expires", 0)
        if (System.currentTimeMillis() > exp - 24 * 3600_000L) refresh(c)
        val a = str(c, "access")
        if (a.isEmpty()) throw Exception("Trakt is not connected.")
        return a
    }

    // ------------------------------------------------------------------ calls

    /** GET on api.trakt.tv, signed in when connected. Throws with the HTTP code on failure. */
    @JvmStatic
    @Throws(Exception::class)
    fun get(c: Context, path: String): String = call(c, "GET", path, null, isConnected(c))

    @JvmStatic
    @Throws(Exception::class)
    fun post(c: Context, path: String, json: String?): String = call(c, "POST", path, json, true)

    private fun call(c: Context, method: String, path: String, json: String?, auth: Boolean): String {
        val id = getClientId(c)
        if (id.isEmpty()) throw Exception("Enter the Client ID of your Trakt application first.")
        for (attempt in 0 until 3) {
            val r = request(method, API + path, json, id, if (auth) token(c) else null)
            if (r.code == 401 && auth && attempt == 0 && refresh(c)) continue
            if (r.code == 429 && attempt < 2) {
                Thread.sleep(1500L * (attempt + 1))
                continue
            }
            if (r.code >= 400) {
                throw Exception("Trakt HTTP ${r.code} ($method ${path.substringBefore('?')})${errorText(r.body)}")
            }
            return r.body
        }
        throw Exception("Trakt did not answer.")
    }

    private fun request(method: String, url: String, json: String?, clientId: String, token: String?): Resp {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 30000
        conn.requestMethod = method
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", "Aurel Server/1.0")
        conn.setRequestProperty("trakt-api-version", "2")
        conn.setRequestProperty("trakt-api-key", clientId)
        if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
        try {
            if (json != null) {
                conn.doOutput = true
                conn.outputStream.use { out: OutputStream -> out.write(json.toByteArray(StandardCharsets.UTF_8)) }
            }
            val code = conn.responseCode
            val input = if (code >= 400) conn.errorStream else conn.inputStream
            var text = ""
            if (input != null) {
                input.use { s ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = s.read(buf)
                        if (n == -1) break
                        out.write(buf, 0, n)
                        if (out.size() > 24 * 1024 * 1024) break
                    }
                    text = String(out.toByteArray(), StandardCharsets.UTF_8)
                }
            }
            return Resp(code, text)
        } finally {
            conn.disconnect()
        }
    }
}
