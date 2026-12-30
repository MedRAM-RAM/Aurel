package com.medram.aurelserver.gateway

import com.medram.aurelserver.services.Ports
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import com.medram.aurelserver.JellyfinAccountManager
import com.medram.aurelserver.NetworkUtils
import com.medram.aurelserver.gateway.GatewayHttp.Who
import com.medram.aurelserver.services.JellyfinLibraryClient
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import org.json.JSONArray
import org.json.JSONObject

/**
 * Watch links: one secret link per Jellyfin user. Whoever opens the link is that user (no password), so a link is
 * shown only in the app and can be replaced at any time. The user's Jellyfin tokens stay in this app: the gateway adds
 * one to each request, they never go to the page or into a URL. Every app on a link is signed in as the device it says it
 * is, with a token of its own, so Jellyfin keeps their playback apart and lets one play on the other.
 */
object GatewayLinks {
    private const val TAG = "GatewayLinks"
    private const val PREFS = "aurel_gateway"
    private val JELLYFIN get() = "http://127.0.0.1:${Ports.jellyfin}"

    /** At most this many apps are kept signed in on a link; the one unused for longest makes way. */
    private const val MOST_APPS = 24

    data class Link(val key: String, val userId: String, val userName: String) {
        /** The device of those that do not name themselves: the watch page in a browser. */
        val own: Who get() = Who("aurel-web-" + key.take(10), "Aurel Web ($userName)", "Aurel Web", AurelGateway.VERSION)
    }

    private fun sp(ctx: Context): SharedPreferences = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile private var cache: List<Link>? = null

    /** The Jellyfin token of every device on a link, by the link's key; the one used last stands last. */
    private val tokens = HashMap<String, LinkedHashMap<String, String>>()
    private val waits = HashMap<String, Long>()
    private val signing = Any()

    fun enabled(ctx: Context): Boolean = sp(ctx).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("enabled", on).apply() }

    /** Whether [userId] may ask for films and series, on the watch page and in Aurel Player. Everybody may until it is taken away. */
    fun mayAsk(ctx: Context, userId: String): Boolean = plain(userId) !in sp(ctx).getStringSet("no_requests", emptySet()).orEmpty()

    fun setMayAsk(ctx: Context, userId: String, on: Boolean) {
        val without = sp(ctx).getStringSet("no_requests", emptySet()).orEmpty()
        sp(ctx).edit().putStringSet("no_requests", if (on) without - plain(userId) else without + plain(userId)).apply()
    }

    /** Jellyfin writes the same id with and without dashes. */
    internal fun plain(userId: String) = userId.replace("-", "").lowercase(java.util.Locale.ROOT)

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

    fun forUser(ctx: Context, userId: String): Link? = all(ctx).firstOrNull { plain(it.userId) == plain(userId) }

    /** The link of [userId], made on first use. [renew] replaces it: the old link stops working at once. */
    @Synchronized
    fun ensure(ctx: Context, userId: String, userName: String, renew: Boolean = false): Link {
        val current = forUser(ctx, userId)
        if (current != null && !renew) return current
        val raw = ByteArray(20).also { SecureRandom().nextBytes(it) }
        val key = raw.joinToString("") { "%02x".format(it) }
        val link = Link(key, userId, userName)
        val list = all(ctx).filter { plain(it.userId) != plain(userId) } + link
        save(ctx, list)
        if (current != null) forget(ctx, current)
        return link
    }

    @Synchronized
    fun remove(ctx: Context, userId: String) {
        val current = forUser(ctx, userId) ?: return
        save(ctx, all(ctx).filter { plain(it.userId) != plain(userId) })
        forget(ctx, current)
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

    // ------------------------------------------------------------------ the user's Jellyfin tokens

    /** Call it with [tokens] locked: looking something up changes the order too. */
    private fun known(ctx: Context, link: Link): LinkedHashMap<String, String> = tokens.getOrPut(link.key) {
        val map = LinkedHashMap<String, String>(16, 0.75f, true)
        runCatching {
            val apps = JSONObject(sp(ctx).getString("apps_" + link.key, null) ?: "{}")
            apps.keys().forEach { map[it] = apps.getString(it) }
        }
        sp(ctx).getString("tok_" + link.key, null)?.let { map[link.own.id] = it }
        map
    }

    private fun keep(ctx: Context, link: Link, map: Map<String, String>) {
        val apps = JSONObject()
        map.entries.filter { it.key != link.own.id }.forEach { apps.put(it.key, it.value) }
        sp(ctx).edit().putString("tok_" + link.key, map[link.own.id]).putString("apps_" + link.key, apps.toString()).apply()
    }

    /**
     * The device a request goes to Jellyfin as, with its token: [who] itself, else the device all unnamed ones share.
     * No token: Jellyfin cannot sign the user in.
     */
    fun enter(ctx: Context, link: Link, who: Who?): Pair<Who, String?> {
        if (who != null) token(ctx, link, who)?.let { return who to it }
        return link.own to token(ctx, link, link.own)
    }

    private fun token(ctx: Context, link: Link, who: Who): String? {
        synchronized(tokens) { known(ctx, link)[who.id]?.let { return it } }
        synchronized(signing) {
            synchronized(tokens) { known(ctx, link)[who.id]?.let { return it } }
            // A failed sign-in is not tried again on every request: each page asks for dozens of images.
            val slot = link.key + " " + who.id
            if (SystemClock.elapsedRealtime() < (waits[slot] ?: 0L)) return null
            val t = signIn(ctx, link, who)
            if (t == null) {
                // An app that Jellyfin turned away shares the link's own device meanwhile, so it can wait longer.
                val refused = who.id != link.own.id && GatewayInfo.publicInfo(refresh = true) != null
                waits[slot] = SystemClock.elapsedRealtime() + if (refused) 60_000 else 5_000
                return null
            }
            waits.remove(slot)
            synchronized(tokens) {
                // The link can be renewed or removed while Jellyfin answers.
                if (byKey(ctx, link.key) == null) {
                    logout(listOf(t))
                    return null
                }
                val map = known(ctx, link)
                map[who.id] = t
                logout(map.keys.filter { it != link.own.id }.dropLast(MOST_APPS).mapNotNull { map.remove(it) })
                keep(ctx, link, map)
            }
            return t
        }
    }

    /** Drops a token Jellyfin refused (HTTP 401) so the next request signs in again. */
    fun invalidate(ctx: Context, link: Link, who: Who, used: String): Unit = synchronized(tokens) {
        val map = known(ctx, link)
        if (map[who.id] == used) {
            map.remove(who.id)
            keep(ctx, link, map)
        }
    }

    /** The link user's Jellyfin account (`/Users/Me`), signing in again once when the token was dropped. */
    fun me(ctx: Context, link: Link, who: Who?): String? {
        repeat(2) {
            val (device, t) = enter(ctx, link, who)
            if (t == null) return null
            get("/Users/Me", GatewayHttp.authHeader(device, t))?.let { return it }
            invalidate(ctx, link, device, t)
        }
        return null
    }

    /** The devices that come in through links. Signing one out would not last: its link lets it in again. */
    fun hasLinkedPlayer(ctx: Context): Boolean = onLinks(ctx).isNotEmpty() || !playerDevices(ctx).isNullOrEmpty()

    private fun onLinks(ctx: Context): Set<String> = synchronized(tokens) { all(ctx).flatMapTo(HashSet()) { known(ctx, it).keys.toList() } }

    private fun adminAuth(ctx: Context): String {
        val admin = JellyfinLibraryClient.adminToken(ctx)
        return "MediaBrowser Client=\"Aurel Server\", Device=\"Android\", DeviceId=\"aurel-gateway\", Version=\"1.0\", Token=\"$admin\""
    }

    /** One call with the administrator's right. Null when Jellyfin refused it or is not there. */
    internal fun asAdmin(ctx: Context, method: String, path: String, json: JSONObject? = null): String? =
        runCatching { call(method, path, json?.toString(), adminAuth(ctx)) }.getOrNull()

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
        val onLinks = onLinks(ctx)
        (0 until items.length()).mapNotNull { index ->
            val device = items.getJSONObject(index)
            val id = device.optString("Id")
            if (id.isBlank() || id in onLinks || device.optString("AppName") != "Aurel Player") null
            else PlayerDevice(id, device.optString("Name") + " · " + device.optString("LastUserName") + " · " + id.takeLast(6))
        }
    }.getOrNull()

    fun removePlayer(ctx: Context, device: PlayerDevice): Boolean = runCatching {
        playerDevices(ctx)?.contains(device) == true &&
            call("DELETE", "/Devices?id=" + enc(device.id), null, adminAuth(ctx)) != null
    }.getOrDefault(false)

    private fun forget(ctx: Context, link: Link) {
        val gone = synchronized(tokens) { known(ctx, link).values.toList().also { tokens.remove(link.key) } }
        sp(ctx).edit().remove("tok_" + link.key).remove("apps_" + link.key).apply()
        logout(gone)
    }

    private fun logout(gone: List<String>) {
        if (gone.isNotEmpty()) Thread({
            gone.forEach { t -> runCatching { post("/Sessions/Logout", null, "MediaBrowser Token=\"$t\"") } }
        }, "aurel-gateway-logout").start()
    }

    /**
     * Signs the link's user in without asking anyone: with the password the app already knows (or none), else by a
     * Quick Connect code that the app's administrator key approves for that user.
     */
    private fun signIn(ctx: Context, link: Link, who: Who): String? {
        val auth = GatewayHttp.authHeader(who, null)
        try {
            val u = JellyfinAccountManager.getRegisteredUsers(ctx).firstOrNull { plain(it.id) == plain(link.userId) }
            if (u != null && (!u.hasPassword || u.knownPlaintextPassword.isNotEmpty())) {
                val body = JSONObject().put("Username", u.username).put("Pw", if (u.hasPassword) u.knownPlaintextPassword else "")
                post("/Users/AuthenticateByName", body.toString(), auth)?.let { r ->
                    JSONObject(r).optString("AccessToken").takeIf { it.isNotEmpty() }?.let { return it }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "password sign-in: " + t.javaClass.simpleName)
        }
        return try { quickConnect(ctx, link, auth) } catch (t: Throwable) {
            Log.w(TAG, "Quick Connect sign-in: " + t.javaClass.simpleName)
            null
        }
    }

    private fun quickConnect(ctx: Context, link: Link, auth: String): String? {
        val adminAuth = adminAuth(ctx)
        if (!ensureQuickConnect(ctx)) return null
        val init = JSONObject(post("/QuickConnect/Initiate", null, auth) ?: return null)
        val secret = init.optString("Secret")
        val code = init.optString("Code")
        if (secret.isEmpty() || code.isEmpty()) return null
        val ok = post("/QuickConnect/Authorize?code=" + enc(code) + "&userId=" + enc(link.userId), null, adminAuth)
        if (ok?.trim() != "true") return null
        val res = post("/Users/AuthenticateWithQuickConnect", JSONObject().put("Secret", secret).toString(), auth) ?: return null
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
