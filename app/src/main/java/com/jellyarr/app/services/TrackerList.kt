package com.jellyarr.app.services

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Public trackers added to every public torrent, for both engines (Transmission's `default-trackers`, aria2's
 * `bt-tracker`). The list is a fresh "best" list from the ngosang/trackerslist project (refreshed once a day, only
 * trackers that answered its checks) merged with a built-in list, which is the fallback when the phone is offline.
 */
object TrackerList {
    private const val TAG = "TrackerList"
    private const val PREFS = "jellyarr_trackers"
    private const val KEY_REMOTE = "remote"
    private const val KEY_FETCHED = "fetched_at"
    private const val MAX_TRACKERS = 100
    private const val REFRESH_MS = 24L * 60 * 60 * 1000

    private val SOURCES = listOf(
        "https://raw.githubusercontent.com/ngosang/trackerslist/master/trackers_best.txt",
        "https://cdn.jsdelivr.net/gh/ngosang/trackerslist@master/trackers_best.txt",
    )

    val BUILT_IN: List<String> = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.tiny-vps.com:6969/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://open.tracker.cl:1337/announce",
        "udp://opentracker.io:6969/announce",
        "udp://tracker.bittor.pw:1337/announce",
        "udp://tracker.theoks.net:6969/announce",
        "udp://tracker-udp.gbitt.info:80/announce",
        "udp://p4p.arenabg.com:1337/announce",
        "udp://movies.zsw.ca:6969/announce",
        "udp://tracker.internetwarriors.net:1337/announce",
        "udp://tracker.pirateparty.gr:6969/announce",
        "udp://tracker.birkenwald.de:6969/announce",
        "udp://tracker.0x7c0.com:6969/announce",
        "udp://tracker.filemail.com:6969/announce",
        "udp://tracker.srv00.com:6969/announce",
        "udp://tracker.torrust-demo.com:6969/announce",
        "udp://wepzone.net:6969/announce",
        "udp://isk.richardsw.club:6969/announce",
        "udp://martin-gebhardt.eu:25/announce",
        "udp://evan.im:6969/announce",
        "udp://concen.org:6969/announce",
        "udp://run.publictracker.xyz:6969/announce",
        "udp://public.tracker.vraphim.com:6969/announce",
        "udp://tracker.dump.cl:6969/announce",
        "udp://tracker.fnix.net:6969/announce",
        "udp://tracker.skyts.net:6969/announce",
        "udp://tracker.qu.ax:6969/announce",
        "udp://t.overflow.biz:6969/announce",
        "udp://su-data.com:6969/announce",
        "udp://tracker.gmi.gd:6969/announce",
        "udp://bandito.byterunner.io:6969/announce",
        "udp://tracker.ololosh.space:6969/announce",
        "udp://tracker.darkness.services:6969/announce",
        "udp://open.free-tracker.ga:6969/announce",
        "udp://ns-1.x-fins.com:6969/announce",
        "udp://retracker.lanta-net.ru:2710/announce",
        "http://tracker.opentrackr.org:1337/announce",
        "http://tracker.files.fm:6969/announce",
        "http://open.acgnxtracker.com:80/announce",
        "http://tracker.bt4g.com:2095/announce",
        "https://tracker.tamersunion.org:443/announce",
        "https://tracker.lilithraws.org:443/announce",
        "https://tracker1.520.jp:443/announce",
    )

    /** Announce URLs in [text] (one per line, blank lines and anything else ignored), without repeats. */
    @JvmStatic
    fun parse(text: String): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("udp://") || line.startsWith("http://") || line.startsWith("https://")) {
                if (line.length < 400 && !line.contains(' ')) out.add(line)
            }
        }
        return out.toList()
    }

    /** Fresh list first, then the built-in one; no repeats, at most [MAX_TRACKERS]. */
    @JvmStatic
    fun merge(remote: List<String>, builtIn: List<String> = BUILT_IN): List<String> {
        val out = LinkedHashSet<String>()
        out.addAll(remote)
        out.addAll(builtIn)
        return out.take(MAX_TRACKERS)
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The trackers to use now (cached remote list + built-in). Never touches the network. */
    @JvmStatic
    fun current(ctx: Context): List<String> {
        val cached = prefs(ctx).getString(KEY_REMOTE, "") ?: ""
        return merge(parse(cached))
    }

    /** Downloads the fresh list when the cached one is older than a day (or [force]). Blocking; call off the main thread. */
    @JvmStatic
    @JvmOverloads
    fun refresh(ctx: Context, force: Boolean = false): Boolean {
        val p = prefs(ctx)
        if (!force && System.currentTimeMillis() - p.getLong(KEY_FETCHED, 0L) < REFRESH_MS) return false
        for (src in SOURCES) {
            try {
                val conn = URL(src).openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 8000
                    conn.readTimeout = 12000
                    if (conn.responseCode != 200) continue
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val list = parse(body)
                    if (list.size < 5) continue
                    p.edit().putString(KEY_REMOTE, list.joinToString("\n")).putLong(KEY_FETCHED, System.currentTimeMillis()).apply()
                    return true
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Tracker list from $src failed: ${t.message}")
            }
        }
        return false
    }

    /**
     * Adds the trackers to every public torrent in Transmission that is not finished yet. Private torrents are never
     * touched. Returns how many torrents got new trackers.
     */
    @JvmStatic
    fun applyToTransmission(ctx: Context): Int {
        val trackers = current(ctx)
        val reply = TransmissionRpc.call(
            ctx, "torrent-get",
            JSONObject().put("fields", JSONArray(listOf("id", "isPrivate", "percentDone", "trackerList"))),
            readBody = true, readTimeoutMs = 8000,
        )
        val torrents = reply.body?.let { JSONObject(it).optJSONObject("arguments")?.optJSONArray("torrents") } ?: return 0
        var changed = 0
        for (i in 0 until torrents.length()) {
            val t = torrents.optJSONObject(i) ?: continue
            if (t.optBoolean("isPrivate") || t.optDouble("percentDone", 1.0) >= 1.0) continue
            val have = t.optString("trackerList", "")
            val known = parse(have).toHashSet()
            val missing = trackers.filter { it !in known }
            if (missing.isEmpty()) continue
            val merged = (have.trimEnd() + "\n" + missing.joinToString("\n")).trim()
            val r = TransmissionRpc.call(ctx, "torrent-set", JSONObject().put("ids", JSONArray(listOf(t.optInt("id"))))
                .put("trackerList", merged))
            if (r.code == 200) changed++
        }
        return changed
    }

    /** Transmission's `default-trackers` value: one URL per line. */
    @JvmStatic
    fun forTransmissionSettings(ctx: Context): String = current(ctx).joinToString("\n")

    /** aria2's `bt-tracker` value: comma separated. */
    @JvmStatic
    fun forAria2(ctx: Context): String = current(ctx).joinToString(",")
}
