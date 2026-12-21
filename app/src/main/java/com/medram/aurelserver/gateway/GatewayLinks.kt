package com.medram.aurelserver.gateway

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.medram.aurelserver.JellyfinAccountManager
import com.medram.aurelserver.NetworkUtils
import com.medram.aurelserver.services.JellyfinLibraryClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom

/**
 * Watch links: one secret link per Jellyfin user. Whoever opens the link is that user (no password), so a link is
 * shown only in the app and can be replaced at any time. The user's Jellyfin token stays in this app: the gateway adds
 * it to each request, it never goes to the page or into a URL.
 */
object GatewayLinks {
    private const val TAG = "GatewayLinks"
    private const val PREFS = "aurel_gateway"
    private const val JELLYFIN = "http://127.0.0.1:8096"

    data class Link(val key: String, val userId: String, val userName: String) {
        val deviceId: String get() = "aurel-web-" + key.take(10)
    }

    private fun sp(ctx: Context): SharedPreferences = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile private var cache: List<Link>? = null
    private val tokens = HashMap<String, String>()
    private val failedAt = HashMap<String, Long>()

    fun enabled(ctx: Context): Boolean = sp(ctx).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("enabled", on).apply() }

    fun all(ctx: Context): List<Link> {
        cache?.let { return it }
        val out = ArrayList<Link>()
        try {
            val a = JSONArray(sp(ctx).getString("links", "[]"))
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                out += Link(o.optString("key"), o.optString("userId"), o.optString("userName"))
            }
        } catch (_: Throwable) {}
        return out.filter { it.key.isNotEmpty() && it.userId.isNotEmpty() }.also { cache = it }
    }

    fun byKey(ctx: Context, key: String): Link? = all(ctx).firstOrNull { java.security.MessageDigest.isEqual(it.key.toByteArray(), key.toByteArray()) }

    fun forUser(ctx: Context, userId: String): Link? = all(ctx).firstOrNull { it.userId == userId }

    /** The link of [userId], made on first use. [renew] replaces it: the old link stops working at once. */
    @Synchronized
    fun ensure(ctx: Context, userId: String, userName: String, renew: Boolean = false): Link {
        val current = forUser(ctx, userId)
        if (current != null && !renew) return current
        val raw = ByteArray(20).also { SecureRandom().nextBytes(it) }
        val key = raw.joinToString("") { "%02x".format(it) }
        val link = Link(key, userId, userName)
        val list = all(ctx).filter { it.userId != userId } + link
        save(ctx, list)
        if (current != null) forget(ctx, current, logout = true)
        return link
    }

    @Synchronized
    fun remove(ctx: Context, userId: String) {
        val current = forUser(ctx, userId) ?: return
        save(ctx, all(ctx).filter { it.userId != userId })
        forget(ctx, current, logout = true)
    }

    private fun save(ctx: Context, list: List<Link>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("key", it.key).put("userId", it.userId).put("userName", it.userName)) }
        sp(ctx).edit().putString("links", a.toString()).apply()
        cache = list
    }

    /** The address to paste in a Jellyfin app, for this phone's current network; null when offline. */
    fun url(link: Link): String? = NetworkUtils.getLanAddress(AurelGateway.PORT)?.let { "$it/k/${link.key}" }

    /** The address for apps on this phone itself: it never changes and needs no Wi-Fi and no internet. */
    fun localUrl(link: Link): String = "http://127.0.0.1:${AurelGateway.PORT}/k/${link.key}"

    /** The link of the server's main user (the first administrator), made when it has none yet. */
    fun primary(ctx: Context): Link? {
        val users = JellyfinAccountManager.getRegisteredUsers(ctx).filter { it.id.isNotEmpty() }
        val u = users.firstOrNull { it.isAdmin } ?: users.firstOrNull() ?: return all(ctx).firstOrNull()
        return ensure(ctx, u.id, u.username)
    }

    // ------------------------------------------------------------------ the user's Jellyfin token

    /** The link user's token: cached, else a new sign-in. Null when Jellyfin cannot sign the user in. */
    fun token(ctx: Context, link: Link): String? {
        synchronized(tokens) { tokens[link.key]?.let { return it } }
        sp(ctx).getString("tok_" + link.key, null)?.let { t ->
            synchronized(tokens) { tokens[link.key] = t }
            return t
        }
        synchronized(this) {
            synchronized(tokens) { tokens[link.key]?.let { return it } }
            // a failed sign-in is not retried on every request (each page asks for dozens of images)
            val failed = failedAt[link.key] ?: 0L
            if (System.currentTimeMillis() - failed < 5_000) return null
            val t = signIn(ctx, link)
            if (t == null) {
                failedAt[link.key] = System.currentTimeMillis()
                return null
            }
            failedAt.remove(link.key)
            sp(ctx).edit().putString("tok_" + link.key, t).apply()
            synchronized(tokens) { tokens[link.key] = t }
            return t
        }
    }

    /** Drops a token Jellyfin refused (HTTP 401) so the next request signs in again. */
    fun invalidate(ctx: Context, link: Link, used: String) {
        synchronized(tokens) { if (tokens[link.key] == used) tokens.remove(link.key) }
        if (sp(ctx).getString("tok_" + link.key, null) == used) sp(ctx).edit().remove("tok_" + link.key).apply()
    }

    /** The link user's Jellyfin account (`/Users/Me`), signing in again once when the token was dropped. */
    fun me(ctx: Context, link: Link): String? {
        repeat(2) {
            val t = token(ctx, link) ?: return null
            get("/Users/Me", auth(link, t))?.let { return it }
            invalidate(ctx, link, t)
        }
        return null
    }

    private fun adminAuth(ctx: Context): String {
        val admin = JellyfinLibraryClient.adminToken(ctx)
        return "MediaBrowser Client=\"Aurel Server\", Device=\"Android\", DeviceId=\"aurel-gateway\", Version=\"1.0\", Token=\"$admin\""
    }

    /** Turns Jellyfin's Quick Connect on when it is off, so any app can sign in with a code. True when it is on. */
    fun ensureQuickConnect(ctx: Context): Boolean {
        try {
            val a = adminAuth(ctx)
            if (get("/QuickConnect/Enabled", a)?.trim() == "true") return true
            val conf = JSONObject(get("/System/Configuration", a) ?: return false)
            conf.put("QuickConnectAvailable", true)
            return post("/System/Configuration", conf.toString(), a) != null
        } catch (t: Throwable) {
            Log.w(TAG, "Quick Connect on: " + t.javaClass.simpleName)
            return false
        }
    }

    /** Approves the Quick Connect [code] another app shows, for [userId]. True when Jellyfin accepted it. */
    fun approveQuickConnect(ctx: Context, code: String, userId: String): Boolean {
        return try {
            ensureQuickConnect(ctx)
            post("/QuickConnect/Authorize?code=" + enc(code.trim()) + "&userId=" + enc(userId), null, adminAuth(ctx))?.trim() == "true"
        } catch (t: Throwable) {
            Log.w(TAG, "Quick Connect approve: " + t.javaClass.simpleName)
            false
        }
    }

    data class PlayerDevice(val id: String, val label: String)

    fun playerDevices(ctx: Context): List<PlayerDevice>? = runCatching {
        val items = JSONObject(get("/Devices", adminAuth(ctx)) ?: return null).getJSONArray("Items")
        (0 until items.length()).mapNotNull { index ->
            val device = items.getJSONObject(index)
            val id = device.optString("Id")
            if (id.isBlank() || device.optString("AppName") != "Aurel Player") null
            else PlayerDevice(id, device.optString("Name") + " · " + device.optString("LastUserName") + " · " + id.takeLast(6))
        }
    }.getOrNull()

    fun removePlayer(ctx: Context, device: PlayerDevice): Boolean = runCatching {
        playerDevices(ctx)?.contains(device) == true &&
            call("DELETE", "/Devices?id=" + enc(device.id), null, adminAuth(ctx)) != null
    }.getOrDefault(false)

    private fun forget(ctx: Context, link: Link, logout: Boolean) {
        val t = synchronized(tokens) { tokens.remove(link.key) } ?: sp(ctx).getString("tok_" + link.key, null)
        sp(ctx).edit().remove("tok_" + link.key).apply()
        if (logout && t != null) Thread {
            try { post("/Sessions/Logout", null, auth(link, t)) } catch (_: Throwable) {}
        }.start()
    }

    private fun auth(link: Link, token: String?) =
        GatewayHttp.authHeader(link.deviceId, "Aurel Web (" + link.userName + ")", AurelGateway.VERSION, token)

    /**
     * Signs the link's user in without asking anyone: with the password the app already knows (or none), else by a
     * Quick Connect code that the app's administrator key approves for that user.
     */
    private fun signIn(ctx: Context, link: Link): String? {
        try {
            val u = JellyfinAccountManager.getRegisteredUsers(ctx).firstOrNull { it.id.equals(link.userId, true) }
            if (u != null && (!u.hasPassword || u.knownPlaintextPassword.isNotEmpty())) {
                val body = JSONObject().put("Username", u.username).put("Pw", if (u.hasPassword) u.knownPlaintextPassword else "")
                post("/Users/AuthenticateByName", body.toString(), auth(link, null))?.let { r ->
                    JSONObject(r).optString("AccessToken").takeIf { it.isNotEmpty() }?.let { return it }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "password sign-in: " + t.javaClass.simpleName)
        }
        return try { quickConnect(ctx, link) } catch (t: Throwable) {
            Log.w(TAG, "Quick Connect sign-in: " + t.javaClass.simpleName)
            null
        }
    }

    private fun quickConnect(ctx: Context, link: Link): String? {
        val adminAuth = adminAuth(ctx)
        if (!ensureQuickConnect(ctx)) return null
        val init = JSONObject(post("/QuickConnect/Initiate", null, auth(link, null)) ?: return null)
        val secret = init.optString("Secret")
        val code = init.optString("Code")
        if (secret.isEmpty() || code.isEmpty()) return null
        val ok = post("/QuickConnect/Authorize?code=" + enc(code) + "&userId=" + enc(link.userId), null, adminAuth)
        if (ok?.trim() != "true") return null
        val res = post("/Users/AuthenticateWithQuickConnect", JSONObject().put("Secret", secret).toString(), auth(link, null)) ?: return null
        return JSONObject(res).optString("AccessToken").ifEmpty { null }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    internal fun get(path: String, auth: String): String? = call("GET", path, null, auth)
    private fun post(path: String, json: String?, auth: String): String? = call("POST", path, json, auth)

    private fun call(method: String, path: String, json: String?, auth: String): String? {
        val c = URL(JELLYFIN + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 3000
            c.readTimeout = 20000
            c.setRequestProperty("Authorization", auth)
            c.setRequestProperty("Accept", "application/json")
            if (method == "POST") {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write((json ?: "").toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            if (code >= 400) {
                Log.w(TAG, "$method ${path.substringBefore('?')}: HTTP $code")
                return null
            }
            return if (code == 204) "" else c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
