package com.jellyarr.app.discover

import android.content.Context
import com.jellyarr.app.services.RadarrApi
import com.jellyarr.app.services.SonarrApi
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** A movie or series shown on the Discover screen (from Cinemeta, keyed by its IMDb id). */
data class Title(
    val imdb: String,
    val type: String, // "movie" or "series"
    val name: String,
    val poster: String?,
    val background: String?,
    val year: String,
    val rating: String,
    val genres: List<String>,
    val description: String,
)

enum class LibState { NONE, WANTED, AVAILABLE }

/**
 * Data for the Discover screen. Lists come from Cinemeta (free, no key); "in your library" comes from Radarr and
 * Sonarr; adding a title sends it to Radarr / Sonarr with a search, so it downloads on its own.
 */
class DiscoverRepository(private val ctx: Context) {

    private val cache = ConcurrentHashMap<String, Pair<Long, List<Title>>>()

    /** imdb id -> state, for movies (Radarr) and series (Sonarr). */
    @Volatile var library: Map<String, LibState> = emptyMap()
        private set

    fun catalog(type: String, catalog: String, extra: String? = null): List<Title> {
        val path = "$type/$catalog" + (extra?.let { "/$it" } ?: "")
        val now = System.currentTimeMillis()
        cache[path]?.let { if (now - it.first < 30 * 60_000L) return it.second }
        val json = getJson("$CINEMETA/catalog/$path.json") ?: return cache[path]?.second ?: emptyList()
        val arr = json.optJSONArray("metas") ?: JSONArray()
        val out = ArrayList<Title>(arr.length())
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val id = m.optString("imdb_id", m.optString("id"))
            if (!id.startsWith("tt")) continue
            out += Title(
                imdb = id,
                type = type,
                name = m.optString("name"),
                poster = m.optString("poster").ifEmpty { null },
                background = m.optString("background").ifEmpty { null },
                year = m.optString("releaseInfo", m.optString("year")),
                rating = m.optString("imdbRating"),
                genres = m.optJSONArray("genres")?.let { g -> (0 until g.length()).map { g.optString(it) } } ?: emptyList(),
                description = m.optString("description"),
            )
        }
        cache[path] = now to out
        return out
    }

    fun search(type: String, query: String): List<Title> =
        catalog(type, "top", "search=" + URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20"))

    /** Reads what is already in Radarr / Sonarr. Services that are not running are skipped. */
    fun refreshLibrary() {
        val map = HashMap<String, LibState>()
        try {
            val movies = RadarrApi.get(ctx).movies()
            for (i in 0 until movies.length()) {
                val m = movies.optJSONObject(i) ?: continue
                val imdb = m.optString("imdbId")
                if (imdb.startsWith("tt")) map[imdb] = if (m.optBoolean("hasFile")) LibState.AVAILABLE else LibState.WANTED
            }
        } catch (_: Throwable) {}
        try {
            val series = SonarrApi.get(ctx).series()
            for (i in 0 until series.length()) {
                val s = series.optJSONObject(i) ?: continue
                val imdb = s.optString("imdbId")
                if (!imdb.startsWith("tt")) continue
                val pct = s.optJSONObject("statistics")?.optDouble("percentOfEpisodes", 0.0) ?: 0.0
                map[imdb] = if (pct >= 99.9) LibState.AVAILABLE else LibState.WANTED
            }
        } catch (_: Throwable) {}
        library = map
    }

    /** Adds the title to Radarr / Sonarr (first root folder and quality profile) and starts a search. */
    fun add(t: Title) {
        if (t.type == "movie") {
            val api = RadarrApi.get(ctx)
            val found = api.lookup("imdb:" + t.imdb)
            val lookup = (0 until found.length()).map { found.getJSONObject(it) }
                .firstOrNull { it.optString("imdbId") == t.imdb } ?: (if (found.length() > 0) found.getJSONObject(0) else null)
                ?: throw IllegalStateException("Radarr could not find this movie.")
            val root = firstRoot(api.rootFolders()) ?: throw IllegalStateException("Radarr has no movies folder yet.")
            val prof = firstId(api.qualityProfiles()) ?: throw IllegalStateException("Radarr has no quality profile.")
            api.addMovie(lookup, root, prof, true, "released", true)
            library = library + (t.imdb to LibState.WANTED)
        } else {
            val api = SonarrApi.get(ctx)
            var found = try { api.lookup("imdb:" + t.imdb) } catch (_: Throwable) { JSONArray() }
            var lookup = pick(found, t)
            if (lookup == null) {
                found = api.lookup(t.name)
                lookup = pick(found, t) ?: throw IllegalStateException("Sonarr could not find this series.")
            }
            val root = firstRoot(api.rootFolders()) ?: throw IllegalStateException("Sonarr has no series folder yet.")
            val prof = firstId(api.qualityProfiles()) ?: throw IllegalStateException("Sonarr has no quality profile.")
            api.addSeries(lookup, root, prof, "all", true, "standard", true)
            library = library + (t.imdb to LibState.WANTED)
        }
    }

    private fun pick(arr: JSONArray, t: Title): JSONObject? {
        val all = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        return all.firstOrNull { it.optString("imdbId") == t.imdb }
            ?: all.firstOrNull { it.optString("title").equals(t.name, true) && t.year.startsWith(it.optInt("year").toString()) }
    }

    private fun firstRoot(arr: JSONArray): String? =
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("path")?.ifEmpty { null } }.firstOrNull()

    private fun firstId(arr: JSONArray): Int? =
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optInt("id", 0)?.takeIf { id -> id > 0 } }.firstOrNull()

    private fun getJson(url: String): JSONObject? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 15000
        c.instanceFollowRedirects = true
        if (c.responseCode >= 400) null else JSONObject(c.inputStream.bufferedReader().use { it.readText() })
    } catch (_: Throwable) {
        null
    }

    companion object {
        const val CINEMETA = "https://v3-cinemeta.strem.io"
    }
}
