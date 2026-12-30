package com.medram.aurelserver

import com.medram.aurelserver.services.Ports
import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import com.medram.aurelserver.services.JellyfinLibraryClient
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.StackFolderSync
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * One username / password for every service: Jellyfin (user), Sonarr, Radarr, Prowlarr (Forms login)
 * and Transmission (RPC authentication). The account is stored locally and pushed to each service
 * when it is running; services that are offline stay "pending" until the next apply.
 */
object UnifiedAccount {

    const val PREFS = "fishbowl_unified_account"
    private const val K_USER = "username"
    private const val K_PASS = "password"
    private const val K_SETUP_DONE = "first_run_done"
    private const val TAG = "UnifiedAccount"

    @JvmField
    val SERVICES: Array<String> = arrayOf("jellyfin", "sonarr", "radarr", "prowlarr", "transmission")

    fun interface Progress {
        fun onStatus(serviceId: String, status: String, message: String?)
    }

    private fun sp(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ storage

    @JvmStatic
    fun isConfigured(c: Context): Boolean = getUsername(c).isNotEmpty() && getPassword(c).isNotEmpty()

    @JvmStatic
    fun getUsername(c: Context): String = sp(c).getString(K_USER, "") ?: ""

    @JvmStatic
    fun getPassword(c: Context): String = sp(c).getString(K_PASS, "") ?: ""

    /** Set when a backup brought back Jellyfin's users: only then can someone sign in to an existing account. */
    @JvmStatic
    fun markAccountsRestored(c: Context) { try { File(c.applicationContext.noBackupFilesDir, "accounts_restored").createNewFile() } catch (_: Throwable) {} }

    @JvmStatic
    fun canSignIn(c: Context): Boolean = File(c.applicationContext.noBackupFilesDir, "accounts_restored").exists()

    @JvmStatic
    fun isFirstRunDone(c: Context): Boolean = sp(c).getBoolean(K_SETUP_DONE, false)

    @JvmStatic
    fun setFirstRunDone(c: Context) { sp(c).edit().putBoolean(K_SETUP_DONE, true).apply() }

    private fun SharedPreferences.Editor.resetStatuses(): SharedPreferences.Editor {
        for (s in SERVICES) putString("status_$s", "pending").remove("msg_$s").remove("sig_$s")
        return this
    }

    @JvmStatic
    fun save(c: Context, user: String?, pass: String?) {
        sp(c).edit().putString(K_USER, user).putString(K_PASS, pass).resetStatuses().apply()
    }

    const val RESTORE_MARKER = "unified_account_recheck"

    /** Called at start-up: a restore leaves a marker, then all services go back to "pending" and are re-checked. */
    @JvmStatic
    fun afterRestoreIfNeeded(c: Context) {
        val marker = File(c.filesDir, RESTORE_MARKER)
        if (!marker.exists()) return
        sp(c).edit().resetStatuses().commit()
        marker.delete()
    }

    /** Forgets the stored account (services keep whatever login they already have). */
    @JvmStatic
    fun clear(c: Context) {
        val e = sp(c).edit().remove(K_USER).remove(K_PASS)
        for (s in SERVICES) e.remove("status_$s").remove("msg_$s").remove("sig_$s")
        e.apply()
    }

    /** ok / pending / failed / none */
    @JvmStatic
    fun getStatus(c: Context, id: String): String =
        sp(c).getString("status_$id", if (isConfigured(c)) "pending" else "none") ?: "none"

    @JvmStatic
    fun getMessage(c: Context, id: String): String = sp(c).getString("msg_$id", "") ?: ""

    @JvmStatic
    fun hasPending(c: Context): Boolean = isConfigured(c) && SERVICES.any { "ok" != getStatus(c, it) }

    private fun setStatus(c: Context, id: String, status: String, msg: String?, cb: Progress?) {
        sp(c).edit().putString("status_$id", status).putString("msg_$id", msg ?: "")
            .putLong("time_$id", System.currentTimeMillis()).apply()
        cb?.onStatus(id, status, msg)
    }

    /** What went wrong at one service, in plain words; the technical text goes to the log. */
    private fun plain(t: Throwable): String {
        Log.w(TAG, "account: ${t.message}")
        return when (t) {
            is HttpError -> "It refused the account (HTTP ${t.code})"
            is java.io.IOException -> "It did not answer. Try again."
            else -> "The account could not be applied. Try again."
        }
    }

    /** Returns null when the password is acceptable. */
    @JvmStatic
    fun validate(user: String?, pass: String?): String? {
        if (user == null || user.trim().length < 3) return "The name needs at least 3 letters"
        if (!user.trim().matches(Regex("[A-Za-z0-9._-]+"))) return "Use English letters and digits only, also . _ -"
        if (pass == null || pass.length < 6) return "The password needs at least 6 letters or digits"
        if (pass.startsWith("{")) return "The password cannot start with {"
        return null
    }

    // ------------------------------------------------------------------ Transmission helper

    /** Adds the Basic header to a Transmission RPC connection when an account exists. */
    @JvmStatic
    fun authorize(conn: HttpURLConnection?, c: Context?) {
        try {
            if (conn == null || c == null || !isConfigured(c)) return
            val raw = getUsername(c) + ":" + getPassword(c)
            conn.setRequestProperty("Authorization", "Basic " + Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
        } catch (ignored: Throwable) {}
    }

    // ------------------------------------------------------------------ apply

    private val APPLY_LOCK = ReentrantLock()

    /** Blocking: call from a background thread. */
    @JvmStatic
    fun applyAll(ctx: Context, force: Boolean, cb: Progress?) {
        val c = ctx.applicationContext
        if (!isConfigured(c)) return
        // One pass at a time (the screen, SYNC STACK and service starts can all ask). An automatic pass simply skips
        // when another is running; a forced one (new password, APPLY NOW) waits for it and then runs.
        if (force) APPLY_LOCK.lock() else if (!APPLY_LOCK.tryLock()) return
        try {
            applyAllLocked(c, force, cb)
        } finally {
            APPLY_LOCK.unlock()
        }
    }

    private fun applyAllLocked(c: Context, force: Boolean, cb: Progress?) {
        val user = getUsername(c).trim()
        val pass = getPassword(c)

        if (force || due(c, "jellyfin")) applyJellyfin(c, user, pass, cb)
        if (force || due(c, "sonarr")) applyArr(c, "sonarr", Ports.sonarr, "/api/v3", user, pass, cb)
        if (force || due(c, "radarr")) applyArr(c, "radarr", Ports.radarr, "/api/v3", user, pass, cb)
        if (force || due(c, "prowlarr")) applyArr(c, "prowlarr", Ports.prowlarr, "/api/v1", user, pass, cb)
        if (force || due(c, "transmission")) applyTransmission(c, cb)
        // Same automatic sync: one set of folders for Transmission, Radarr / Sonarr and Jellyfin, and the
        // Radarr / Sonarr -> Jellyfin API-key connections. (SYNC STACK runs it itself; here only on APPLY NOW.)
        if (force) try {
            StackFolderSync.syncFolders(c, null)
        } catch (t: Throwable) {
            Log.w(TAG, "folder sync: " + t.message)
        }
    }

    /** Automatic passes retry "pending" services; a "failed" one is retried at most every 6 hours. */
    private fun due(c: Context, id: String): Boolean {
        val st = getStatus(c, id)
        if ("ok" == st) return false
        if ("failed" != st) return true
        return System.currentTimeMillis() - sp(c).getLong("time_$id", 0) > 6L * 3600 * 1000
    }

    /** True when an automatic pass would do something (pending, or a failure old enough to retry). */
    @JvmStatic
    fun hasDue(c: Context): Boolean = isConfigured(c) && SERVICES.any { due(c, it) }

    // ---- Sonarr / Radarr / Prowlarr

    private fun appName(id: String): String = when (id) {
        "sonarr" -> "Sonarr"
        "radarr" -> "Radarr"
        else -> "Prowlarr"
    }

    /**
     * Makes a host-config body pass the *arr validators. The app binds the services to 0.0.0.0, which the
     * validator rejects ("use * instead"), so the body sends * (same meaning: listen on every interface).
     */
    @Throws(Exception::class)
    private fun sanitizeHostConfig(host: JSONObject, id: String) {
        val bind = host.optString("bindAddress", "*")
        if (bind.isEmpty() || "0.0.0.0" == bind) host.put("bindAddress", "*")
        val name = appName(id)
        val inst = host.optString("instanceName", "")
        if (inst.isEmpty() || !inst.lowercase(Locale.US).contains(name.lowercase(Locale.US))) host.put("instanceName", name)
        if (host.optString("branch", "").isEmpty()) host.put("branch", if ("prowlarr" == id) "master" else "main")
        // Radarr 7 validates AllowedHosts as a list of host names and refuses "*" (HTTP 400). The app sets "*" through
        // the service's environment (*__SERVER__ALLOWEDHOSTS), which still applies at runtime; the body just has
        // to pass the validator, and an empty list means "no restriction".
        if (host.has("allowedHosts")) {
            val ah = host.optString("allowedHosts", "")
            if (ah.contains("*") || ah.contains("://")) host.put("allowedHosts", "")
        }
        if (host.has("backupInterval") && host.optInt("backupInterval", 7) !in 1..7) host.put("backupInterval", 7)
        if (host.has("backupRetention") && host.optInt("backupRetention", 28) !in 1..90) host.put("backupRetention", 28)
        if (host.has("logSizeLimit") && host.optInt("logSizeLimit", 1) !in 1..10) host.put("logSizeLimit", 1)
        if (host.optBoolean("enableSsl", false)) {
            val sslPort = host.optInt("sslPort", 0)
            if (sslPort <= 0 || sslPort > 65535) host.put("enableSsl", false)
        }
        if (host.optBoolean("proxyEnabled", false) && host.optString("proxyHostname", "").isEmpty()) {
            host.put("proxyEnabled", false)
        }
        val port = host.optInt("port", 0)
        if (port <= 0 || port > 65535) host.put("port", if ("sonarr" == id) Ports.sonarr else if ("radarr" == id) Ports.radarr else Ports.prowlarr)
    }

    private fun applyArr(c: Context, id: String, port: Int, api: String, user: String, pass: String, cb: Progress?) {
        try {
            val mgr = MediaServiceManager.getInstance(c)
            if (!portOpen(port)) {
                setStatus(c, id, "pending", "Not running", cb)
                return
            }
            val key = mgr.getServiceApiKey(id)
            if (key.isNullOrEmpty()) {
                setStatus(c, id, "pending", "It has not been started yet", cb)
                return
            }
            val base = "http://127.0.0.1:$port$api"
            val host = JSONObject(http("GET", "$base/config/host", key, null, null))

            // Already signed in with this account? Then leave the service alone: re-sending the login re-hashes the
            // password, drops every open web session and can make the service restart in the middle of a sync.
            if (arrAlreadySignedIn(host, port, user, pass)) {
                if (signature(user, pass) != sp(c).getString("sig_$id", "")) {
                    if ("prowlarr" != id) syncTransmissionClient(base, key, user, pass)
                    sp(c).edit().putString("sig_$id", signature(user, pass)).apply()
                }
                setStatus(c, id, "ok", "", cb)
                return
            }

            sanitizeHostConfig(host, id)
            host.put("authenticationMethod", "forms")
            // Same rule the app enforces in config.xml at every start: with an account set, the web UI always asks
            // for it (on the phone and on the network), so signing out really signs out. The in-app tabs talk to the
            // service with its API key and are not affected.
            host.put("authenticationRequired", "enabled")
            host.put("username", user)
            host.put("password", pass)
            host.put("passwordConfirmation", pass)
            putHostConfig(base, key, host)

            // Keep the Transmission download client in Radarr / Sonarr in sync with the new credentials.
            if ("prowlarr" != id) syncTransmissionClient(base, key, user, pass)

            // Verify the new login really works on the web UI (the service may need a moment after the change).
            var verdict = verifyFormsLogin(port, user, pass)
            var i = 0
            while (verdict == 0 && i < 3) {
                Thread.sleep(1500)
                verdict = verifyFormsLogin(port, user, pass)
                i++
            }
            if (verdict < 0) {
                setStatus(c, id, "failed", "Saved, but the new password was refused at login", cb)
                return
            }
            sp(c).edit().putString("sig_$id", signature(user, pass)).apply()
            setStatus(c, id, "ok", "", cb)
        } catch (t: Throwable) {
            setStatus(c, id, "failed", plain(t), cb)
        }
    }

    /**
     * True when the service already uses Forms login and accepts exactly this username and password. The check is a
     * real login attempt against the web UI, so it is right even when the host config hides the stored password.
     */
    @JvmStatic
    fun arrAlreadySignedIn(host: JSONObject?, port: Int, user: String, pass: String): Boolean {
        if (host == null) return false
        if (!"forms".equals(host.optString("authenticationMethod", ""), ignoreCase = true)) return false
        val current = host.optString("username", "")
        if (current.isNotEmpty() && !current.equals(user, ignoreCase = true)) return false
        return verifyFormsLogin(port, user, pass) > 0
    }

    /** Non-reversible fingerprint of the account, used to tell whether a service already got this exact account. */
    private fun signature(user: String, pass: String): String = try {
        val d = MessageDigest.getInstance("SHA-256").digest((user.lowercase(Locale.US) + "\n" + pass).toByteArray(Charsets.UTF_8))
        d.take(12).joinToString("") { "%02x".format(it) }
    } catch (t: Throwable) {
        ""
    }

    private fun syncTransmissionClient(base: String, key: String, user: String, pass: String) {
        try {
            val arr = JSONArray(http("GET", "$base/downloadclient", key, null, null))
            for (i in 0 until arr.length()) {
                val cl = arr.optJSONObject(i)
                if (cl == null || cl.optString("implementation") !in listOf("Transmission", "QBittorrent") ||
                    cl.optString("name") !in listOf("Transmission", "qBittorrent")) continue
                val fields = cl.optJSONArray("fields") ?: continue
                var sawUser = false
                var sawPass = false
                for (j in 0 until fields.length()) {
                    val f = fields.optJSONObject(j) ?: continue
                    if ("username".equals(f.optString("name"), ignoreCase = true)) {
                        f.put("value", user)
                        sawUser = true
                    } else if ("password".equals(f.optString("name"), ignoreCase = true)) {
                        f.put("value", pass)
                        sawPass = true
                    }
                }
                if (!sawUser) fields.put(JSONObject().put("name", "username").put("value", user))
                if (!sawPass) fields.put(JSONObject().put("name", "password").put("value", pass))
                http("PUT", base + "/downloadclient/" + cl.optInt("id") + "?forceSave=true", key, cl.toString(), null)
            }
        } catch (ignored: Throwable) {
            // non fatal: wiring is repaired on the next SYNC STACK
        }
    }

    /** 1 = accepted, -1 = refused, 0 = could not tell. Forms login answers with a redirect either way. */
    @JvmStatic
    fun verifyFormsLogin(port: Int, user: String, pass: String): Int {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("http://127.0.0.1:$port/login?returnUrl=/").openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 4000
            conn.readTimeout = 10000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val form = "username=" + URLEncoder.encode(user, "UTF-8") + "&password=" + URLEncoder.encode(pass, "UTF-8") + "&rememberMe=true"
            conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val loc = conn.getHeaderField("Location")
            when {
                code in 300..399 && loc != null -> if (loc.contains("loginFailed")) -1 else 1
                code == 401 || code == 403 -> -1
                else -> 0
            }
        } catch (t: Throwable) {
            0
        } finally {
            conn?.disconnect()
        }
    }

    // ---- Transmission

    private fun applyTransmission(c: Context, cb: Progress?) {
        try {
            val mgr = MediaServiceManager.getInstance(c)
            val svc = mgr.getService("transmission")
            if (svc == null || !svc.isInstalled) {
                setStatus(c, "transmission", "pending", "Not installed", cb)
                return
            }
            if (!portOpen(svc.manifest.defaultPort)) {
                // Not running: the credentials are written into settings.json the next time it starts.
                setStatus(c, "transmission", "pending", "Will apply at next start", cb)
                return
            }
            // Already protected by this account (anonymous call refused, authenticated call accepted)? Keep it running.
            val anon = rpcProbe(c, false)
            val authed = rpcProbe(c, true)
            if (anon == 401 && (authed == 200 || authed == 409)) {
                setStatus(c, "transmission", "ok", "", cb)
                return
            }
            // The account is only read at start-up. The restart waits for the old process to end: its port closes first,
            // while it still saves its torrents, and a start asked for in that time was ignored.
            val back = CountDownLatch(1)
            mgr.restartService("transmission") { back.countDown() }
            back.await(120, TimeUnit.SECONDS)
            if (!portOpen(svc.manifest.defaultPort)) {
                setStatus(c, "transmission", "failed", "Did not come back after restart", cb)
                return
            }
            // Verify: an authenticated call must be accepted (200 or the 409 session challenge).
            val code = rpcProbe(c, true)
            if (code == 200 || code == 409) setStatus(c, "transmission", "ok", "", cb)
            else setStatus(c, "transmission", "failed", "It refused the account (HTTP $code)", cb)
        } catch (t: Throwable) {
            setStatus(c, "transmission", "failed", plain(t), cb)
        }
    }

    private fun rpcProbe(c: Context, withAccount: Boolean): Int {
        if (com.medram.aurelserver.services.QBit.enabled(c)) {
            if (!withAccount) return 401
            return if (com.medram.aurelserver.services.QBit.verifyLogin(c)) 200 else -1
        }
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("http://127.0.0.1:${Ports.transmission}/transmission/rpc").openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            conn.readTimeout = 5000
            conn.requestMethod = "POST"
            conn.doOutput = true
            if (withAccount) authorize(conn, c)
            conn.outputStream.use { it.write("{\"method\":\"session-get\"}".toByteArray(Charsets.UTF_8)) }
            conn.responseCode
        } catch (t: Throwable) {
            -1
        } finally {
            conn?.disconnect()
        }
    }

    // ---- Jellyfin

    private val JF get() = "http://127.0.0.1:${Ports.jellyfin}"

    private fun applyJellyfin(c: Context, userIn: String, pass: String, cb: Progress?) {
        var user = userIn
        try {
            if (!portOpen(Ports.jellyfin)) {
                setStatus(c, "jellyfin", "pending", "Not running", cb)
                return
            }
            val pub = http("GET", "$JF/System/Info/Public", null, null, null)
            if (!com.medram.aurelserver.services.JellyfinIdentity.isOurs(pub, com.medram.aurelserver.services.JellyfinIdentity.own()) &&
                JellyfinController.getInstance().state != JellyfinController.State.RUNNING) {
                setStatus(c, "jellyfin", "pending", "Not running", cb) // another app's server answers there, ours is on its way
                return
            }
            val wizardDone = JSONObject(pub).optBoolean("StartupWizardCompleted", true)
            if (!wizardDone) {
                // Brand new server: finish the first-run wizard with this account.
                http("POST", "$JF/Startup/Configuration", null,
                    "{\"UICulture\":\"en-US\",\"MetadataCountryCode\":\"US\",\"PreferredMetadataLanguage\":\"en\"}", null)
                try { http("GET", "$JF/Startup/User", null, null, null) } catch (ignored: Throwable) {}
                http("POST", "$JF/Startup/User", null, JSONObject().put("Name", user).put("Password", pass).toString(), null)
                http("POST", "$JF/Startup/Complete", null, "", null)
                JellyfinAccountManager.storeKnownPassword(c, user, pass)
                setStatus(c, "jellyfin", "ok", "", cb)
                return
            }

            // Existing server: reuse the user if it exists, otherwise create an administrator.
            val existing = JellyfinAccountManager.getRegisteredUsers(c).firstOrNull { it.username != null && it.username.equals(user, ignoreCase = true) }
            if (existing != null) {
                user = existing.username
                if (jellyfinLoginWorks(user, pass)) {
                    JellyfinAccountManager.storeKnownPassword(c, user, pass)
                    setStatus(c, "jellyfin", "ok", "", cb)
                    return
                }
                var changed = false
                try {
                    val tok = JellyfinLibraryClient.getToken(c)
                    if (tok != null) {
                        val users = JSONArray(http("GET", "$JF/Users", null, null, tok))
                        for (i in 0 until users.length()) {
                            val u = users.optJSONObject(i)
                            if (u == null || !user.equals(u.optString("Name"), ignoreCase = true)) continue
                            val body = JSONObject().put("CurrentPw", "").put("NewPw", pass).put("ResetPassword", false)
                            http("POST", "$JF/Users/" + u.optString("Id") + "/Password", null, body.toString(), tok)
                            changed = true
                            break
                        }
                    }
                } catch (ignored: Throwable) {}
                if (!changed) changed = JellyfinAccountManager.setPassword(c, user, pass)
                if (!changed) {
                    setStatus(c, "jellyfin", "failed", "Could not update the existing user's password", cb)
                    return
                }
                JellyfinAccountManager.storeKnownPassword(c, user, pass)
                if (!jellyfinLoginWorks(user, pass)) {
                    setStatus(c, "jellyfin", "failed", "Password saved, but Jellyfin still refuses it (restart Jellyfin)", cb)
                    return
                }
                setStatus(c, "jellyfin", "ok", "", cb)
                return
            }
            val token = JellyfinLibraryClient.getToken(c)
            if (token == null) {
                setStatus(c, "jellyfin", "failed", "No administrator login available", cb)
                return
            }
            val created = http("POST", "$JF/Users/New", null, JSONObject().put("Name", user).put("Password", pass).toString(), token)
            val uid = JSONObject(created).optString("Id", "")
            if (uid.isNotEmpty()) {
                try {
                    val u = JSONObject(http("GET", "$JF/Users/$uid", null, null, token))
                    val pol = u.optJSONObject("Policy")
                    if (pol != null) {
                        pol.put("IsAdministrator", true)
                        http("POST", "$JF/Users/$uid/Policy", null, pol.toString(), token)
                    }
                } catch (ignored: Throwable) {}
            }
            JellyfinAccountManager.storeKnownPassword(c, user, pass)
            setStatus(c, "jellyfin", "ok", "", cb)
        } catch (t: Throwable) {
            // Not answering, or still busy with its first start: that passes, so it is tried again soon and not in six hours.
            val passing = t is java.io.IOException || (t is HttpError && t.code >= 500)
            setStatus(c, "jellyfin", if (passing) "pending" else "failed", plain(t), cb)
        }
    }

    private fun jellyfinLoginWorks(user: String, pass: String): Boolean = try {
        val auth = "MediaBrowser Client=\"Aurel Server\", Device=\"Android\", DeviceId=\"aurel-account\", Version=\"1.0\""
        val conn = URL("$JF/Users/AuthenticateByName").openConnection() as HttpURLConnection
        conn.connectTimeout = 4000
        conn.readTimeout = 15000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("X-Emby-Authorization", auth)
        conn.setRequestProperty("Authorization", auth)
        try {
            conn.outputStream.use { it.write(JSONObject().put("Username", user).put("Pw", pass).toString().toByteArray(Charsets.UTF_8)) }
            conn.responseCode == 200
        } finally {
            conn.disconnect()
        }
    } catch (t: Throwable) {
        false
    }

    /** True when the entered credentials belong to an existing Jellyfin user (used by "Sign in"). */
    @JvmStatic
    fun verifyAgainstJellyfin(c: Context, user: String, pass: String): Boolean {
        try {
            for (u in JellyfinAccountManager.getRegisteredUsers(c)) {
                if (u.username != null && u.username.equals(user.trim(), ignoreCase = true)) {
                    return u.hasPassword && JellyfinAccountManager.verifyPasswordHash(pass, u.passwordHash)
                }
            }
        } catch (ignored: Throwable) {}
        return false
    }

    @JvmStatic
    fun jellyfinHasUser(c: Context, user: String): Boolean = try {
        JellyfinAccountManager.getRegisteredUsers(c).any { it.username != null && it.username.equals(user.trim(), ignoreCase = true) }
    } catch (ignored: Throwable) {
        false
    }

    // ------------------------------------------------------------------ http

    /** Turns an *arr validation array or a JSON error object into one short line. */
    private fun readableError(body: String?): String {
        try {
            val t = body?.trim() ?: ""
            if (t.startsWith("[")) {
                val a = JSONArray(t)
                val sb = StringBuilder()
                var i = 0
                while (i < a.length() && i < 3) {
                    val o = a.optJSONObject(i)
                    i++
                    if (o == null) continue
                    if (sb.isNotEmpty()) sb.append("; ")
                    val prop = o.optString("propertyName", "")
                    if (prop.isNotEmpty()) sb.append(prop).append(": ")
                    sb.append(o.optString("errorMessage", ""))
                }
                return sb.toString()
            }
            if (t.startsWith("{")) {
                val o = JSONObject(t)
                val m = o.optString("message", o.optString("errorMessage", o.optString("title", "")))
                // ASP.NET problem details: {"title": "...validation errors...", "errors": {"$.field": ["..."]}}
                val errs = o.optJSONObject("errors")
                if (errs != null && errs.length() > 0) {
                    val sb = StringBuilder(m)
                    val it = errs.keys()
                    var n = 0
                    while (it.hasNext() && n++ < 3) {
                        val k = it.next()
                        val v = errs.optJSONArray(k)
                        sb.append(if (sb.isNotEmpty()) " " else "").append(k.replace("$.", ""))
                        if (v != null && v.length() > 0) sb.append(": ").append(v.optString(0))
                    }
                    return sb.toString()
                }
                return m
            }
            return if (t.length > 160) t.substring(0, 160) else t
        } catch (e: Throwable) {
            return ""
        }
    }

    private fun portOpen(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 700) }
        true
    } catch (t: Throwable) {
        false
    }

    private val AUTH_FIELDS = setOf("authenticationmethod", "authenticationrequired", "username", "password", "passwordconfirmation", "id")

    /**
     * PUT /config/host. A newer *arr can refuse a field it reads back from its own GET with a JSON type error
     * (HTTP 400 problem details naming "$.field"). Those fields are not the ones being changed, so they are dropped
     * (the service keeps its own value) and the request is sent once more.
     */
    @Throws(Exception::class)
    private fun putHostConfig(base: String, key: String, host: JSONObject) {
        val url = base + "/config/host/" + host.optInt("id", 1)
        try {
            http("PUT", url, key, host.toString(), null)
        } catch (e: HttpError) {
            if (e.code != 400) throw e
            val bad = ArrayList<String>()
            try {
                val errs = JSONObject(e.body.trim()).optJSONObject("errors")
                if (errs != null) {
                    val it = errs.keys()
                    while (it.hasNext()) {
                        var k = it.next().replace("$.", "")
                        val dot = k.indexOf('.')
                        if (dot > 0) k = k.substring(0, dot)
                        if (k.isNotEmpty() && !AUTH_FIELDS.contains(k.lowercase(Locale.US))) bad.add(k)
                    }
                }
            } catch (ignored: Throwable) {
                // not problem details: nothing to drop
            }
            if (bad.isEmpty()) throw e
            val retry = JSONObject(host.toString())
            val keys = host.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                for (b in bad) if (b.equals(k, ignoreCase = true)) retry.remove(k)
            }
            Log.w(TAG, "host config refused fields $bad, retrying without them")
            http("PUT", url, key, retry.toString(), null)
        }
    }

    /** HTTP failure with its status and raw body, so callers can react to specific answers. */
    class HttpError(msg: String, @JvmField val code: Int, body: String?) : Exception(msg) {
        @JvmField val body: String = body ?: ""
    }

    @Throws(Exception::class)
    private fun http(method: String, url: String, apiKey: String?, body: String?, jellyfinToken: String?): String {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 30000
            conn.requestMethod = method
            if (apiKey != null) conn.setRequestProperty("X-Api-Key", apiKey)
            if (jellyfinToken != null) {
                conn.setRequestProperty("X-Emby-Token", jellyfinToken)
                conn.setRequestProperty("Authorization", "MediaBrowser Token=\"$jellyfinToken\"")
            }
            if (body != null) {
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { r -> r.lineSequence().joinToString("") } ?: ""
            if (code >= 400) {
                val detail = readableError(text)
                val where = url.replace(Regex("\\?.*"), "").replace(Regex("^http://127\\.0\\.0\\.1:\\d+"), "")
                throw HttpError(
                    if (detail.isEmpty()) String.format(Locale.US, "HTTP %d at %s", code, where)
                    else String.format(Locale.US, "HTTP %d: %s", code, detail),
                    code, text
                )
            }
            return text
        } finally {
            conn?.disconnect()
        }
    }
}
