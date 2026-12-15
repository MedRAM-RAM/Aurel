package com.medram.aurelserver.services

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Films and series watched in other players on this phone (Stremio / Nuvio with their own addons, any video app):
 * the app reads the media session each player publishes (the way Trakt scrobbler apps do), finds the title on Trakt
 * and lets [TraktScrobble] send it live. Needs the notification access that Android asks for media sessions.
 */
object ExternalPlayback {
    class Title(val name: String, val year: Int, val season: Int, val episode: Int) {
        val isEpisode: Boolean get() = season >= 0 && episode >= 0
    }

    class Snap(val pkg: String, val title: String, val subtitle: String, val positionMs: Long, val durationMs: Long, val paused: Boolean)

    class Resolved(val body: JSONObject, val keys: List<String>, val label: String)

    private const val MIN_VIDEO_MS = 8 * 60_000L

    private val SE = Regex("""(?i)(?<![A-Za-z0-9])S(\d{1,2})\s*[:.\-_ ]?\s*E(\d{1,3})(?![0-9])""")
    private val X = Regex("""(?i)(?<![0-9])(\d{1,2})x(\d{1,3})(?![0-9])""")
    private val LONG = Regex("""(?i)season\s*(\d{1,2})\D{1,8}episode\s*(\d{1,3})""")
    private val YEAR = Regex("""[(\[]((?:19|20)\d{2})[)\]]""")
    private const val SEPARATORS = " -–—:|·.,_"

    @JvmStatic fun isEnabled(c: Context): Boolean = TraktApi.prefs(c).getBoolean("external", true)

    @JvmStatic fun setEnabled(c: Context, on: Boolean) = TraktApi.prefs(c).edit().putBoolean("external", on).apply()

    /** True when the user allowed Aurel Server in Android's notification access list. */
    @JvmStatic fun hasAccess(c: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(c).contains(c.packageName)

    private fun clean(s: String): String {
        var t = YEAR.replace(s, " ").trim()
        if (!t.contains(' ')) t = t.replace('.', ' ').replace('_', ' ')
        return t.trim { it in SEPARATORS || it.isWhitespace() }
    }

    private fun year(s: String): Int = YEAR.find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** "Show Name S02E05", "Show - 2x05", a subtitle "Season 2 Episode 5" or a plain movie title. Null when empty. */
    @JvmStatic
    fun parse(title: String, subtitle: String = ""): Title? {
        val t = title.trim()
        val s = subtitle.trim()
        for (src in listOf(t, s)) {
            val m = SE.find(src) ?: X.find(src) ?: LONG.find(src) ?: continue
            val season = m.groupValues[1].toInt()
            val episode = m.groupValues[2].toInt()
            var name = if (src === t) clean(t.substring(0, m.range.first)) else clean(t)
            if (name.isEmpty()) name = clean(s.substringBefore(m.value))
            if (name.isEmpty()) return null
            return Title(name, year(t).takeIf { it > 0 } ?: year(s), season, episode)
        }
        val name = clean(t)
        return if (name.isEmpty()) null else Title(name, year(t), -1, -1)
    }

    @JvmStatic
    fun normalize(s: String): String = buildString { for (ch in s.lowercase()) if (Character.isLetterOrDigit(ch)) append(ch) }

    /** Sessions that look like a film or an episode: playing or paused, long enough, not music. */
    fun snapshots(c: Context): List<Snap> {
        val mgr = c.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return emptyList()
        val out = ArrayList<Snap>()
        val sessions = try {
            mgr.getActiveSessions(ComponentName(c, AurelMediaListener::class.java))
        } catch (_: SecurityException) {
            return emptyList()
        }
        for (mc in sessions) {
            if (mc.packageName == c.packageName) continue
            val st = mc.playbackState ?: continue
            val playing = st.state == PlaybackState.STATE_PLAYING
            if (!playing && st.state != PlaybackState.STATE_PAUSED) continue
            val md = mc.metadata ?: continue
            val dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
            if (dur < MIN_VIDEO_MS) continue
            if (!md.getString(MediaMetadata.METADATA_KEY_ALBUM).isNullOrEmpty()) continue
            val title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: continue
            val sub = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
            var pos = st.position
            if (playing) pos += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
            out.add(Snap(mc.packageName, title, sub, pos.coerceIn(0, dur), dur, !playing))
        }
        return out
    }

    private val cache = HashMap<String, Pair<Long, Resolved?>>()

    /** The Trakt movie or episode for a title, or null when Trakt has no clear match. Cached. */
    fun resolve(c: Context, t: Title): Resolved? {
        val key = "${normalize(t.name)}|${t.year}|${t.season}|${t.episode}"
        val now = System.currentTimeMillis()
        cache[key]?.let { if (now < it.first) return it.second }
        if (cache.size > 200) cache.clear()
        return try {
            val r = search(c, t)
            cache[key] = Pair(now + 30 * 60_000L, r)
            r
        } catch (_: Throwable) {
            cache[key] = Pair(now + 2 * 60_000L, null)
            null
        }
    }

    @Throws(Exception::class)
    private fun search(c: Context, t: Title): Resolved? {
        val kind = if (t.isEpisode) "show" else "movie"
        val years = if (!t.isEpisode && t.year > 0) "&years=${t.year}" else ""
        val arr = JSONArray(TraktApi.get(c, "/search/$kind?query=${URLEncoder.encode(t.name, "UTF-8")}&limit=5$years"))
        val want = normalize(t.name)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)?.optJSONObject(kind) ?: continue
            if (normalize(o.optString("title")) != want) continue
            val ids = o.optJSONObject("ids") ?: continue
            val yr = o.optInt("year")
            if (!t.isEpisode && t.year > 0 && yr > 0 && Math.abs(yr - t.year) > 1) continue
            if (t.isEpisode) {
                val keys = TraktSync.showKeys(ids).map { TraktSync.episodeKey(it, t.season, t.episode) }
                val body = JSONObject().put("show", JSONObject().put("ids", ids))
                    .put("episode", JSONObject().put("season", t.season).put("number", t.episode))
                return Resolved(body, keys, o.optString("title") + String.format(java.util.Locale.US, " S%02dE%02d", t.season, t.episode))
            }
            val label = o.optString("title") + if (yr > 0) " ($yr)" else ""
            return Resolved(JSONObject().put("movie", JSONObject().put("ids", ids)), TraktSync.movieKeys(ids), label)
        }
        return null
    }
}
