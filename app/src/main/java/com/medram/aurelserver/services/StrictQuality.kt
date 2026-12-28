package com.medram.aurelserver.services

import android.content.Context
import com.medram.aurelserver.discover.DiscoverQuality
import org.json.JSONArray
import org.json.JSONObject

/**
 * "1080p only" means 1080p only: titles that were added before the app's own profile existed sit on other profiles
 * (Radarr's HD-720p/1080p, our old Saver 720p...) and keep taking 720p. While the app's own profile is the active one and
 * the switch "Apply to titles already in the library" is on (it is by default), every title is moved onto it, and a
 * download in the queue whose quality the profile does not allow is removed and searched again. Files already on disk are
 * not touched here: the profile's cutoff and "Allow quality upgrades" decide whether a better one replaces them.
 */
internal object StrictQuality {
    const val KEY = "existing_titles"

    fun enabled(ctx: Context): Boolean = ctx.getSharedPreferences("download_quality", Context.MODE_PRIVATE).getBoolean(KEY, true)

    /** The ids of the qualities [profile] allows, groups opened. */
    fun allowedIds(profile: JSONObject): Set<Int> {
        val out = HashSet<Int>()
        for (item in profile.optJSONArray("items").rows()) {
            if (!item.optBoolean("allowed", false)) continue
            val q = item.optJSONObject("quality")
            if (q != null) out.add(q.optInt("id"))
            for (sub in item.optJSONArray("items").rows()) sub.optJSONObject("quality")?.let { out.add(it.optInt("id")) }
        }
        return out
    }

    /** A queue record that is still downloading a quality the profile does not allow. */
    fun refused(record: JSONObject, allowed: Set<Int>): Boolean {
        if (record.optString("status").equals("completed", true)) return false
        val id = record.optJSONObject("quality")?.optJSONObject("quality")?.optInt("id", 0) ?: 0
        return id > 0 && id !in allowed
    }

    /** Blocking; the service must run. */
    fun pass(ctx: Context, service: String) {
        if (!enabled(ctx)) return
        val id = DownloadQuality.ownProfile(ctx, service)
        if (id <= 0 || id != DiscoverQuality.selected(ctx, service)) return
        val radarr = service == "radarr"
        val arr: Rest = if (radarr) RadarrApi.get(ctx) else SonarrApi.get(ctx)
        val path = if (radarr) "/movie" else "/series"
        val key = if (radarr) "movieIds" else "seriesIds"

        val other = arr.list(path).filter { it.optInt("qualityProfileId") != id }.map { it.getInt("id") }
        if (other.isNotEmpty()) arr.call("PUT", "$path/editor", JSONObject().put(key, JSONArray(other)).put("qualityProfileId", id).toString())

        val allowed = allowedIds(JSONObject(arr.call("GET", "/qualityprofile/$id", null)))
        if (allowed.isEmpty()) return
        val title = if (radarr) "movie" else "series"
        val item = if (radarr) "movieId" else "episodeId"
        val queue = JSONObject(arr.call("GET", "/queue?page=1&pageSize=200&include" + (if (radarr) "Movie" else "Series") + "=true", null))
        val bad = queue.optJSONArray("records").rows().filter { r ->
            refused(r, allowed) && r.optJSONObject(title)?.optInt("qualityProfileId") == id
        }
        if (bad.isEmpty()) return
        for (r in bad) arr.call("DELETE", "/queue/${r.getInt("id")}?removeFromClient=true&blocklist=false&skipRedownload=true", null)
        val ids = bad.map { it.optInt(item) }.filter { it > 0 }.distinct()
        if (ids.isEmpty()) return
        val search = if (radarr) JSONObject().put("name", "MoviesSearch").put("movieIds", JSONArray(ids))
        else JSONObject().put("name", "EpisodeSearch").put("episodeIds", JSONArray(ids))
        arr.call("POST", "/command", search.toString())
    }
}
