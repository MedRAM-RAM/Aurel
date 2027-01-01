package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinController
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Settings > Addons & Subtitles: the languages Jellyfin uses (metadata, audio, subtitles), automatic subtitles
 * and intro skipping, kept on the server by the app so nothing has to be set in Jellyfin's web page.
 * Every pass is idempotent: it writes only what differs, so new libraries and users pick the choices up too.
 */
object JellyfinMediaSetup {
    private const val TAG = "JellyfinMediaSetup"
    private const val PREFS = "aurel_media_setup"
    private val BASE get() = "http://127.0.0.1:${Ports.jellyfin}"

    const val INTRO_GUID = "c83d86bb-a1e0-4c35-a113-e2101cf4ee6b"
    private const val INTRO_NAME = "Intro Skipper"
    private const val INTRO_REPO = "https://intro-skipper.org/manifest.json"

    /** Most subtitles kept per language for one movie or episode. */
    const val MAX_PER_LANGUAGE = 5

    private var ex: ScheduledExecutorService? = null

    fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ choices

    /** Jellyfin's metadata language ("ar", "pt-BR"), or "" while the user has not chosen one. */
    @JvmStatic fun metadataLanguage(c: Context): String = prefs(c).getString("meta", "") ?: ""

    @JvmStatic
    fun setMetadataLanguage(c: Context, tag: String) {
        prefs(c).edit().putString("meta", tag).putBoolean("meta_refresh", true).apply()
        applyNow(c)
    }

    /** Preferred audio language (B code), "" = the file's default track. */
    @JvmStatic fun audioLanguage(c: Context): String = prefs(c).getString("audio", "") ?: ""

    @JvmStatic
    fun setAudioLanguage(c: Context, code: String) {
        prefs(c).edit().putString("audio", code).apply()
        applyNow(c)
    }

    /** Subtitle languages, the preferred one first. Defaults to the app's language and English. */
    @JvmStatic
    fun subtitleLanguages(c: Context): List<String> {
        val saved = prefs(c).getString("subs", null)
        if (saved != null) return MediaLanguages.parseList(saved)
        val ui = MediaLanguages.normalize(I18n.currentLanguage())
        return listOfNotNull(ui, "eng").distinct()
    }

    @JvmStatic
    fun setSubtitleLanguages(c: Context, codes: List<String>) {
        prefs(c).edit().putString("subs", codes.distinct().joinToString(",")).apply()
        applyNow(c)
    }

    @JvmStatic fun isAutoSubtitles(c: Context): Boolean = prefs(c).getBoolean("auto_subs", true)

    @JvmStatic
    fun setAutoSubtitles(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("auto_subs", on).apply()
        if (on) applyNow(c)
    }

    @JvmStatic fun isIntroSkip(c: Context): Boolean = prefs(c).getBoolean("intro", true)

    @JvmStatic
    fun setIntroSkip(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("intro", on).apply()
        applyNow(c)
    }

    /** What the last pass did about intro skipping, in English (translated when shown). */
    @JvmStatic fun introStatus(c: Context): String = prefs(c).getString("intro_status", "") ?: ""

    /** What the last pass did about the languages, in English (translated when shown). */
    @JvmStatic fun languageStatus(c: Context): String = prefs(c).getString("lang_status", "") ?: ""

    private fun status(c: Context, key: String, s: String) = prefs(c).edit().putString(key, s).apply()

    // ------------------------------------------------------------------ schedule

    /** Starts the pass every 5 minutes (first after 90 s). Safe to call again. */
    @JvmStatic
    @Synchronized
    fun start(c: Context) {
        if (ex != null) return
        val app = c.applicationContext ?: c
        val e = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "media-setup").also { it.isDaemon = true; it.priority = Thread.MIN_PRIORITY } }
        ex = e
        e.scheduleWithFixedDelay({ tick(app) }, 90, 300, TimeUnit.SECONDS)
    }

    /** Runs a pass now, off the calling thread (after a change in the settings). */
    @JvmStatic
    fun applyNow(c: Context) {
        val app = c.applicationContext ?: c
        start(app)
        ex?.execute { tick(app) }
    }

    private fun tick(c: Context) {
        try {
            if (!JellyfinLibraryClient.isReachable()) return
            try { SharedLibraries.tick(c) } catch (t: Throwable) { Log.w(TAG, "libraries: ${t.message}") }
            try { applyLanguages(c) } catch (t: Throwable) { Log.w(TAG, "languages: ${t.message}"); status(c, "lang_status", "Could not reach Jellyfin settings.") }
            try { ensureIntroSkip(c) } catch (t: Throwable) { Log.w(TAG, "intro: ${t.message}") }
            try { SeekPictures.tick(c) } catch (t: Throwable) { Log.w(TAG, "seek pictures: ${t.message}") }
            try { AutoSubtitles.tick(c) } catch (t: Throwable) { Log.w(TAG, "subtitles: ${t.message}") }
        } catch (t: Throwable) {
            Log.w(TAG, "tick: ${t.message}")
        }
    }

    // ------------------------------------------------------------------ HTTP

    class Reply(val code: Int, val body: String) {
        val ok get() = code in 200..299
    }

    /** An admin request to the local Jellyfin. Tokens stay in the header, never in the URL or a log line. */
    @JvmStatic
    fun http(c: Context, method: String, path: String, body: String? = null, readTimeoutMs: Int = 30_000): Reply {
        val token = JellyfinLibraryClient.adminToken(c)
        val conn = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 3000
            conn.readTimeout = readTimeoutMs
            JellyfinLibraryClient.authorize(conn, token)
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            } else if (method == "POST") {
                conn.setFixedLengthStreamingMode(0)
            }
            val code = conn.responseCode
            val stream = if (code < 400) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return Reply(code, text)
        } finally {
            conn.disconnect()
        }
    }

    internal fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    // ------------------------------------------------------------------ languages

    /** Country for metadata: the tag's own ("pt-BR"), else the phone's, else US. */
    @JvmStatic
    fun countryFor(tag: String, phone: Locale = Locale.getDefault()): String {
        val region = Locale.forLanguageTag(tag).country
        if (region.isNotEmpty()) return region
        return phone.country.takeIf { it.length == 2 } ?: "US"
    }

    /**
     * Server metadata language, each library's metadata language, and every user's audio / subtitle choices.
     * After the metadata language changed, every library is refreshed once in the new language.
     */
    private fun applyLanguages(c: Context) {
        val p = prefs(c)
        val meta = metadataLanguage(c)
        if (meta.isNotEmpty()) {
            val country = countryFor(meta)
            val cfg = http(c, "GET", "/System/Configuration")
            if (cfg.ok) {
                val o = JSONObject(cfg.body)
                if (o.optString("PreferredMetadataLanguage") != meta || o.optString("MetadataCountryCode") != country) {
                    o.put("PreferredMetadataLanguage", meta).put("MetadataCountryCode", country)
                    http(c, "POST", "/System/Configuration", o.toString())
                }
            }
            val libs = http(c, "GET", "/Library/VirtualFolders")
            if (libs.ok) {
                val arr = JSONArray(libs.body)
                for (i in 0 until arr.length()) {
                    val lib = arr.getJSONObject(i)
                    val id = lib.optString("ItemId").takeIf { it.isNotEmpty() } ?: continue
                    val opts = lib.optJSONObject("LibraryOptions") ?: continue
                    if (opts.optString("PreferredMetadataLanguage") != meta || opts.optString("MetadataCountryCode") != country) {
                        opts.put("PreferredMetadataLanguage", meta).put("MetadataCountryCode", country)
                        http(c, "POST", "/Library/VirtualFolders/LibraryOptions", JSONObject().put("Id", id).put("LibraryOptions", opts).toString())
                    }
                }
                if (p.getBoolean("meta_refresh", false)) {
                    var all = true
                    for (i in 0 until arr.length()) {
                        val id = arr.getJSONObject(i).optString("ItemId").takeIf { it.isNotEmpty() } ?: continue
                        val r = http(c, "POST", "/Items/$id/Refresh?metadataRefreshMode=FullRefresh&imageRefreshMode=Default" +
                            "&replaceAllMetadata=true&replaceAllImages=false")
                        if (!r.ok) all = false
                    }
                    if (all) p.edit().putBoolean("meta_refresh", false).apply()
                }
            }
        }

        val subs = subtitleLanguages(c)
        val audio = audioLanguage(c)
        val users = http(c, "GET", "/Users")
        if (users.ok) {
            val arr = JSONArray(users.body)
            for (i in 0 until arr.length()) {
                val u = arr.getJSONObject(i)
                val id = u.optString("Id").takeIf { it.isNotEmpty() } ?: continue
                val cfg = u.optJSONObject("Configuration") ?: continue
                if (!wantUserConfig(cfg, subs.firstOrNull() ?: "", audio)) continue
                if (!http(c, "POST", "/Users/Configuration?userId=$id", cfg.toString()).ok) {
                    http(c, "POST", "/Users/$id/Configuration", cfg.toString())
                }
            }
        }
        status(c, "lang_status", "Applied in Jellyfin.")
    }

    /** Sets the audio / subtitle choices in a Jellyfin user configuration; true when something changed. */
    @JvmStatic
    fun wantUserConfig(cfg: JSONObject, subtitle: String, audio: String): Boolean {
        var changed = false
        fun set(k: String, v: Any) {
            if (cfg.opt(k)?.toString() != v.toString()) {
                cfg.put(k, v)
                changed = true
            }
        }
        if (subtitle.isNotEmpty()) {
            set("SubtitleLanguagePreference", subtitle)
            set("SubtitleMode", "Always")
        }
        set("AudioLanguagePreference", audio)
        set("PlayDefaultAudioTrack", audio.isEmpty())
        return changed
    }

    // ------------------------------------------------------------------ intro skip

    private fun sameGuid(a: String, b: String) = a.replace("-", "").equals(b.replace("-", ""), true)

    /** Nobody has played anything in the last 10 minutes: Jellyfin may be restarted. */
    internal fun idle(c: Context): Boolean {
        val r = http(c, "GET", "/Sessions?activeWithinSeconds=600")
        if (!r.ok) return false
        val arr = JSONArray(r.body)
        return (0 until arr.length()).none { arr.getJSONObject(it).has("NowPlayingItem") }
    }

    private fun restartWhenIdle(c: Context, why: String) {
        if (idle(c)) {
            status(c, "intro_status", "Restarting Jellyfin to load intro skipping...")
            JellyfinController.getInstance().restart(c)
        } else {
            status(c, "intro_status", why)
        }
    }

    /**
     * Installs the Intro Skipper plugin from its repository (intros only, no credits), keeps its settings, and
     * restarts Jellyfin to load it once nothing is playing. Switched off, the plugin is disabled.
     */
    private fun ensureIntroSkip(c: Context) {
        val want = isIntroSkip(c)
        val plugins = http(c, "GET", "/Plugins")
        if (!plugins.ok) return
        val arr = JSONArray(plugins.body)
        val plugin = (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { sameGuid(it.optString("Id"), INTRO_GUID) }
        val info = http(c, "GET", "/System/Info")
        val pendingRestart = info.ok && JSONObject(info.body).optBoolean("HasPendingRestart")

        if (!want) {
            if (plugin != null && plugin.optString("Status") == "Active") {
                http(c, "POST", "/Plugins/${plugin.optString("Id")}/${plugin.optString("Version")}/Disable")
                restartWhenIdle(c, "Intro skipping turns off at the next Jellyfin restart.")
            } else {
                status(c, "intro_status", "Off")
            }
            return
        }
        if (plugin == null) {
            if (pendingRestart && prefs(c).getBoolean("intro_requested", false)) {
                restartWhenIdle(c, "Installed. Jellyfin restarts to load it when nothing is playing.")
                return
            }
            val askedAt = prefs(c).getLong("intro_req_at", 0)
            if (System.currentTimeMillis() - askedAt < 30 * 60_000L) return // Jellyfin is still downloading it
            addRepository(c)
            val r = http(c, "POST", "/Packages/Installed/${enc(INTRO_NAME)}?assemblyGuid=$INTRO_GUID&repositoryUrl=${enc(INTRO_REPO)}")
            if (r.ok) {
                prefs(c).edit().putBoolean("intro_requested", true).putLong("intro_req_at", System.currentTimeMillis()).apply()
                status(c, "intro_status", "Downloading the intro detector...")
            } else {
                status(c, "intro_status", "Could not install the intro detector. Trying again later.")
            }
            return
        }
        prefs(c).edit().putBoolean("intro_requested", false).putLong("intro_req_at", 0).apply()
        when (plugin.optString("Status")) {
            "Active" -> {
                configureIntroSkipper(c, plugin.optString("Id"))
                status(c, "intro_status", "Active: intros are found when an episode is added.")
            }
            "Disabled" -> {
                http(c, "POST", "/Plugins/${plugin.optString("Id")}/${plugin.optString("Version")}/Enable")
                restartWhenIdle(c, "Turned on. Jellyfin restarts to load it when nothing is playing.")
            }
            "Restart" -> restartWhenIdle(c, "Installed. Jellyfin restarts to load it when nothing is playing.")
            else -> status(c, "intro_status", "Could not start the intro detector in this Jellyfin version.")
        }
    }

    private fun addRepository(c: Context) {
        val r = http(c, "GET", "/Repositories")
        if (!r.ok) return
        val repos = JSONArray(r.body)
        for (i in 0 until repos.length()) {
            if (repos.getJSONObject(i).optString("Url").equals(INTRO_REPO, true)) return
        }
        repos.put(JSONObject().put("Name", INTRO_NAME).put("Url", INTRO_REPO).put("Enabled", true))
        http(c, "POST", "/Repositories", repos.toString())
    }

    /** Intros only (the user's choice), found as soon as an episode is added, light on the phone. */
    @JvmStatic
    fun introSettings(cfg: JSONObject): Boolean {
        val want = linkedMapOf<String, Any>(
            "ScanIntroduction" to true, "ScanCredits" to false, "ScanRecap" to false, "ScanPreview" to false,
            "ScanCommercial" to false, "AutoDetectIntros" to true, "UpdateMediaSegments" to true, "MaxParallelism" to 1,
        )
        var changed = false
        for ((k, v) in want) {
            if (cfg.has(k) && cfg.opt(k)?.toString() != v.toString()) {
                cfg.put(k, v)
                changed = true
            }
        }
        return changed
    }

    private fun configureIntroSkipper(c: Context, id: String) {
        val r = http(c, "GET", "/Plugins/$id/Configuration")
        if (!r.ok) return
        val cfg = JSONObject(r.body)
        if (introSettings(cfg)) http(c, "POST", "/Plugins/$id/Configuration", cfg.toString())
    }
}
