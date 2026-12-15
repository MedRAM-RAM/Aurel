package com.medram.aurelserver.discover

import android.content.Context
import com.medram.aurelserver.services.TraktApi
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * What Discover takes from Trakt (the Client ID and sign-in from Settings > Trakt): cast and director, related titles,
 * a person's other work, and the shelves Trending, Coming soon, Recommended and Similar to your library.
 * Trakt gives no pictures: posters come from the same image host Cinemeta uses, by IMDb id.
 */
object TraktDiscover {
    data class Person(val name: String, val slug: String, val role: String, val director: Boolean = false)
    data class Credits(val cast: List<Person>, val directors: List<Person>)

    /** A shelf loaded from Trakt; [type] is "movie", "series" or "both". */
    class Def(val key: String, val title: String, val type: String, val load: (Context, List<Pair<String, String>>) -> List<Title>)

    fun available(c: Context): Boolean = TraktApi.getClientId(c).isNotEmpty()

    // ---------------------------------------------------------------- parsing (no network, tested on the JVM)

    internal fun genreName(g: String): String = when (g) {
        "science-fiction" -> "Sci-Fi"
        else -> g.split('-', ' ').filter { it.isNotEmpty() }.joinToString(" ") { it.replaceFirstChar { ch -> ch.uppercase() } }
    }

    /** A bare Trakt movie or show; null when it has no IMDb id. [type] is "movie" or "series". */
    internal fun title(o: JSONObject, type: String, released: String = ""): Title? {
        val imdb = o.optJSONObject("ids")?.optString("imdb", "") ?: ""
        if (!imdb.startsWith("tt")) return null
        val rating = o.optDouble("rating", 0.0)
        val g = o.optJSONArray("genres")
        val year = o.optInt("year", 0)
        return Title(
            imdb = imdb, type = type, name = o.optString("title"),
            poster = "https://images.metahub.space/poster/medium/$imdb/img",
            background = "https://images.metahub.space/background/medium/$imdb/img",
            year = if (year > 0) year.toString() else "",
            rating = if (rating > 0) String.format(Locale.US, "%.1f", rating) else "",
            genres = g?.let { a -> (0 until a.length()).map { genreName(a.optString(it)) } } ?: emptyList(),
            description = o.optString("overview"),
            released = released.take(10),
        )
    }

    /** A Trakt list whose elements are bare titles or wrapped as {movie: {...}} / {show: {...}}. */
    internal fun titles(arr: JSONArray?, type: String): List<Title> {
        if (arr == null) return emptyList()
        val out = ArrayList<Title>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val m = e.optJSONObject("movie")
            val s = e.optJSONObject("show")
            val t = when {
                m != null -> title(m, "movie", e.optString("released"))
                s != null -> title(s, "series", e.optString("first_aired"))
                else -> title(e, type)
            }
            if (t != null) out += t
        }
        return out.distinctBy { it.imdb }
    }

    private fun person(o: JSONObject, role: String, director: Boolean): Person? {
        val p = o.optJSONObject("person") ?: return null
        val slug = p.optJSONObject("ids")?.optString("slug", "") ?: ""
        val name = p.optString("name")
        return if (slug.isEmpty() || name.isEmpty()) null else Person(name, slug, role, director)
    }

    /** `/movies/<id>/people`: the first [maxCast] actors and the directors (creators for a series). */
    internal fun parsePeople(j: JSONObject, maxCast: Int = 14): Credits {
        val cast = ArrayList<Person>()
        j.optJSONArray("cast")?.let { a ->
            for (i in 0 until a.length()) {
                if (cast.size >= maxCast) break
                val e = a.optJSONObject(i) ?: continue
                val ch = e.optJSONArray("characters")?.optString(0, "") ?: ""
                person(e, ch, false)?.let { cast += it }
            }
        }
        val dirs = ArrayList<Person>()
        val crew = j.optJSONObject("crew")
        for (group in listOf("directing", "created by")) {
            val a = crew?.optJSONArray(group) ?: continue
            for (i in 0 until a.length()) {
                val e = a.optJSONObject(i) ?: continue
                val job = e.optJSONArray("jobs")?.optString(0, "") ?: e.optString("job")
                if (group == "directing" && !job.equals("Director", true)) continue
                person(e, job.ifEmpty { "Creator" }, true)?.let { p -> if (dirs.none { it.slug == p.slug }) dirs += p }
            }
        }
        return Credits(cast, dirs.take(3))
    }

    /** `/people/<slug>/movies` or `/shows`: what the person acted in or directed, newest first. */
    internal fun parseCredits(j: JSONObject, type: String): List<Title> {
        val key = if (type == "movie") "movie" else "show"
        val out = ArrayList<Title>()
        fun take(a: JSONArray?) {
            if (a == null) return
            for (i in 0 until a.length()) a.optJSONObject(i)?.optJSONObject(key)?.let { o -> title(o, type)?.let { out += it } }
        }
        take(j.optJSONArray("cast"))
        take(j.optJSONObject("crew")?.optJSONArray("directing"))
        return out.distinctBy { it.imdb }.sortedByDescending { Filters.yearOf(it) }
    }

    // ---------------------------------------------------------------- calls

    private val cache = ConcurrentHashMap<String, Pair<Long, String>>()

    /** GET with a 30 minute memory copy, so reopening a sheet or the screen does not ask Trakt again. */
    private fun get(c: Context, path: String): String {
        val now = System.currentTimeMillis()
        cache[path]?.let { if (now - it.first < 30 * 60_000L) return it.second }
        val body = TraktApi.get(c, path)
        cache[path] = now to body
        return body
    }

    private fun kind(type: String) = if (type == "movie") "movies" else "shows"

    /** The user's own lists and the lists they liked, for the choice in Discover settings. Empty when not signed in. */
    fun availableLists(c: Context): List<DiscoverStore.ListRef> = try {
        val mine = com.medram.aurelserver.services.TraktLists.myLists(c).filter { it[1].isNotEmpty() }.map { DiscoverStore.ListRef("me", it[1], it[0]) }
        val liked = try { com.medram.aurelserver.services.TraktLists.likedLists(c).filter { it[1].isNotEmpty() && it[2].isNotEmpty() }.map { DiscoverStore.ListRef(it[1], it[2], it[0]) } } catch (_: Throwable) { emptyList() }
        (mine + liked).distinctBy { it.key }
    } catch (_: Throwable) { emptyList() }

    fun people(c: Context, t: Title): Credits? = try { parsePeople(JSONObject(get(c, "/${kind(t.type)}/${t.imdb}/people"))) } catch (_: Throwable) { null }

    fun related(c: Context, t: Title): List<Title> =
        try { titles(JSONArray(get(c, "/${kind(t.type)}/${t.imdb}/related?extended=full&limit=20")), t.type) } catch (_: Throwable) { emptyList() }

    fun personWorks(c: Context, slug: String): List<Title> = try {
        val movies = parseCredits(JSONObject(get(c, "/people/$slug/movies?extended=full")), "movie")
        val shows = parseCredits(JSONObject(get(c, "/people/$slug/shows?extended=full")), "series")
        (movies + shows).sortedByDescending { Filters.yearOf(it) }.take(60)
    } catch (_: Throwable) { emptyList() }

    private fun list(c: Context, path: String, type: String): List<Title> =
        try { titles(JSONArray(get(c, path)), type) } catch (_: Throwable) { emptyList() }

    /** The shelves to show; [library] is imdb id -> type of what the user already has. */
    fun defs(c: Context): List<Def> {
        val out = ArrayList<Def>()
        out += Def("trakt-soon", "Coming soon", "movie") { ctx, _ ->
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            list(ctx, "/calendars/all/movies/$today/60?extended=full", "movie").sortedBy { it.released }.take(30)
        }
        out += Def("trakt-trend-m", "Trending on Trakt", "movie") { ctx, _ -> list(ctx, "/movies/trending?extended=full&limit=24", "movie") }
        out += Def("trakt-trend-s", "Trending series on Trakt", "series") { ctx, _ -> list(ctx, "/shows/trending?extended=full&limit=24", "series") }
        if (TraktApi.isConnected(c)) {
            out += Def("trakt-rec-m", "Recommended movies for you", "movie") { ctx, _ -> list(ctx, "/recommendations/movies?extended=full&limit=24", "movie") }
            out += Def("trakt-rec-s", "Recommended series for you", "series") { ctx, _ -> list(ctx, "/recommendations/shows?extended=full&limit=24", "series") }
        }
        DiscoverStore.traktLists(c).forEach { l ->
            out += Def("trakt-list-" + l.key, l.name, "both") { ctx, _ ->
                list(ctx, "/users/" + android.net.Uri.encode(l.user) + "/lists/" + android.net.Uri.encode(l.slug) + "/items?extended=full", "movie").take(40)
            }
        }
        out += Def("trakt-similar", "Similar to your library", "both") { ctx, lib -> similarToLibrary(ctx, lib) }
        return out
    }

    /** Titles related to up to three of the user's own (a different three each day), without what they already have. */
    internal fun similarToLibrary(c: Context, lib: List<Pair<String, String>>): List<Title> {
        if (lib.isEmpty()) return emptyList()
        val day = System.currentTimeMillis() / 86_400_000L
        val have = lib.map { it.first }.toSet()
        val picks = lib.shuffled(java.util.Random(day)).take(3)
        val all = picks.flatMap { (id, type) ->
            try { titles(JSONArray(get(c, "/${kind(type)}/$id/related?extended=full&limit=12")), type) } catch (_: Throwable) { emptyList() }
        }
        return all.filter { it.imdb !in have }.distinctBy { it.imdb }.take(24)
    }
}
