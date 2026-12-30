package com.medram.aurelserver.services

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.medram.aurelserver.JellyfinAccountManager
import com.medram.aurelserver.UnifiedAccount
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Minimal Jellyfin REST client used by the Library tab and the auto-delete engine.
 *
 * Authentication, in order: the cached token (re-validated once per process), the app's unified account
 * ([UnifiedAccount]), an API key created in jellyfin.db, then AuthenticateByName with passwords the
 * app already knows. A request answered with HTTP 401 drops the token and signs in again once.
 * Credentials that Jellyfin refused are not retried automatically, so the account is never locked out by
 * repeated failed logins.
 */
object JellyfinLibraryClient {

    private const val TAG = "JellyfinLibraryClient"
    private val BASE get() = "http://127.0.0.1:${Ports.jellyfin}"
    private const val KEY_NAME = "FishbowlLibrary"
    private const val PREFS = "jellyfin_library_client"
    private const val CLIENT = "Client=\"Aurel Server\", Device=\"Android\", DeviceId=\"fishbowl-library\", Version=\"1.0\""
    private const val MAX_IMAGE_BYTES = 6 * 1024 * 1024

    class LibItem {
        @JvmField var id: String = ""
        /** Movie, Series, Season, Episode */
        @JvmField var type: String = ""
        @JvmField var name: String = ""
        @JvmField var seriesName: String? = null
        @JvmField var seriesId: String? = null
        @JvmField var seasonNumber: Int = -1
        @JvmField var episodeNumber: Int = -1
        @JvmField var year: Int = 0
        @JvmField var childCount: Int = 0
        @JvmField var played: Boolean = false
        @JvmField var playCount: Int = 0
        @JvmField var lastPlayedMs: Long = 0L
        @JvmField var playedBy: String? = null
        /** ImageTags.Primary of the item (null when it has no primary image). */
        @JvmField var imageTag: String? = null
        /** SeriesPrimaryImageTag for episodes / seasons. */
        @JvmField var seriesImageTag: String? = null

        fun displayTitle(): String {
            if ("Episode" == type) {
                val s = seriesName ?: ""
                val code = if (seasonNumber >= 0 && episodeNumber >= 0) {
                    String.format(Locale.US, " S%02dE%02d", seasonNumber, episodeNumber)
                } else ""
                return "$s$code - $name".trim()
            }
            if ("Movie" == type && year > 0) return "$name ($year)"
            return name
        }
    }

    open class ApiException @JvmOverloads constructor(m: String, @JvmField val status: Int = 0) : Exception(m)

    /** No usable sign-in: the UI should offer a sign-in form. */
    class AuthException(m: String) : ApiException(m, 401)

    /** Jellyfin is not listening on port 8096. */
    class UnreachableException(m: String) : ApiException(m, 0)

    private class Login(val token: String, val userId: String?, val userName: String?)

    @Volatile private var token: String? = null
    @Volatile private var tokenTrusted = false
    @Volatile private var tokenUserId: String? = null
    @Volatile private var tokenUserName: String? = null
    @Volatile private var failedUnifiedFp: String? = null
    @Volatile private var lastAuthCode = 0
    @Volatile private var adminKey: String? = null
    @Volatile private var adminKeyCheckedAt = 0L

    // ------------------------------------------------------------------ authentication

    private val diag = StringBuilder()

    private fun d(line: String) {
        Log.w(TAG, line)
        synchronized(diag) { if (diag.length < 1200) diag.append("\n- ").append(line) }
    }

    private fun unreachable() = UnreachableException("The library server is off. Start it, then try again.")

    private fun appCtx(ctx: Context): Context = ctx.applicationContext ?: ctx

    /**
     * Returns a working token, signing in when needed. Throws [UnreachableException] when Jellyfin is
     * not running and [AuthException] when no automatic sign-in worked.
     */
    @Synchronized
    @JvmStatic
    @Throws(ApiException::class)
    fun getToken(ctx: Context): String {
        val app = appCtx(ctx)
        if (token == null) {
            token = LibraryPrefs.getToken(app)
            tokenTrusted = false
            restoreIdentity(app, token)
        }
        token?.let { if (tokenTrusted) return it }
        synchronized(diag) { diag.setLength(0) }
        val saved = token
        if (saved != null) {
            val code = check(saved)
            if (code == 200) {
                tokenTrusted = true
                return saved
            }
            if (code < 0) throw unreachable()
            d("Saved sign-in was rejected by Jellyfin (HTTP $code)")
            forgetToken(app)
        } else if (!isReachable()) {
            throw unreachable()
        }

        tryUnified(app)?.let {
            remember(app, it)
            return it.token
        }
        val key = createApiKeyInDb()
        if (key != null) {
            val code = check(key)
            if (code == 200) {
                remember(app, Login(key, null, null))
                return key
            }
            d("API key in jellyfin.db was not accepted (HTTP $code)")
        }
        authenticateWithStoredPassword(app)?.let {
            remember(app, it)
            return it.token
        }
        Log.w(TAG, "automatic sign-in failed:" + synchronized(diag) { diag.toString() })
        throw AuthException("Could not sign in to Jellyfin automatically.")
    }

    /**
     * A token that can administer Jellyfin (plugins, settings, restart): the app's own API key when it works,
     * else the normal sign-in. The unified account may be a plain user, which Jellyfin refuses for those calls.
     */
    @JvmStatic
    @Throws(ApiException::class)
    fun adminToken(ctx: Context): String {
        val app = appCtx(ctx)
        var k = adminKey
        // the Stremio addon asks for every request it makes: re-check the key at most once a minute
        if (k != null && System.currentTimeMillis() - adminKeyCheckedAt < 60_000) return k
        if (k != null && check(k) == 200) {
            adminKeyCheckedAt = System.currentTimeMillis()
            return k
        }
        if (!isReachable()) throw unreachable()
        k = createApiKeyInDb()
        if (k != null && check(k) == 200) {
            adminKey = k
            adminKeyCheckedAt = System.currentTimeMillis()
            return k
        }
        adminKey = null
        return getToken(app)
    }

    /**
     * Signs in with the given credentials, remembers the password and caches the token.
     * Returns null on success, otherwise a readable error.
     */
    @Synchronized
    @JvmStatic
    fun loginAndStore(ctx: Context, username: String?, password: String?): String? {
        val app = appCtx(ctx)
        synchronized(diag) { diag.setLength(0) }
        val user = username?.trim() ?: ""
        if (user.isEmpty()) return "Enter a username."
        if (!isReachable()) return "The library server is off. Start it, then try again."
        val unified = isUnifiedCredential(app, user, password)
        val l = authenticate(user, password)
        if (l == null) {
            if (unified) failedUnifiedFp = fingerprint(user, password)
            if (lastAuthCode == 401) return "Jellyfin did not accept this username or password."
            if (lastAuthCode > 0) return "Sign-in failed (HTTP $lastAuthCode)."
            return "Sign-in failed. Is Jellyfin running?"
        }
        if (unified) failedUnifiedFp = null
        remember(app, l)
        if (!password.isNullOrEmpty()) {
            try { JellyfinAccountManager.storeKnownPassword(app, user, password) } catch (ignored: Throwable) {}
        }
        return null
    }

    /** True when the app account (unified username / password) was already refused by Jellyfin. */
    @JvmStatic
    fun hasUnifiedLoginFailed(ctx: Context): Boolean = try {
        if (!UnifiedAccount.isConfigured(ctx)) false
        else fingerprint(UnifiedAccount.getUsername(ctx).trim(), UnifiedAccount.getPassword(ctx)) == failedUnifiedFp
    } catch (t: Throwable) {
        false
    }

    /** Name of the Jellyfin user the current token belongs to (null for API keys / unknown). */
    @JvmStatic
    fun currentUserName(): String? = tokenUserName

    @JvmStatic
    fun suggestedUsername(ctx: Context): String {
        try {
            val us = users(ctx)
            us.firstOrNull { it.isAdmin }?.let { return it.username }
            if (us.isNotEmpty()) return us[0].username
        } catch (ignored: Throwable) {}
        return ""
    }

    /** True when Jellyfin answers /System/Info/Public (no sign-in needed). */
    @JvmStatic
    fun isReachable(): Boolean {
        var c: HttpURLConnection? = null
        return try {
            c = open("/System/Info/Public", "GET", null)
            c.connectTimeout = 2000
            c.readTimeout = 5000
            c.responseCode < 500
        } catch (e: Throwable) {
            false
        } finally {
            c?.disconnect()
        }
    }

    /**
     * Jellyfin's sessions active in the last [seconds] (JSON array), for the anonymous usage stats: with the admin key
     * the addon already uses (it sees every user's sessions), else the normal sign-in. Null when Jellyfin is down.
     */
    @JvmStatic
    fun recentSessionsJson(ctx: Context, seconds: Int): String? {
        if (!isReachable()) return null
        val path = "/Sessions?activeWithinSeconds=$seconds"
        adminKey?.let { k ->
            var c: HttpURLConnection? = null
            try {
                c = open(path, "GET", k)
                if (c.responseCode == 200) return readAll(c)
            } catch (_: Throwable) {
            } finally {
                c?.disconnect()
            }
        }
        return try { get(ctx, path) } catch (_: Throwable) { null }
    }

    /** HTTP status of GET /System/Info with the token (any signed-in user or API key), -1 when unreachable. */
    private fun check(t: String): Int {
        var c: HttpURLConnection? = null
        return try {
            c = open("/System/Info", "GET", t)
            c.responseCode
        } catch (e: Throwable) {
            d("Jellyfin check failed: " + e.javaClass.simpleName)
            -1
        } finally {
            c?.disconnect()
        }
    }

    private fun fingerprint(user: String?, pass: String?): String =
        (user?.lowercase(Locale.ROOT) ?: "") + ":" + Integer.toHexString(pass?.hashCode() ?: 0)

    private fun isUnifiedCredential(app: Context, user: String, pass: String?): Boolean = try {
        UnifiedAccount.isConfigured(app) &&
            UnifiedAccount.getUsername(app).trim().equals(user, ignoreCase = true) &&
            UnifiedAccount.getPassword(app) == (pass ?: "")
    } catch (t: Throwable) {
        false
    }

    private fun tryUnified(app: Context): Login? {
        try {
            if (!UnifiedAccount.isConfigured(app)) return null
            val u = UnifiedAccount.getUsername(app).trim()
            val p = UnifiedAccount.getPassword(app)
            val fp = fingerprint(u, p)
            if (fp == failedUnifiedFp) {
                d("App account '$u' was refused before; not retrying automatically")
                return null
            }
            val l = authenticate(u, p)
            if (l == null) {
                failedUnifiedFp = fp
                return null
            }
            failedUnifiedFp = null
            try { JellyfinAccountManager.storeKnownPassword(app, u, p) } catch (ignored: Throwable) {}
            return l
        } catch (t: Throwable) {
            d("App account sign-in: " + t.javaClass.simpleName)
            return null
        }
    }

    private fun prefs(app: Context) = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun remember(app: Context, l: Login) {
        token = l.token
        tokenTrusted = true
        tokenUserId = l.userId
        tokenUserName = l.userName
        LibraryPrefs.setToken(app, l.token)
        val e = prefs(app).edit().putString("token_fp", Integer.toHexString(l.token.hashCode()))
        if (l.userId != null) e.putString("user_id", l.userId) else e.remove("user_id")
        if (l.userName != null) e.putString("user_name", l.userName) else e.remove("user_name")
        e.apply()
    }

    private fun restoreIdentity(app: Context, t: String?) {
        tokenUserId = null
        tokenUserName = null
        if (t == null) return
        val sp = prefs(app)
        if (Integer.toHexString(t.hashCode()) != sp.getString("token_fp", "")) return
        tokenUserId = sp.getString("user_id", null)
        tokenUserName = sp.getString("user_name", null)
    }

    private fun forgetToken(app: Context) {
        token = null
        tokenTrusted = false
        tokenUserId = null
        tokenUserName = null
        LibraryPrefs.setToken(app, null)
        prefs(app).edit().clear().apply()
    }

    /** Drops [used] after a 401, unless another thread already replaced it. */
    @Synchronized
    private fun invalidate(ctx: Context, used: String?) {
        if (used != null && used == token) forgetToken(appCtx(ctx))
    }

    private fun createApiKeyInDb(): String? {
        var db: SQLiteDatabase? = null
        try {
            val dbFile = JellyfinAccountManager.getJellyfinDatabaseFile()
            if (!dbFile.exists()) {
                d("jellyfin.db not found at " + dbFile.absolutePath)
                return null
            }
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            var existing: String? = null
            db.rawQuery("SELECT AccessToken FROM ApiKeys WHERE Name = ?", arrayOf(KEY_NAME)).use { cur ->
                if (cur.moveToFirst()) existing = cur.getString(0)
            }
            if (!existing.isNullOrEmpty()) return existing

            val raw = ByteArray(16)
            SecureRandom().nextBytes(raw)
            val key = raw.joinToString("") { String.format(Locale.US, "%02x", it) }

            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.0000000", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            val now = fmt.format(Date())
            val cv = ContentValues()
            cv.put("DateCreated", now)
            cv.put("DateLastActivity", now)
            cv.put("Name", KEY_NAME)
            cv.put("AccessToken", key)
            val row = db.insert("ApiKeys", null, cv)
            if (row < 0) d("ApiKeys insert returned $row")
            return if (row >= 0) key else null
        } catch (t: Throwable) {
            d("API key in jellyfin.db: " + t.javaClass.simpleName + " " + t.message)
            return null
        } finally {
            try { db?.close() } catch (ignored: Throwable) {}
        }
    }

    private fun authenticateWithStoredPassword(ctx: Context): Login? {
        try {
            val users = JellyfinAccountManager.getRegisteredUsers(ctx)
            if (users.isEmpty()) {
                d("No Jellyfin users could be read from jellyfin.db")
                return null
            }
            // Administrators first, then everybody else (admin detection can fail on some schemas).
            for (pass in 0 until 2) {
                for (u in users) {
                    if ((pass == 0) != u.isAdmin) continue
                    val pw: String = if (!u.hasPassword) {
                        ""
                    } else if (!u.knownPlaintextPassword.isNullOrEmpty()) {
                        // Already verified against the PBKDF2 hash in jellyfin.db, so this login will not fail.
                        u.knownPlaintextPassword
                    } else {
                        // Never guess: a failed login counts towards Jellyfin's lockout.
                        d("User '${u.username}' has a password the app does not know yet")
                        continue
                    }
                    authenticate(u.username, pw)?.let { return it }
                }
            }
        } catch (t: Throwable) {
            d("Stored-password login: " + t.javaClass.simpleName + " " + t.message)
        }
        return null
    }

    /** POST /Users/AuthenticateByName {Username, Pw}; returns token + user, or null (lastAuthCode set). */
    private fun authenticate(username: String, pw: String?): Login? {
        lastAuthCode = 0
        var c: HttpURLConnection? = null
        try {
            val body = JSONObject()
            body.put("Username", username)
            body.put("Pw", pw ?: "")
            c = URL("$BASE/Users/AuthenticateByName").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 3000
            c.readTimeout = 20000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json")
            val authHeader = "MediaBrowser $CLIENT"
            c.setRequestProperty("Authorization", authHeader)
            c.setRequestProperty("X-Emby-Authorization", authHeader)
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            lastAuthCode = code
            if (code == 200) {
                val res = JSONObject(readAll(c))
                val t = res.optString("AccessToken", "")
                if (t.isEmpty()) return null
                val u = res.optJSONObject("User")
                return Login(t, u?.optString("Id", null), if (u == null) username else u.optString("Name", username))
            }
            d("Sign-in as '$username': HTTP $code")
        } catch (t: Throwable) {
            d("Sign-in as '$username': " + t.javaClass.simpleName + " " + t.message)
        } finally {
            c?.disconnect()
        }
        return null
    }

    // ------------------------------------------------------------------ HTTP helpers

    /**
     * Signs a request to Jellyfin. The Authorization header is the one Jellyfin 10.11+ / 12 always accepts; the old
     * X-Emby-Token header is refused there unless legacy authorization is switched on, so it is only sent as well.
     */
    @JvmStatic
    fun authorize(c: HttpURLConnection, t: String?) {
        if (t == null) return
        c.setRequestProperty("Authorization", "MediaBrowser $CLIENT, Token=\"$t\"")
        c.setRequestProperty("X-Emby-Token", t)
    }

    @Throws(Exception::class)
    private fun open(pathAndQuery: String, method: String, t: String?): HttpURLConnection {
        val c = URL(BASE + pathAndQuery).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 3000
        c.readTimeout = 30000
        authorize(c, t)
        c.setRequestProperty("Accept", "application/json")
        return c
    }

    private fun readAll(c: HttpURLConnection): String = c.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

    private fun httpError(code: Int, method: String): ApiException {
        if (code == 403) {
            return ApiException(
                if ("DELETE" == method) "This Jellyfin account is not allowed to delete media (HTTP 403)."
                else "Jellyfin refused access (HTTP 403). Sign in with an administrator account.",
                code
            )
        }
        if (code == 404) return ApiException("Not found in Jellyfin (HTTP 404). Refresh the list.", code)
        if (code >= 500) return ApiException("Jellyfin server error (HTTP $code).", code)
        return ApiException("Jellyfin returned HTTP $code", code)
    }

    /** Authenticated request (optional JSON body); on 401 the token is dropped and the request retried once. */
    @Throws(ApiException::class)
    private fun request(ctx: Context, method: String, pathAndQuery: String, jsonBody: String? = null): String {
        for (attempt in 0 until 2) {
            val t = getToken(ctx)
            var c: HttpURLConnection? = null
            try {
                c = open(pathAndQuery, method, t)
                if (jsonBody != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                }
                val code = c.responseCode
                if (code == 401) {
                    invalidate(ctx, t)
                    if (attempt == 0) continue
                    throw AuthException("Jellyfin rejected the sign-in (HTTP 401). Sign in again.")
                }
                if (code >= 400) throw httpError(code, method)
                return if (code == 204) "" else readAll(c)
            } catch (e: ApiException) {
                throw e
            } catch (e: ConnectException) {
                throw unreachable()
            } catch (e: SocketTimeoutException) {
                throw ApiException("Jellyfin did not answer in time. Try again.")
            } catch (e: Throwable) {
                throw ApiException("Jellyfin request failed (" + e.javaClass.simpleName + ").")
            } finally {
                c?.disconnect()
            }
        }
        throw AuthException("Jellyfin rejected the sign-in. Sign in again.")
    }

    @Throws(ApiException::class)
    private fun get(ctx: Context, pathAndQuery: String): String = request(ctx, "GET", pathAndQuery)

    /**
     * Downloads an item's primary image scaled by Jellyfin to [maxWidthPx] and decodes it (RGB_565).
     * Returns null when there is no image or on any error. Blocking.
     */
    @JvmStatic
    fun loadPrimaryImage(ctx: Context, itemId: String?, tag: String?, maxWidthPx: Int): Bitmap? {
        if (itemId.isNullOrEmpty()) return null
        var c: HttpURLConnection? = null
        try {
            val t = getToken(ctx)
            val q = "/Items/" + enc(itemId) + "/Images/Primary?maxWidth=" + maxOf(32, maxWidthPx) + "&quality=85" +
                (if (!tag.isNullOrEmpty()) "&tag=" + enc(tag) else "")
            c = open(q, "GET", t)
            c.setRequestProperty("Accept", "image/*")
            c.readTimeout = 15000
            if (c.responseCode != 200) return null
            val bos = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    bos.write(buf, 0, n)
                    if (bos.size() > MAX_IMAGE_BYTES) return null
                }
            }
            val data = bos.toByteArray()
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(data, 0, data.size, o)
            if (o.outWidth <= 0) return null
            var sample = 1
            while (o.outWidth / (sample * 2) >= maxOf(1, maxWidthPx)) sample *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            o2.inPreferredConfig = Bitmap.Config.RGB_565
            return BitmapFactory.decodeByteArray(data, 0, data.size, o2)
        } catch (e: Throwable) {
            return null
        } finally {
            c?.disconnect()
        }
    }

    // ------------------------------------------------------------------ users & parsing

    @JvmStatic
    fun users(ctx: Context): List<JellyfinAccountManager.JellyfinUser> = JellyfinAccountManager.getRegisteredUsers(ctx)

    /** User whose library is listed: the signed-in user, else the first administrator. */
    @Throws(ApiException::class)
    private fun queryUserId(ctx: Context): String {
        getToken(ctx)
        val uid = tokenUserId
        if (!uid.isNullOrEmpty()) return uid
        return primaryUserId(ctx)
    }

    @Throws(ApiException::class)
    private fun primaryUserId(ctx: Context): String {
        val us = users(ctx)
        us.firstOrNull { it.isAdmin && it.id.isNotEmpty() }?.let { return it.id }
        if (us.isNotEmpty() && us[0].id.isNotEmpty()) return us[0].id
        // jellyfin.db not readable: ask the server (works with administrator tokens and API keys).
        val all = serverUsers(ctx)
        all.firstOrNull { it[2] == "1" }?.let { return it[0] }
        if (all.isNotEmpty()) return all[0][0]
        throw ApiException("No Jellyfin users found.")
    }

    /** [id, name, isAdmin "1"/"0"] from GET /Users (administrator only); empty on failure. */
    private fun serverUsers(ctx: Context): List<Array<String>> {
        val out = ArrayList<Array<String>>()
        try {
            val a = JSONArray(get(ctx, "/Users"))
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (o.optString("Id", "").isEmpty()) continue
                val admin = o.optJSONObject("Policy")?.optBoolean("IsAdministrator", false) == true
                out.add(arrayOf(o.optString("Id"), o.optString("Name", ""), if (admin) "1" else "0"))
            }
        } catch (ignored: Throwable) {}
        return out
    }

    private fun parseDate(s: String?): Long {
        if (s == null || s.length < 19) return 0L
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            f.timeZone = TimeZone.getTimeZone("UTC")
            f.parse(s.substring(0, 19))?.time ?: 0L
        } catch (t: Throwable) {
            0L
        }
    }

    private fun optStr(o: JSONObject?, k: String): String? {
        if (o == null || o.isNull(k)) return null
        val v = o.optString(k, "")
        return v.ifEmpty { null }
    }

    @Throws(Exception::class)
    private fun parseItems(body: String, userName: String?): List<LibItem> {
        val out = ArrayList<LibItem>()
        val arr = JSONObject(body).optJSONArray("Items") ?: return out
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val it = LibItem()
            it.id = o.optString("Id")
            it.type = o.optString("Type")
            it.name = o.optString("Name")
            it.seriesName = optStr(o, "SeriesName")
            it.seriesId = optStr(o, "SeriesId")
            if (o.has("ParentIndexNumber") && !o.isNull("ParentIndexNumber")) it.seasonNumber = o.optInt("ParentIndexNumber", -1)
            if (o.has("IndexNumber") && !o.isNull("IndexNumber")) {
                if ("Season" == it.type) it.seasonNumber = o.optInt("IndexNumber", -1)
                else it.episodeNumber = o.optInt("IndexNumber", -1)
            }
            it.year = o.optInt("ProductionYear", 0)
            it.childCount = o.optInt("ChildCount", 0)
            it.imageTag = optStr(o.optJSONObject("ImageTags"), "Primary")
            it.seriesImageTag = optStr(o, "SeriesPrimaryImageTag")
            o.optJSONObject("UserData")?.let { ud ->
                it.played = ud.optBoolean("Played", false)
                it.playCount = ud.optInt("PlayCount", 0)
                it.lastPlayedMs = parseDate(optStr(ud, "LastPlayedDate"))
            }
            it.playedBy = userName
            out.add(it)
        }
        return out
    }

    private fun enc(s: String?): String = try {
        URLEncoder.encode(s ?: "", "UTF-8")
    } catch (t: Throwable) {
        s ?: ""
    }

    /** URL-encodes with %20 for spaces (query values of the library endpoints). */
    private fun q(s: String): String = try {
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    } catch (e: Exception) {
        s
    }

    // ------------------------------------------------------------------ queries

    private fun unexpected(t: Throwable) = ApiException("Unexpected answer from Jellyfin: " + t.message)

    /** Runs a query, turning anything but an [ApiException] into "unexpected answer". */
    @Throws(ApiException::class)
    private fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: ApiException) {
        throw e
    } catch (t: Throwable) {
        throw unexpected(t)
    }

    @JvmStatic
    @Throws(ApiException::class)
    fun movies(ctx: Context): List<LibItem> = guarded {
        val uid = queryUserId(ctx)
        parseItems(
            get(
                ctx, "/Items?userId=" + enc(uid) +
                    "&IncludeItemTypes=Movie&Recursive=true&SortBy=SortName&SortOrder=Ascending" +
                    "&EnableUserData=true&EnableImageTypes=Primary&ImageTypeLimit=1&EnableTotalRecordCount=false"
            ), null
        )
    }

    @JvmStatic
    @Throws(ApiException::class)
    fun series(ctx: Context): List<LibItem> = guarded {
        val uid = queryUserId(ctx)
        parseItems(
            get(
                ctx, "/Items?userId=" + enc(uid) +
                    "&IncludeItemTypes=Series&Recursive=true&SortBy=SortName&SortOrder=Ascending" +
                    "&Fields=ChildCount&EnableUserData=true&EnableImageTypes=Primary&ImageTypeLimit=1" +
                    "&EnableTotalRecordCount=false"
            ), null
        )
    }

    /** The Jellyfin id of every film and series, by IMDb id. */
    @Throws(ApiException::class)
    fun byImdb(ctx: Context): Map<String, String> = guarded {
        val all = JSONObject(
            get(
                ctx, "/Items?userId=" + enc(queryUserId(ctx)) + "&IncludeItemTypes=Movie,Series&Recursive=true&Fields=ProviderIds" +
                    "&EnableImages=false&EnableUserData=false&EnableTotalRecordCount=false"
            )
        ).optJSONArray("Items") ?: JSONArray()
        (0 until all.length()).mapNotNull { all.optJSONObject(it) }.mapNotNull { o ->
            o.optJSONObject("ProviderIds")?.optString("Imdb")?.takeIf { it.startsWith("tt") }?.let { it to o.optString("Id") }
        }.toMap()
    }

    /** Real seasons of a series (isMissing=false hides Jellyfin's virtual "missing" placeholders). */
    @JvmStatic
    @Throws(ApiException::class)
    fun seasons(ctx: Context, seriesId: String?): List<LibItem> = guarded {
        val uid = queryUserId(ctx)
        parseItems(
            get(
                ctx, "/Shows/" + enc(seriesId) + "/Seasons?userId=" + enc(uid) +
                    "&Fields=ChildCount&isMissing=false&enableUserData=true"
            ), null
        )
    }

    @JvmStatic
    @Throws(ApiException::class)
    fun episodes(ctx: Context, seriesId: String?, seasonId: String?): List<LibItem> = guarded {
        val uid = queryUserId(ctx)
        parseItems(
            get(
                ctx, "/Shows/" + enc(seriesId) + "/Episodes?userId=" + enc(uid) +
                    (if (seasonId != null) "&seasonId=" + enc(seasonId) else "") +
                    "&isMissing=false&enableUserData=true"
            ), null
        )
    }

    /**
     * Played movies and episodes across all users, most recently watched first. When several users
     * watched the same item, the latest watch wins. Users the signed-in account may not read are skipped.
     */
    @JvmStatic
    @Throws(ApiException::class)
    fun recentlyWatched(ctx: Context, limitPerUser: Int): List<LibItem> = guarded {
        val best = HashMap<String, LibItem>()
        val who = ArrayList<Array<String?>>()
        for (u in users(ctx)) if (u.id.isNotEmpty()) who.add(arrayOf(u.id, u.username))
        if (who.isEmpty()) for (u in serverUsers(ctx)) who.add(arrayOf(u[0], u[1]))
        if (who.isEmpty()) who.add(arrayOf(queryUserId(ctx), tokenUserName))
        var firstError: ApiException? = null
        var ok = 0
        for (u in who) {
            val body = try {
                get(
                    ctx, "/Items?userId=" + enc(u[0]) +
                        "&Filters=IsPlayed&Recursive=true&IncludeItemTypes=Movie,Episode" +
                        "&SortBy=DatePlayed&SortOrder=Descending&Limit=" + limitPerUser +
                        "&EnableUserData=true&EnableImageTypes=Primary&ImageTypeLimit=1&EnableTotalRecordCount=false"
                )
            } catch (e: ApiException) {
                if (e is AuthException || e is UnreachableException) throw e
                if (firstError == null) firstError = e
                continue
            }
            ok++
            for (it in parseItems(body, u[1])) {
                if (it.lastPlayedMs <= 0) continue
                val cur = best[it.id]
                if (cur == null || it.lastPlayedMs > cur.lastPlayedMs) best[it.id] = it
            }
        }
        if (ok == 0 && firstError != null) throw firstError
        best.values.sortedByDescending { it.lastPlayedMs }
    }

    /** Deletes an item (and its files on disk, as Jellyfin does for library deletion). Throws a readable error. */
    @JvmStatic
    @Throws(ApiException::class)
    fun deleteItemOrThrow(ctx: Context, itemId: String?) {
        request(ctx, "DELETE", "/Items/" + enc(itemId))
    }

    /** Same as [deleteItemOrThrow] but returns false instead of throwing. */
    @JvmStatic
    fun deleteItem(ctx: Context, itemId: String?): Boolean = try {
        deleteItemOrThrow(ctx, itemId)
        true
    } catch (e: Throwable) {
        Log.w(TAG, "deleteItem failed: " + e.message)
        false
    }

    // ------------------------------------------------------------------ libraries (virtual folders)

    /** Jellyfin libraries: [{Name, CollectionType, Locations[], ItemId}, ...]. */
    @JvmStatic
    @Throws(ApiException::class)
    fun virtualFolders(ctx: Context): JSONArray {
        val r = get(ctx, "/Library/VirtualFolders")
        return try {
            if (r.trim().isEmpty()) JSONArray() else JSONArray(r)
        } catch (e: JSONException) {
            throw ApiException("Unexpected answer from Jellyfin.")
        }
    }

    /** Adds a folder to an existing library (no scan; call [refreshLibraries]). */
    @JvmStatic
    @Throws(ApiException::class)
    fun addLibraryPath(ctx: Context, library: String, path: String) {
        val body = try {
            JSONObject().put("Name", library).put("PathInfo", JSONObject().put("Path", path)).toString()
        } catch (e: JSONException) {
            throw ApiException("Invalid library request.")
        }
        request(ctx, "POST", "/Library/VirtualFolders/Paths?refreshLibrary=false", body)
    }

    /** Removes a folder from a library. Files on disk are not touched. */
    @JvmStatic
    @Throws(ApiException::class)
    fun removeLibraryPath(ctx: Context, library: String, path: String) {
        request(ctx, "DELETE", "/Library/VirtualFolders/Paths?name=" + q(library) + "&path=" + q(path) + "&refreshLibrary=false")
    }

    /** Creates a library ("movies" or "tvshows") with one folder and starts its scan. */
    @JvmStatic
    @Throws(ApiException::class)
    fun createLibrary(ctx: Context, name: String, collectionType: String, path: String) {
        request(
            ctx, "POST",
            "/Library/VirtualFolders?name=" + q(name) + "&collectionType=" + q(collectionType) +
                "&paths=" + q(path) + "&refreshLibrary=true",
            "{\"LibraryOptions\":{}}"
        )
    }

    /**
     * Returns the Jellyfin API key named [appName] (Dashboard > API Keys), creating it when missing.
     * Needs an administrator sign-in. The key is returned to the caller only; it is never logged.
     */
    @JvmStatic
    @Throws(ApiException::class)
    fun ensureApiKey(ctx: Context, appName: String): String {
        findApiKey(ctx, appName)?.let { return it }
        request(ctx, "POST", "/Auth/Keys?app=" + q(appName))
        return findApiKey(ctx, appName) ?: throw ApiException("Jellyfin did not create the API key for $appName.")
    }

    @Throws(ApiException::class)
    private fun findApiKey(ctx: Context, appName: String): String? {
        val r = get(ctx, "/Auth/Keys")
        try {
            val items = JSONObject(if (r.trim().isEmpty()) "{}" else r).optJSONArray("Items") ?: return null
            for (i in 0 until items.length()) {
                val k = items.optJSONObject(i) ?: continue
                if (!appName.equals(k.optString("AppName", ""), ignoreCase = true)) continue
                val tok = k.optString("AccessToken", "")
                if (tok.isNotEmpty()) return tok
            }
            return null
        } catch (e: JSONException) {
            throw ApiException("Unexpected answer from Jellyfin.")
        }
    }

    /** Starts a scan of every library. */
    @JvmStatic
    @Throws(ApiException::class)
    fun refreshLibraries(ctx: Context) {
        request(ctx, "POST", "/Library/Refresh")
    }
}
