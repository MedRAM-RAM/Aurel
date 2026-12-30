package com.medram.aurelserver.services

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.termux.shared.termux.TermuxConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Watched history between Jellyfin and Trakt, run by the app.
 *
 * - To Trakt, every minute: titles Jellyfin marks as played (in Jellyfin, or by the Stremio / Nuvio addon, which marks
 *   them for the same user) are added to the Trakt history.
 * - From Trakt, every 10 minutes when Trakt says something changed: titles watched elsewhere and present in the
 *   library are marked as played in Jellyfin.
 *
 * A local copy of what Trakt knows as watched keeps a play from being sent twice and stops the two directions from
 * feeding each other. The Jellyfin user is the first administrator, the same one the Stremio addon uses.
 */
object TraktSync {
    private const val TAG = "TraktSync"
    private val JF get() = "http://127.0.0.1:${Ports.jellyfin}"
    private const val PULL_EVERY_MS = 10 * 60_000L
    private val LOCK = Any()

    private fun prefs(c: Context): SharedPreferences = TraktApi.prefs(c)

    @JvmStatic fun isPushEnabled(c: Context): Boolean = prefs(c).getBoolean("push", true)
    @JvmStatic fun setPushEnabled(c: Context, on: Boolean) { prefs(c).edit().putBoolean("push", on).apply() }
    @JvmStatic fun isPullEnabled(c: Context): Boolean = prefs(c).getBoolean("pull", true)
    @JvmStatic fun setPullEnabled(c: Context, on: Boolean) { prefs(c).edit().putBoolean("pull", on).apply() }

    /** Time of the last finished sync (ms), 0 when none. */
    @JvmStatic fun lastSyncAt(c: Context): Long = prefs(c).getLong("sync_at", 0)

    /** One line about the last sync: what was sent / marked, or why it failed. */
    @JvmStatic fun lastResult(c: Context): String = prefs(c).getString("sync_result", "") ?: ""

    private fun result(c: Context, text: String) {
        prefs(c).edit().putLong("sync_at", System.currentTimeMillis()).putString("sync_result", text).apply()
    }

    // ------------------------------------------------------------------ the old Jellyfin plugin

    /** Removes the Jellyfin Trakt plugin that earlier versions installed (only when this app installed it). */
    @JvmStatic
    fun removeLegacyPlugin(c: Context) {
        try {
            val old = c.applicationContext.getSharedPreferences("trakt_plugin", Context.MODE_PRIVATE)
            if (old.all.isEmpty()) return
            val dirs = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/plugins").listFiles()
            if (dirs != null) {
                for (d in dirs) {
                    if (d.isDirectory && d.name.startsWith("Trakt_")) JellyfinSubtitlesPlugin.deleteTree(d)
                }
            }
            old.edit().clear().apply()
            Log.i(TAG, "removed the old Jellyfin Trakt plugin")
        } catch (t: Throwable) {
            Log.w(TAG, "removeLegacyPlugin: " + t.message)
        }
    }

    // ------------------------------------------------------------------ keys

    /** Keys for a movie: "m:imdb:tt1", "m:tmdb:2". */
    @JvmStatic
    fun movieKeys(ids: JSONObject?): List<String> {
        val k = ArrayList<String>()
        if (ids == null) return k
        val imdb = str(ids, "imdb", "Imdb")
        val tmdb = str(ids, "tmdb", "Tmdb")
        if (imdb.startsWith("tt")) k.add("m:imdb:$imdb")
        if (tmdb.isNotEmpty() && tmdb != "0") k.add("m:tmdb:$tmdb")
        return k
    }

    /** Keys for a show: "imdb:tt1", "tvdb:2", "tmdb:3". */
    @JvmStatic
    fun showKeys(ids: JSONObject?): List<String> {
        val k = ArrayList<String>()
        if (ids == null) return k
        val imdb = str(ids, "imdb", "Imdb")
        val tvdb = str(ids, "tvdb", "Tvdb")
        val tmdb = str(ids, "tmdb", "Tmdb")
        if (imdb.startsWith("tt")) k.add("imdb:$imdb")
        if (tvdb.isNotEmpty() && tvdb != "0") k.add("tvdb:$tvdb")
        if (tmdb.isNotEmpty() && tmdb != "0") k.add("tmdb:$tmdb")
        return k
    }

    @JvmStatic
    fun episodeKey(showKey: String, season: Int, episode: Int): String = "e:$showKey:$season:$episode"

    private fun str(o: JSONObject?, a: String, b: String): String {
        if (o == null) return ""
        var v = o.opt(a)
        if (v == null || v === JSONObject.NULL) v = o.opt(b)
        return if (v == null || v === JSONObject.NULL) "" else v.toString().trim()
    }

    /** Every key of Trakt's /sync/watched/movies answer. */
    @JvmStatic
    fun watchedMovieKeys(arr: JSONArray?): Set<String> {
        val s = HashSet<String>()
        if (arr == null) return s
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i)?.optJSONObject("movie")
            if (m != null) s.addAll(movieKeys(m.optJSONObject("ids")))
        }
        return s
    }

    /** Every episode key of Trakt's /sync/watched/shows answer, once per show id kind. */
    @JvmStatic
    fun watchedEpisodeKeys(arr: JSONArray?): Set<String> {
        val s = HashSet<String>()
        if (arr == null) return s
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val show = e.optJSONObject("show")
            val seasons = e.optJSONArray("seasons")
            if (show == null || seasons == null) continue
            val keys = showKeys(show.optJSONObject("ids"))
            for (k in 0 until seasons.length()) {
                val se = seasons.optJSONObject(k) ?: continue
                val eps = se.optJSONArray("episodes") ?: continue
                for (j in 0 until eps.length()) {
                    val ep = eps.optJSONObject(j) ?: continue
                    for (sk in keys) s.add(episodeKey(sk, se.optInt("number"), ep.optInt("number")))
                }
            }
        }
        return s
    }

    /** Jellyfin's "2026-12-06T16:48:20.1234567Z" as Trakt's "2026-12-06T16:48:20.000Z"; now when missing. */
    @JvmStatic
    fun traktDate(jf: String?): String {
        if (jf != null && jf.length >= 19 && jf[10] == 'T') return jf.substring(0, 19) + ".000Z"
        return iso(System.currentTimeMillis()).substring(0, 19) + ".000Z"
    }

    @JvmStatic
    fun iso(ms: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date(ms))
    }

    // ------------------------------------------------------------------ local copy of Trakt's watched list

    private fun knownFile(c: Context) = File(c.filesDir, "trakt_watched.json")

    private fun loadKnown(c: Context): MutableSet<String> {
        val s = HashSet<String>()
        try {
            val a = JSONArray(String(knownFile(c).readBytes(), Charsets.UTF_8))
            for (i in 0 until a.length()) s.add(a.getString(i))
        } catch (ignored: Throwable) {}
        return s
    }

    private fun saveKnown(c: Context, s: Set<String>) {
        try {
            knownFile(c).writeBytes(JSONArray(s).toString().toByteArray(Charsets.UTF_8))
        } catch (t: Throwable) {
            Log.w(TAG, "saveKnown: " + t.message)
        }
    }

    // ------------------------------------------------------------------ Jellyfin

    @JvmStatic
    @Throws(Exception::class)
    fun jf(c: Context, method: String, path: String, body: String?): String {
        val token = JellyfinLibraryClient.adminToken(c)
        val conn = URL(JF + path).openConnection() as HttpURLConnection
        conn.connectTimeout = 4000
        conn.readTimeout = 60000
        conn.requestMethod = method
        JellyfinLibraryClient.authorize(conn, token)
        conn.setRequestProperty("Accept", "application/json")
        try {
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            if (code >= 400) {
                val q = path.indexOf('?')
                throw Exception("Jellyfin HTTP $code ($method ${if (q < 0) path else path.substring(0, q)})")
            }
            return conn.inputStream?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
        } finally {
            conn.disconnect()
        }
    }

    /** The first Jellyfin administrator (the Stremio addon marks titles for this user too). */
    @JvmStatic
    @Throws(Exception::class)
    fun userId(c: Context): String {
        val users = JSONArray(jf(c, "GET", "/Users", null))
        var first: String? = null
        for (i in 0 until users.length()) {
            val u = users.getJSONObject(i)
            if (first == null) first = u.optString("Id")
            val pol = u.optJSONObject("Policy")
            if (pol != null && pol.optBoolean("IsAdministrator")) return u.optString("Id")
        }
        if (first.isNullOrEmpty()) throw Exception("No Jellyfin user")
        return first
    }

    /** Jellyfin's own "counts as watched after" share (percent), or -1. Blocking. */
    @JvmStatic
    fun getJellyfinWatchedPct(c: Context): Int = try {
        JSONObject(jf(c, "GET", "/System/Configuration", null)).optInt("MaxResumePct", -1)
    } catch (t: Throwable) {
        -1
    }

    @JvmStatic
    fun setJellyfinWatchedPct(c: Context, pct: Int): String? = try {
        val cfg = JSONObject(jf(c, "GET", "/System/Configuration", null))
        cfg.put("MaxResumePct", pct)
        jf(c, "POST", "/System/Configuration", cfg.toString())
        null
    } catch (t: Throwable) {
        t.message.toString()
    }

    /** [max] > 0: stop after that many (the query sorts the newest first). */
    @Throws(Exception::class)
    private fun items(c: Context, uid: String, query: String, max: Int = 0): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var start = 0
        val page = if (max > 0) minOf(500, max) else 500
        while (true) {
            val res = JSONObject(
                jf(
                    c, "GET",
                    "/Users/$uid/Items?Recursive=true&EnableImages=false&EnableUserData=true&Fields=ProviderIds" +
                        "&StartIndex=$start&Limit=$page$query",
                    null
                )
            )
            val a = res.optJSONArray("Items")
            if (a == null || a.length() == 0) break
            for (i in 0 until a.length()) out.add(a.getJSONObject(i))
            start += a.length()
            if (a.length() < page || (max > 0 && out.size >= max)) break
        }
        return out
    }

    // ------------------------------------------------------------------ runs

    /** Called every minute by the app. Does nothing when Trakt is not connected or Jellyfin is not running. */
    @JvmStatic
    fun tick(c: Context) {
        try {
            if (!TraktApi.isConnected(c) || (!isPushEnabled(c) && !isPullEnabled(c))) return
            if (!JellyfinLibraryClient.isReachable()) return
            run(c, false)
        } catch (t: Throwable) {
            Log.w(TAG, "tick: " + t.message)
        }
    }

    /** Sync now (both directions, pull forced). Returns the result line. Blocking. */
    @JvmStatic
    fun syncNow(c: Context): String {
        if (!TraktApi.isConnected(c)) return "Trakt is not connected."
        return run(c, true)
    }

    private fun run(c: Context, force: Boolean): String {
        synchronized(LOCK) {
            try {
                val uid = userId(c)
                var known: MutableSet<String> = loadKnown(c)
                var marked = 0
                var sent = 0
                val pullDue = force || known.isEmpty() ||
                    System.currentTimeMillis() - prefs(c).getLong("pull_checked", 0) > PULL_EVERY_MS
                if (pullDue) {
                    val acts = TraktApi.get(c, "/sync/last_activities")
                    val a = JSONObject(acts)
                    val am = a.optJSONObject("movies")
                    val ae = a.optJSONObject("episodes")
                    var stamp = (am?.optString("watched_at") ?: "") + "|" + (ae?.optString("watched_at") ?: "")
                    if (stamp == "|") stamp = a.optString("all", acts)
                    val changed = force || known.isEmpty() || stamp != prefs(c).getString("pull_stamp", "")
                    if (changed) {
                        val fresh = HashSet<String>()
                        val movies = JSONArray(TraktApi.get(c, "/sync/watched/movies"))
                        val shows = JSONArray(TraktApi.get(c, "/sync/watched/shows"))
                        fresh.addAll(watchedMovieKeys(movies))
                        fresh.addAll(watchedEpisodeKeys(shows))
                        known = fresh
                        if (isPullEnabled(c)) marked = pull(c, uid, known)
                        saveKnown(c, known)
                        prefs(c).edit().putString("pull_stamp", stamp).apply()
                    }
                    prefs(c).edit().putLong("pull_checked", System.currentTimeMillis()).apply()
                }
                val seen = intArrayOf(0)
                if (isPushEnabled(c)) sent = push(c, uid, known, force, seen)
                val r = "OK · ${seen[0]} played in Jellyfin · $sent sent to Trakt · $marked marked in Jellyfin"
                if (force || sent > 0 || marked > 0 || !lastResult(c).startsWith("OK")) result(c, r)
                else prefs(c).edit().putLong("sync_at", System.currentTimeMillis()).apply()
                return r
            } catch (t: Throwable) {
                val r = "Failed: " + t.message
                result(c, r)
                return r
            }
        }
    }

    /** Marks in Jellyfin what Trakt knows as watched. Returns how many were marked. */
    @Throws(Exception::class)
    private fun pull(c: Context, uid: String, known: Set<String>): Int {
        var marked = 0
        for (m in items(c, uid, "&IncludeItemTypes=Movie&IsPlayed=false")) {
            for (k in movieKeys(m.optJSONObject("ProviderIds"))) {
                if (known.contains(k)) {
                    jf(c, "POST", "/Users/$uid/PlayedItems/" + m.optString("Id"), "")
                    marked++
                    break
                }
            }
        }
        // shows: only those Trakt has watched episodes of
        val watchedShows = HashSet<String>()
        for (k in known) {
            if (k.startsWith("e:")) {
                val p = k.split(":")
                if (p.size >= 5) watchedShows.add(p[1] + ":" + p[2])
            }
        }
        if (watchedShows.isEmpty()) return marked
        for (s in items(c, uid, "&IncludeItemTypes=Series")) {
            val keys = showKeys(s.optJSONObject("ProviderIds"))
            if (keys.none { watchedShows.contains(it) }) continue
            val eps = JSONObject(jf(c, "GET", "/Shows/" + s.optString("Id") + "/Episodes?userId=$uid&Fields=ProviderIds", null))
            val arr = eps.optJSONArray("Items") ?: continue
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                val ud = e.optJSONObject("UserData")
                if (ud != null && ud.optBoolean("Played")) continue
                val sn = e.optInt("ParentIndexNumber", -1)
                val en = e.optInt("IndexNumber", -1)
                if (sn < 0 || en < 0) continue
                if (keys.any { known.contains(episodeKey(it, sn, en)) }) {
                    jf(c, "POST", "/Users/$uid/PlayedItems/" + e.optString("Id"), "")
                    marked++
                }
            }
        }
        return marked
    }

    /** Sends to Trakt what Jellyfin marked as played and Trakt does not have yet. Returns how many were sent. */
    @Throws(Exception::class)
    private fun push(c: Context, uid: String, known: MutableSet<String>, fullRequested: Boolean, seen: IntArray): Int {
        // Newest plays first. A full pass (first run, SYNC NOW, once an hour) reads every played title; otherwise the
        // last 150 are enough: what Trakt already has is skipped by the local copy of its watched list.
        val full = fullRequested || !prefs(c).getBoolean("push_full_done", false) ||
            System.currentTimeMillis() - prefs(c).getLong("push_full_at", 0) > 3600_000L
        val q = "&IncludeItemTypes=Movie,Episode&IsPlayed=true&SortBy=DatePlayed&SortOrder=Descending"
        val played = items(c, uid, q, if (full) 0 else 150)
        seen[0] = played.size
        val movies = JSONArray()
        val shows = LinkedHashMap<String, JSONObject>()
        val seriesKeys = HashMap<String, List<String>>()
        val newKeys = ArrayList<String>()
        var count = 0
        for (it in played) {
            val ud = it.optJSONObject("UserData")
            val whenPlayed = traktDate(ud?.optString("LastPlayedDate", null))
            if ("Movie" == it.optString("Type")) {
                val keys = movieKeys(it.optJSONObject("ProviderIds"))
                if (keys.isEmpty() || keys.any { k -> known.contains(k) }) continue
                val ids = JSONObject()
                val p = it.optJSONObject("ProviderIds")
                val imdb = str(p, "Imdb", "imdb")
                val tmdb = str(p, "Tmdb", "tmdb")
                if (imdb.startsWith("tt")) ids.put("imdb", imdb)
                if (tmdb.isNotEmpty()) ids.put("tmdb", tmdb.toLong())
                movies.put(JSONObject().put("watched_at", whenPlayed).put("ids", ids))
                newKeys.addAll(keys)
                count++
            } else {
                val seriesId = it.optString("SeriesId", "")
                val sn = it.optInt("ParentIndexNumber", -1)
                val en = it.optInt("IndexNumber", -1)
                if (seriesId.isEmpty() || sn < 0 || en < 0) continue
                var sk = seriesKeys[seriesId]
                if (sk == null) {
                    val series = JSONObject(jf(c, "GET", "/Users/$uid/Items/$seriesId", null))
                    val sids = series.optJSONObject("ProviderIds")
                    sk = showKeys(sids)
                    seriesKeys[seriesId] = sk
                    if (sk.isNotEmpty()) {
                        val ids = JSONObject()
                        val imdb = str(sids, "Imdb", "imdb")
                        val tvdb = str(sids, "Tvdb", "tvdb")
                        val tmdb = str(sids, "Tmdb", "tmdb")
                        if (imdb.startsWith("tt")) ids.put("imdb", imdb)
                        if (tvdb.isNotEmpty()) ids.put("tvdb", tvdb.toLong())
                        if (tmdb.isNotEmpty()) ids.put("tmdb", tmdb.toLong())
                        shows[seriesId] = JSONObject().put("ids", ids).put("seasons", JSONArray())
                    }
                }
                if (sk.isEmpty()) continue
                if (sk.any { k -> known.contains(episodeKey(k, sn, en)) }) continue
                val show = shows[seriesId]!!
                val seasons = show.getJSONArray("seasons")
                var season: JSONObject? = null
                for (i in 0 until seasons.length()) if (seasons.getJSONObject(i).optInt("number") == sn) season = seasons.getJSONObject(i)
                if (season == null) {
                    season = JSONObject().put("number", sn).put("episodes", JSONArray())
                    seasons.put(season)
                }
                season!!.getJSONArray("episodes").put(JSONObject().put("number", en).put("watched_at", whenPlayed))
                for (k in sk) newKeys.add(episodeKey(k, sn, en))
                count++
            }
        }
        if (count > 0) {
            val showArr = JSONArray()
            for (s in shows.values) if (s.getJSONArray("seasons").length() > 0) showArr.put(s)
            val body = JSONObject().put("movies", movies).put("shows", showArr)
            val res = JSONObject(TraktApi.post(c, "/sync/history", body.toString()))
            val added = res.optJSONObject("added")
            if (added != null) count = added.optInt("movies") + added.optInt("episodes")
            known.addAll(newKeys)
            saveKnown(c, known)
        }
        if (full) prefs(c).edit().putBoolean("push_full_done", true).putLong("push_full_at", System.currentTimeMillis()).apply()
        return count
    }

    /** Trakt ids of a Jellyfin ProviderIds object (tvdb only for shows). */
    @JvmStatic
    @Throws(Exception::class)
    fun traktIds(p: JSONObject?, show: Boolean): JSONObject {
        val ids = JSONObject()
        if (p == null) return ids
        val imdb = str(p, "Imdb", "imdb")
        val tmdb = str(p, "Tmdb", "tmdb")
        val tvdb = str(p, "Tvdb", "tvdb")
        if (imdb.startsWith("tt")) ids.put("imdb", imdb)
        tmdb.toLongOrNull()?.takeIf { tmdb != "0" }?.let { ids.put("tmdb", it) }
        if (show) tvdb.toLongOrNull()?.takeIf { tvdb != "0" }?.let { ids.put("tvdb", it) }
        return ids
    }

    /** Adds keys to the local copy of Trakt's watched list (a scrobble Trakt counted as a watch). */
    @JvmStatic
    fun addKnown(c: Context, keys: List<String>?) {
        if (keys.isNullOrEmpty()) return
        synchronized(LOCK) {
            val k = loadKnown(c)
            if (k.addAll(keys)) saveKnown(c, k)
        }
    }
}
