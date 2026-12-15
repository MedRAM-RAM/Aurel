package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Live Trakt scrobble: every 15 s the app looks at what is playing and tells Trakt (start, pause, stop with the real
 * progress), so Trakt shows "watching now" and keeps the progress of an unfinished title.
 *  - Played in Jellyfin itself: Jellyfin's sessions of the Trakt user (the first administrator).
 *  - Played in Stremio / Nuvio through the Aurel addon: the addon saves the position in Jellyfin every 30 s, so a
 *    title whose position was saved in the last 75 s is playing.
 *  - Played in any other video player on this phone (Stremio / Nuvio with other addons): its media session, see
 *    [ExternalPlayback]. A title already scrobbled from Jellyfin is not sent twice.
 * A stop at 80 % or more is a watch for Trakt: it goes into the local copy of Trakt's watched list so the history sync
 * does not send it a second time.
 */
object TraktScrobble {
    private const val TAG = "TraktScrobble"
    private const val EVERY_S = 15L
    private const val ADDON_ACTIVE_MS = 75_000L
    private const val RESTART_MS = 5 * 60_000L

    private class Play(val id: String) {
        var title = ""
        var source = ""
        lateinit var body: JSONObject
        var keys: MutableList<String> = ArrayList()
        var progress = 0.0
        var paused = false
        var sentAt = 0L
    }

    private var ex: ScheduledExecutorService? = null
    private val playing = HashMap<String, Play>()
    private val endedInJellyfin = HashMap<String, Long>()
    private val templates = HashMap<String, Play>()
    private var uid: String? = null
    private var uidAt = 0L

    @JvmStatic fun isEnabled(c: Context): Boolean = TraktApi.prefs(c).getBoolean("scrobble", true)

    @JvmStatic fun setEnabled(c: Context, on: Boolean) = TraktApi.prefs(c).edit().putBoolean("scrobble", on).apply()

    /** What is being scrobbled now, or what was last, for the settings page. */
    @JvmStatic fun status(c: Context): String = TraktApi.prefs(c).getString("scrobble_status", "") ?: ""

    private fun setStatus(c: Context, s: String) = TraktApi.prefs(c).edit().putString("scrobble_status", s).apply()

    @JvmStatic
    @Synchronized
    fun start(c: Context) {
        if (ex != null) return
        val app = c.applicationContext ?: c
        val e = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "trakt-scrobble").also { it.isDaemon = true } }
        ex = e
        e.scheduleWithFixedDelay({
            try {
                tick(app)
            } catch (t: Throwable) {
                Log.w(TAG, "tick: ${t.message}")
            }
        }, 20, EVERY_S, TimeUnit.SECONDS)
    }

    /** Percent of [pos] in [runtime] (ticks), 0..100. */
    @JvmStatic
    fun percent(pos: Long, runtime: Long): Double {
        if (runtime <= 0 || pos <= 0) return 0.0
        return maxOf(0.0, minOf(100.0, Math.round(pos * 10000.0 / runtime) / 100.0))
    }

    @JvmStatic
    fun parseDate(s: String?): Long {
        if (s == null || s.length < 19) return 0
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            f.timeZone = TimeZone.getTimeZone("UTC")
            f.parse(s.substring(0, 19))!!.time
        } catch (_: Throwable) {
            0
        }
    }

    @Throws(Exception::class)
    private fun tick(c: Context) {
        if (!isEnabled(c) || !TraktApi.isConnected(c)) {
            playing.clear()
            return
        }
        val now = System.currentTimeMillis()
        val cur = HashMap<String, Play>()
        var jellyfinOk = false
        if (JellyfinLibraryClient.isReachable()) {
            try {
                collectJellyfin(c, now, cur)
                jellyfinOk = true
            } catch (t: Throwable) {
                Log.w(TAG, "jellyfin: ${t.message}")
            }
        }
        // Jellyfin could not be asked: keep what was playing there, the way a skipped tick always did
        if (!jellyfinOk) for (old in playing.values) if (old.source != "external") cur[old.id] = old
        if (ExternalPlayback.isEnabled(c)) collectExternal(c, cur)

        for (p in cur.values) {
            val old = playing[p.id]
            p.sentAt = old?.sentAt ?: 0
            val changed = old == null || old.paused != p.paused
            if (changed || (!p.paused && now - p.sentAt > RESTART_MS)) {
                if (send(c, if (p.paused) "pause" else "start", p)) p.sentAt = now
            }
        }
        for (old in playing.values) {
            if (cur.containsKey(old.id)) continue
            if (old.source == "jellyfin") endedInJellyfin[old.id] = now
            send(c, "stop", old)
            if (old.progress >= 80) TraktSync.addKnown(c, old.keys)
        }
        playing.clear()
        playing.putAll(cur)
    }

    /** Plays in Jellyfin itself and plays of the Stremio / Nuvio addon, into [cur]. */
    @Throws(Exception::class)
    private fun collectJellyfin(c: Context, now: Long, cur: HashMap<String, Play>) {
        if (uid == null || now - uidAt > 10 * 60_000L) {
            uid = TraktSync.userId(c)
            uidAt = now
        }
        val userId = uid!!

        val sessions = JSONArray(TraktSync.jf(c, "GET", "/Sessions?ActiveWithinSeconds=120", null))
        for (i in 0 until sessions.length()) {
            val s = sessions.optJSONObject(i) ?: continue
            if (!userId.equals(s.optString("UserId"), ignoreCase = true)) continue
            val npi = s.optJSONObject("NowPlayingItem") ?: continue
            val type = npi.optString("Type")
            if (type != "Movie" && type != "Episode") continue
            val p = build(c, npi.optString("Id")) ?: continue
            val ps = s.optJSONObject("PlayState")
            p.progress = percent(ps?.optLong("PositionTicks") ?: 0, npi.optLong("RunTimeTicks"))
            p.paused = ps != null && ps.optBoolean("IsPaused")
            p.source = "jellyfin"
            cur[p.id] = p
        }

        val recent = JSONObject(
            TraktSync.jf(
                c, "GET",
                "/Users/$userId/Items?Recursive=true&IncludeItemTypes=Movie,Episode" +
                    "&SortBy=DatePlayed&SortOrder=Descending&Limit=5&EnableUserData=true&EnableImages=false", null,
            ),
        )
        val items = recent.optJSONArray("Items")
        endedInJellyfin.values.removeAll { now - it > 5 * 60_000L }
        for (i in 0 until (items?.length() ?: 0)) {
            val item = items!!.optJSONObject(i) ?: continue
            val id = item.optString("Id")
            val ud = item.optJSONObject("UserData")
            if (ud == null || ud.optBoolean("Played") || cur.containsKey(id) || endedInJellyfin.containsKey(id)) continue
            if (now - parseDate(ud.optString("LastPlayedDate", null)) > ADDON_ACTIVE_MS) continue
            val pos = ud.optLong("PlaybackPositionTicks")
            if (pos <= 0) continue
            val p = build(c, id) ?: continue
            p.progress = percent(pos, item.optLong("RunTimeTicks"))
            p.source = "addon"
            cur[id] = p
        }
    }

    /** Plays in any other video player on this phone, read from its media session; titles already in [cur] are skipped. */
    private fun collectExternal(c: Context, cur: HashMap<String, Play>) {
        for (snap in ExternalPlayback.snapshots(c)) {
            val title = ExternalPlayback.parse(snap.title, snap.subtitle) ?: continue
            val r = ExternalPlayback.resolve(c, title) ?: continue
            if (cur.values.any { o -> o.keys.any { it in r.keys } }) continue
            val p = Play("ext:" + snap.pkg)
            p.title = r.label
            p.body = r.body
            p.keys = r.keys.toMutableList()
            p.progress = percent(snap.positionMs, snap.durationMs)
            p.paused = snap.paused
            p.source = "external"
            cur[p.id] = p
        }
    }

    private fun send(c: Context, action: String, p: Play): Boolean = try {
        val body = JSONObject(p.body.toString()).put("progress", p.progress)
        TraktApi.post(c, "/scrobble/$action", body.toString())
        val what = when (action) {
            "start" -> "Watching"
            "pause" -> "Paused"
            else -> "Stopped"
        }
        setStatus(c, "$what: ${p.title} · ${Math.round(p.progress)}% · ${when (p.source) { "addon" -> "Stremio / Nuvio"; "external" -> "Other player"; else -> "Jellyfin" }}")
        true
    } catch (t: Throwable) {
        val m = t.message.toString()
        if (m.contains("HTTP 409")) true // Trakt already has this scrobble
        else {
            Log.w(TAG, "$action: $m")
            setStatus(c, "Failed: $m")
            false
        }
    }

    /** What Trakt needs to know about a Jellyfin movie or episode, or null when it has no usable id. */
    @Throws(Exception::class)
    private fun build(c: Context, id: String): Play? {
        var t = templates[id]
        if (t == null) {
            val userId = uid
            val it = JSONObject(TraktSync.jf(c, "GET", "/Users/$userId/Items/$id", null))
            t = Play(id)
            if (it.optString("Type") == "Movie") {
                val p = it.optJSONObject("ProviderIds")
                val ids = TraktSync.traktIds(p, false)
                if (ids.length() == 0) return null
                t.body = JSONObject().put("movie", JSONObject().put("ids", ids))
                t.keys.addAll(TraktSync.movieKeys(p))
                val year = it.optInt("ProductionYear")
                t.title = it.optString("Name") + if (year > 0) " ($year)" else ""
            } else {
                val sn = it.optInt("ParentIndexNumber", -1)
                val en = it.optInt("IndexNumber", -1)
                val sid = it.optString("SeriesId", "")
                if (sn < 0 || en < 0 || sid.isEmpty()) return null
                val series = JSONObject(TraktSync.jf(c, "GET", "/Users/$userId/Items/$sid", null))
                val p = series.optJSONObject("ProviderIds")
                val ids = TraktSync.traktIds(p, true)
                if (ids.length() == 0) return null
                t.body = JSONObject().put("show", JSONObject().put("ids", ids))
                    .put("episode", JSONObject().put("season", sn).put("number", en))
                for (k in TraktSync.showKeys(p)) t.keys.add(TraktSync.episodeKey(k, sn, en))
                t.title = series.optString("Name") + String.format(Locale.US, " S%02dE%02d", sn, en)
            }
            if (templates.size > 200) templates.clear()
            templates[id] = t
        }
        val p = Play(t.id)
        p.title = t.title
        p.body = t.body
        p.keys = t.keys
        return p
    }
}
