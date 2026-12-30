package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.medram.aurelserver.ui.F
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Built-in replacement for the Tasker/Termux "missing-fix.sh" job: asks Sonarr to search for every
 * monitored episode that is missing, on a fixed interval, and offers a small client for the Sonarr tab.
 */
object SonarrMissingSearch {

    private const val TAG = "SonarrMissingSearch"
    private val BASE get() = "http://127.0.0.1:${Ports.sonarr}/api/v3"

    class MissingEpisode {
        @JvmField var seriesTitle = ""
        @JvmField var season = 0
        @JvmField var episode = 0
        @JvmField var title = ""
        @JvmField var airDate = ""
        @JvmField var episodeId = 0
        @JvmField var seriesId = 0
        @JvmField var aired = 0L
    }

    class Page {
        @JvmField val items: MutableList<MissingEpisode> = ArrayList()
        @JvmField var totalRecords = 0
    }

    private fun apiKey(ctx: Context): String? = MediaServiceManager.getInstance(ctx)?.getServiceApiKey("sonarr")

    @Throws(Exception::class)
    private fun request(method: String, path: String, body: String?, key: String, timeoutMs: Int): String {
        val conn = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = method
            conn.setRequestProperty("X-Api-Key", key)
            if (body != null) {
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code >= 400) throw Exception("Sonarr returned HTTP $code")
            return text
        } finally {
            conn.disconnect()
        }
    }

    /** Fetches one page of monitored missing episodes (newest air date first). */
    @JvmStatic
    @Throws(Exception::class)
    fun fetchMissing(ctx: Context, page: Int, pageSize: Int, series: Boolean = true): Page {
        val key = apiKey(ctx)
        if (key.isNullOrEmpty()) throw Exception("Start the series service once first.")
        val resp = request(
            "GET",
            "/wanted/missing?page=$page&pageSize=$pageSize&monitored=true&includeSeries=$series&sortKey=airDateUtc&sortDirection=descending",
            null, key, 15000,
        )
        val o = JSONObject(resp)
        val p = Page()
        p.totalRecords = o.optInt("totalRecords", 0)
        val recs = o.optJSONArray("records")
        if (recs != null) {
            for (i in 0 until recs.length()) {
                val r = recs.getJSONObject(i)
                val e = MissingEpisode()
                e.seriesTitle = r.optJSONObject("series")?.optString("title", "") ?: ""
                e.season = r.optInt("seasonNumber")
                e.episode = r.optInt("episodeNumber")
                e.title = r.optString("title", "")
                e.airDate = r.optString("airDate", "")
                e.episodeId = r.optInt("id")
                e.seriesId = r.optInt("seriesId")
                e.aired = F.parseIso(r.optString("airDateUtc", ""))
                p.items.add(e)
            }
        }
        return p
    }

    /** Searches for one episode only. */
    @JvmStatic
    fun searchEpisode(ctx: Context, episodeId: Int): Boolean = try {
        val key = apiKey(ctx)
        if (key.isNullOrEmpty()) false
        else {
            request("POST", "/command", "{\"name\":\"EpisodeSearch\",\"episodeIds\":[$episodeId]}", key, 15000)
            true
        }
    } catch (t: Throwable) {
        Log.w(TAG, "EpisodeSearch failed: ${t.message}")
        false
    }

    /**
     * The search for [missing], as commands: Sonarr's own for all of them, or season by season when some of them aired in
     * the last hours ([fresh]). Those are left out: their 720p release waits for the 1080p one ([Wait1080]), and a search
     * started by a command would take it at once.
     */
    internal fun searches(missing: List<MissingEpisode>, fresh: List<MissingEpisode>): List<JSONObject> {
        if (fresh.isEmpty()) return listOf(JSONObject().put("name", "MissingEpisodeSearch").put("monitored", true))
        val airing = fresh.map { it.seriesId to it.season }.toSet()
        val (seasons, others) = (missing - fresh.toSet()).groupBy { it.seriesId to it.season }.entries.partition { it.value.size > 1 && it.key !in airing }
        val single = others.flatMap { it.value }.map { it.episodeId }
        return seasons.map { (s, _) -> JSONObject().put("name", "SeasonSearch").put("seriesId", s.first).put("seasonNumber", s.second) } +
            if (single.isEmpty()) emptyList() else listOf(JSONObject().put("name", "EpisodeSearch").put("episodeIds", JSONArray(single)))
    }

    /**
     * Runs one pass: counts the monitored missing episodes and, unless [dryRun], has Sonarr search
     * for them ([searches]). Returns a one-line summary.
     */
    @JvmStatic
    @Synchronized
    fun run(ctx: Context, dryRun: Boolean): String {
        val app = ctx.applicationContext
        try {
            val mgr = MediaServiceManager.getInstance(app)
            if (mgr == null || !mgr.isServiceRunning("sonarr")) return "Skipped: Sonarr is not running."
            val key = mgr.getServiceApiKey("sonarr")
            if (key.isNullOrEmpty()) return "Skipped: the series service has not been started yet."

            val page = fetchMissing(app, 1, 1000, series = false)
            val now = System.currentTimeMillis()
            val fresh = if (DownloadQuality.ownProfile(app, "sonarr") > 0) page.items.filter { Wait1080.fresh(now - it.aired) } else emptyList()
            val missing = page.totalRecords - fresh.size
            if (missing == 0) {
                val s = "No monitored missing episodes."
                if (!dryRun) AutomationPrefs.recordSonarrMissingRun(app, s)
                return s
            }
            if (dryRun) return String.format(Locale.US, "%d monitored missing episode(s) would be searched.", missing)
            for (search in searches(page.items, fresh)) request("POST", "/command", search.toString(), key, 20000)
            val s = String.format(Locale.US, "Search queued for %d monitored missing episode(s).", missing)
            AutomationPrefs.recordSonarrMissingRun(app, s)
            mgr.getService("sonarr")?.appendLog("[Auto-search] $s")
            return s
        } catch (t: Throwable) {
            val s = "Failed: ${t.message}"
            if (!dryRun) AutomationPrefs.recordSonarrMissingRun(app, s)
            Log.w(TAG, s)
            return s
        }
    }
}
