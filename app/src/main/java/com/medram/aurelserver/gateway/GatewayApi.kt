package com.medram.aurelserver.gateway

import android.content.Context
import com.medram.aurelserver.discover.DiscoverRepository
import com.medram.aurelserver.discover.LibState
import com.medram.aurelserver.discover.Title
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.services.SonarrApi
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

/**
 * The gateway's own calls for the watch page (`<link>/aurel/api/<name>`): who the link is, titles to request
 * (Cinemeta lists, as on the Discover screen), sending a request to Radarr / Sonarr, and the download queue.
 */
object GatewayApi {

    @Volatile private var repo: DiscoverRepository? = null
    @Volatile private var libraryReadAt = 0L

    private fun repo(ctx: Context): DiscoverRepository = repo ?: synchronized(this) {
        repo ?: DiscoverRepository(ctx.applicationContext).also { repo = it }
    }

    fun handle(ctx: Context, link: GatewayLinks.Link, method: String, name: String, query: String, body: String): Pair<Int, String> = try {
        val q = parseQuery(query)
        when {
            name == "info" -> 200 to JSONObject().put("userId", link.userId).put("userName", link.userName)
                .put("version", AurelGateway.VERSION).toString()
            name == "discover" && method == "GET" -> 200 to discover(ctx, q).toString()
            name == "request" && method == "POST" -> request(ctx, JSONObject(body))
            name == "downloads" && method == "GET" -> 200 to downloads(ctx).toString()
            else -> 404 to "{\"error\":\"unknown call\"}"
        }
    } catch (t: Throwable) {
        502 to JSONObject().put("error", t.message ?: t.javaClass.simpleName).toString()
    }

    fun parseQuery(query: String): Map<String, String> = query.split('&').filter { it.contains('=') }.associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    private fun discover(ctx: Context, q: Map<String, String>): JSONObject {
        val r = repo(ctx)
        val type = if (q["type"] == "series") "series" else "movie"
        val now = System.currentTimeMillis()
        if (now - libraryReadAt > 60_000) {
            r.refreshLibrary()
            libraryReadAt = now
        }
        val search = q["search"]?.trim().orEmpty()
        val skip = q["skip"]?.toIntOrNull() ?: 0
        val list = when {
            search.isNotEmpty() -> r.search(type, search)
            q["list"] == "latest" && type == "movie" -> r.latestReleases()
            else -> {
                val catalog = q["list"]?.takeIf { it in setOf("top", "imdbRating", "year") } ?: "top"
                val extra = q["genre"]?.takeIf { it.isNotBlank() }?.let { "genre=" + java.net.URLEncoder.encode(it, "UTF-8") }
                if (skip > 0) r.catalogPage(type, catalog, extra, skip)?.titles ?: emptyList() else r.catalog(type, catalog, extra)
            }
        }
        val arr = JSONArray()
        list.forEach { t ->
            arr.put(JSONObject().put("imdb", t.imdb).put("type", t.type).put("name", t.name).put("poster", t.poster ?: "")
                .put("background", t.background ?: "").put("year", t.year).put("rating", t.rating)
                .put("genres", JSONArray(t.genres)).put("description", t.description)
                .put("state", when (r.library[t.imdb]) { LibState.AVAILABLE -> "available"; LibState.WANTED -> "wanted"; else -> "none" }))
        }
        return JSONObject().put("items", arr)
    }

    private fun request(ctx: Context, b: JSONObject): Pair<Int, String> {
        val imdb = b.optString("imdb")
        if (!imdb.matches(Regex("tt\\d{4,10}"))) return 400 to "{\"error\":\"bad id\"}"
        val type = if (b.optString("type") == "series") "series" else "movie"
        val t = Title(imdb = imdb, type = type, name = b.optString("name"), poster = null, background = null,
            year = b.optString("year"), rating = "", genres = emptyList(), description = "")
        val id = repo(ctx).add(t)
        return 200 to JSONObject().put("ok", true).put("id", id).toString()
    }

    private fun downloads(ctx: Context): JSONObject {
        val arr = JSONArray()
        val errors = JSONArray()
        try {
            val recs = RadarrApi.get(ctx).queue(1, 100).optJSONArray("records") ?: JSONArray()
            for (i in 0 until recs.length()) {
                val r = recs.optJSONObject(i) ?: continue
                val m = r.optJSONObject("movie")
                arr.put(entry(r, m?.optString("title") ?: r.optString("title"), m?.optInt("year")?.takeIf { it > 0 }?.toString() ?: "", "movie", poster(m)))
            }
        } catch (t: Throwable) { errors.put("radarr") }
        try {
            val recs = SonarrApi.get(ctx).queue(1, 100).optJSONArray("records") ?: JSONArray()
            for (i in 0 until recs.length()) {
                val r = recs.optJSONObject(i) ?: continue
                val s = r.optJSONObject("series")
                val e = r.optJSONObject("episode")
                val sub = if (e != null) "S%02dE%02d %s".format(java.util.Locale.US, e.optInt("seasonNumber"), e.optInt("episodeNumber"), e.optString("title")) else ""
                arr.put(entry(r, s?.optString("title") ?: r.optString("title"), sub.trim(), "series", poster(s)))
            }
        } catch (t: Throwable) { errors.put("sonarr") }
        return JSONObject().put("items", arr).put("unavailable", errors)
    }

    private fun entry(r: JSONObject, title: String, sub: String, type: String, poster: String): JSONObject {
        val size = r.optDouble("size", 0.0)
        val left = r.optDouble("sizeleft", 0.0)
        val pct = if (size > 0) ((size - left) / size * 100).coerceIn(0.0, 100.0) else 0.0
        val warn = r.optString("trackedDownloadStatus") == "warning" || r.optString("trackedDownloadStatus") == "error"
        return JSONObject().put("title", title).put("sub", sub).put("type", type).put("poster", poster)
            .put("progress", Math.round(pct * 10) / 10.0).put("size", size).put("left", left)
            .put("status", r.optString("status")).put("state", r.optString("trackedDownloadState"))
            .put("timeleft", r.optString("timeleft")).put("warning", warn)
    }

    /** A remote poster URL from Radarr / Sonarr's images (TMDB / TVDB), never one of their local, keyed paths. */
    private fun poster(o: JSONObject?): String {
        val imgs = o?.optJSONArray("images") ?: return ""
        for (i in 0 until imgs.length()) {
            val im = imgs.optJSONObject(i) ?: continue
            if (im.optString("coverType") == "poster") return im.optString("remoteUrl").takeIf { it.startsWith("https://") } ?: ""
        }
        return ""
    }
}
