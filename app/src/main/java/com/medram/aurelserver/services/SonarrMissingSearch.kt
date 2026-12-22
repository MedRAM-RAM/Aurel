package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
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
    private const val BASE = "http://127.0.0.1:8989/api/v3"

    class MissingEpisode {
        @JvmField var seriesTitle = ""
        @JvmField var season = 0
        @JvmField var episode = 0
        @JvmField var title = ""
        @JvmField var airDate = ""
        @JvmField var episodeId = 0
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
    fun fetchMissing(ctx: Context, page: Int, pageSize: Int): Page {
        val key = apiKey(ctx)
        if (key.isNullOrEmpty()) throw Exception("Start the series service once first.")
        val resp = request(
            "GET",
            "/wanted/missing?page=$page&pageSize=$pageSize&monitored=true&includeSeries=true&sortKey=airDateUtc&sortDirection=descending",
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
     * Runs one pass: counts the monitored missing episodes and, unless [dryRun], queues a
     * Sonarr "MissingEpisodeSearch" for all of them. Returns a one-line summary.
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

            val missing = fetchMissing(app, 1, 1).totalRecords
            if (missing == 0) {
                val s = "No monitored missing episodes."
                if (!dryRun) AutomationPrefs.recordSonarrMissingRun(app, s)
                return s
            }
            if (dryRun) return String.format(Locale.US, "%d monitored missing episode(s) would be searched.", missing)
            request("POST", "/command", "{\"name\":\"MissingEpisodeSearch\",\"monitored\":true}", key, 20000)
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
