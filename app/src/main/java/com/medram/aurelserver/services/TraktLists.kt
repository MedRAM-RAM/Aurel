package com.medram.aurelserver.services

import android.content.Context
import com.medram.aurelserver.ui.F
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.regex.Pattern

/**
 * Trakt lists that feed Radarr (movies) and Sonarr (series): the watchlist, the user's own lists (public or private),
 * liked lists, any list by address, and Trakt's global lists (trending, popular, anticipated, most watched, box
 * office) and recommendations. Each list has its own source, filters, Radarr / Sonarr options, schedule and what
 * happens when a title leaves the list. Lists are stored as JSON in the app's private preferences.
 */
object TraktLists {
    private const val TAG = "TraktLists"
    private val LOCK = Any()
    private const val MAX_LOG = 40

    // ------------------------------------------------------------------ choices shown in the settings

    /** {value, label}: where the titles come from. */
    @JvmField
    val SOURCES: Array<Array<String>> = arrayOf(
        arrayOf("watchlist", "My watchlist"),
        arrayOf("personal", "One of my lists"),
        arrayOf("liked", "A list I liked"),
        arrayOf("url", "A list by its address"),
        arrayOf("recommendations", "Recommended for me"),
        arrayOf("trending", "Trending now"),
        arrayOf("popular", "Popular"),
        arrayOf("anticipated", "Most anticipated"),
        arrayOf("watched", "Most watched"),
        arrayOf("boxoffice", "Box office (movies)")
    )

    @JvmField
    val KINDS: Array<Array<String>> = arrayOf(
        arrayOf("both", "Movies and series"), arrayOf("movies", "Movies only"), arrayOf("shows", "Series only")
    )

    @JvmField
    val PERIODS: Array<Array<String>> = arrayOf(
        arrayOf("weekly", "This week"), arrayOf("monthly", "This month"), arrayOf("yearly", "This year"), arrayOf("all", "All time")
    )

    @JvmField
    val INTERVALS: Array<Array<String>> = arrayOf(
        arrayOf("30", "Every 30 minutes"), arrayOf("60", "Every hour"), arrayOf("360", "Every 6 hours"),
        arrayOf("1440", "Every day"), arrayOf("0", "Only when I press RUN NOW")
    )

    @JvmField
    val ON_REMOVE: Array<Array<String>> = arrayOf(
        arrayOf("none", "Do nothing"), arrayOf("unmonitor", "Stop monitoring it"),
        arrayOf("delete", "Remove it from Radarr / Sonarr (keep files)"), arrayOf("delete_files", "Remove it and delete its files")
    )

    @JvmField
    val FIRST_RUN: Array<Array<String>> = arrayOf(
        arrayOf("all", "Add everything already in the list"), arrayOf("new", "Only titles added from now on")
    )

    @JvmField
    val MIN_AVAIL: Array<Array<String>> = arrayOf(
        arrayOf("announced", "Announced"), arrayOf("inCinemas", "In cinemas"), arrayOf("released", "Released")
    )

    @JvmField
    val MONITOR: Array<Array<String>> = arrayOf(
        arrayOf("all", "All episodes"), arrayOf("future", "Future episodes"), arrayOf("missing", "Missing episodes"),
        arrayOf("existing", "Existing episodes"), arrayOf("firstSeason", "First season"), arrayOf("lastSeason", "Latest season"),
        arrayOf("pilot", "Pilot only"), arrayOf("none", "None")
    )

    @JvmField
    val SERIES_TYPE: Array<Array<String>> = arrayOf(
        arrayOf("standard", "Standard"), arrayOf("anime", "Anime"), arrayOf("daily", "Daily")
    )

    // ------------------------------------------------------------------ storage

    @JvmStatic
    fun all(c: Context): JSONArray = try {
        JSONArray(TraktApi.prefs(c).getString("lists", "[]"))
    } catch (t: Throwable) {
        JSONArray()
    }

    private fun saveAll(c: Context, a: JSONArray) {
        TraktApi.prefs(c).edit().putString("lists", a.toString()).apply()
    }

    /** A new list with the defaults. */
    @JvmStatic
    fun newList(): JSONObject = try {
        JSONObject()
            .put("id", java.lang.Long.toHexString(System.nanoTime()))
            .put("name", "Watchlist")
            .put("enabled", true)
            .put("source", "watchlist")
            .put("kind", "both")
            .put("period", "weekly")
            .put("limit", 20)
            .put("year_from", 0).put("year_to", 0).put("min_rating", 0)
            .put("genres_in", "").put("genres_out", "").put("languages", "")
            .put("skip_watched", true)
            .put("interval", 60)
            .put("on_remove", "none")
            .put("first_run", "all")
            .put(
                "radarr", JSONObject().put("quality", 0).put("root", "").put("min_avail", "released")
                    .put("monitored", true).put("search", true).put("tags", JSONArray())
            )
            .put(
                "sonarr", JSONObject().put("quality", 0).put("root", "").put("type", "standard")
                    .put("monitor", "all").put("season_folder", true).put("search", true).put("tags", JSONArray())
            )
    } catch (t: Throwable) {
        JSONObject()
    }

    /** Saves [list] (new or changed), keeping its run state. */
    @JvmStatic
    fun save(c: Context, list: JSONObject) {
        synchronized(LOCK) {
            val a = all(c)
            val out = JSONArray()
            var found = false
            for (i in 0 until a.length()) {
                val l = a.optJSONObject(i) ?: continue
                if (l.optString("id") == list.optString("id")) {
                    try {
                        val st = l.optJSONObject("state")
                        if (st != null && !list.has("state")) list.put("state", st)
                    } catch (ignored: Throwable) {}
                    out.put(list)
                    found = true
                } else {
                    out.put(l)
                }
            }
            if (!found) out.put(list)
            saveAll(c, out)
        }
    }

    @JvmStatic
    fun delete(c: Context, id: String) {
        synchronized(LOCK) {
            val a = all(c)
            val out = JSONArray()
            for (i in 0 until a.length()) {
                val l = a.optJSONObject(i)
                if (l != null && l.optString("id") != id) out.put(l)
            }
            saveAll(c, out)
        }
    }

    @JvmStatic
    fun find(c: Context, id: String?): JSONObject? {
        val a = all(c)
        for (i in 0 until a.length()) {
            val l = a.optJSONObject(i)
            if (l != null && l.optString("id") == id) return l
        }
        return null
    }

    // ------------------------------------------------------------------ Trakt

    /** One title from a Trakt list. */
    class Item {
        @JvmField var type: String = ""      // "movie" or "show"
        @JvmField var title: String = ""
        @JvmField var year: Int = 0
        @JvmField var rating: Int = 0        // 0..100
        @JvmField var language: String = ""
        @JvmField var genres: MutableList<String> = ArrayList()
        @JvmField var tmdb: Long = 0
        @JvmField var tvdb: Long = 0
        @JvmField var imdb: String = ""

        /** "m:tmdb:1" for a movie, "s:tvdb:2" for a series (imdb when the other id is missing). */
        fun key(): String =
            if ("movie" == type) (if (tmdb > 0) "m:tmdb:$tmdb" else "m:imdb:$imdb")
            else (if (tvdb > 0) "s:tvdb:$tvdb" else "s:imdb:$imdb")

        fun label(): String = title + (if (year > 0) " ($year)" else "")
    }

    /** Reads one element of a Trakt answer: {movie:{...}}, {show:{...}} or a bare movie / show of [type]. */
    @JvmStatic
    fun parse(o: JSONObject?, type: String?): Item? {
        if (o == null) return null
        val m = o.optJSONObject("movie")
        val s = o.optJSONObject("show")
        val x: JSONObject
        val it = Item()
        if (m != null) { x = m; it.type = "movie" }
        else if (s != null) { x = s; it.type = "show" }
        else if (o.has("ids") && type != null) { x = o; it.type = type }
        else return null
        it.title = x.optString("title", "")
        it.year = x.optInt("year", 0)
        it.rating = Math.round(x.optDouble("rating", 0.0) * 10).toInt()
        it.language = x.optString("language", "")
        val g = x.optJSONArray("genres")
        if (g != null) for (i in 0 until g.length()) it.genres.add(g.optString(i).lowercase(Locale.ROOT))
        val ids = x.optJSONObject("ids")
        if (ids != null) {
            it.tmdb = ids.optLong("tmdb", 0)
            it.tvdb = ids.optLong("tvdb", 0)
            it.imdb = ids.optString("imdb", "")
            if ("null" == it.imdb) it.imdb = ""
        }
        if (it.tmdb <= 0 && it.tvdb <= 0 && it.imdb.isEmpty()) return null
        return it
    }

    @JvmStatic
    fun parseAll(a: JSONArray?, type: String?): List<Item> {
        val out = ArrayList<Item>()
        if (a == null) return out
        for (i in 0 until a.length()) parse(a.optJSONObject(i), type)?.let { out.add(it) }
        return out
    }

    private val LIST_URL: Pattern = Pattern.compile("trakt\\.tv/users/([^/?#]+)/lists/([^/?#]+)")

    /** {user, slug} of an address like https://trakt.tv/users/someone/lists/my-list, or null. */
    @JvmStatic
    fun parseListUrl(url: String?): Array<String>? {
        if (url == null) return null
        val m = LIST_URL.matcher(url.trim())
        return if (m.find()) arrayOf(m.group(1)!!, m.group(2)!!) else null
    }

    private fun fetchArray(c: Context, path: String, type: String): List<Item> =
        parseAll(JSONArray(TraktApi.get(c, path)), type)

    /** The titles of a list as Trakt gives them (before filters). Blocking. */
    @JvmStatic
    @Throws(Exception::class)
    fun fetch(c: Context, l: JSONObject): List<Item> {
        val src = l.optString("source", "watchlist")
        val kind = l.optString("kind", "both")
        val movies = "shows" != kind
        val shows = "movies" != kind
        val limit = maxOf(1, minOf(100, l.optInt("limit", 20)))
        val ext = "extended=full"
        val out = ArrayList<Item>()
        when (src) {
            "watchlist" -> {
                if (movies) out.addAll(fetchArray(c, "/sync/watchlist/movies?$ext", "movie"))
                if (shows) out.addAll(fetchArray(c, "/sync/watchlist/shows?$ext", "show"))
            }
            "personal", "liked", "url" -> {
                var user = l.optString("list_user", "")
                var slug = l.optString("list_slug", "")
                if ("url" == src) {
                    val us = parseListUrl(l.optString("list_url", ""))
                        ?: throw Exception("The list address is not a Trakt list address.")
                    user = us[0]
                    slug = us[1]
                }
                if (slug.isEmpty()) throw Exception("Choose a list.")
                if (user.isEmpty()) user = "me"
                val base = "/users/" + Uri.encode(user) + "/lists/" + Uri.encode(slug) + "/items/"
                if (movies) out.addAll(fetchArray(c, "${base}movies?$ext", "movie"))
                if (shows) out.addAll(fetchArray(c, "${base}shows?$ext", "show"))
            }
            "recommendations" -> {
                if (movies) out.addAll(fetchArray(c, "/recommendations/movies?limit=$limit&$ext", "movie"))
                if (shows) out.addAll(fetchArray(c, "/recommendations/shows?limit=$limit&$ext", "show"))
            }
            "boxoffice" -> {
                if (movies) out.addAll(fetchArray(c, "/movies/boxoffice?$ext", "movie"))
            }
            "watched" -> {
                val period = l.optString("period", "weekly")
                if (movies) out.addAll(fetchArray(c, "/movies/watched/$period?limit=$limit&$ext", "movie"))
                if (shows) out.addAll(fetchArray(c, "/shows/watched/$period?limit=$limit&$ext", "show"))
            }
            else -> { // trending, popular, anticipated
                if (movies) out.addAll(fetchArray(c, "/movies/$src?limit=$limit&$ext", "movie"))
                if (shows) out.addAll(fetchArray(c, "/shows/$src?limit=$limit&$ext", "show"))
            }
        }
        return out
    }

    private fun csv(s: String?): Set<String> {
        val out = HashSet<String>()
        if (s == null) return out
        for (p in s.split(",")) {
            val t = p.trim().lowercase(Locale.ROOT)
            if (t.isNotEmpty()) out.add(t)
        }
        return out
    }

    /** Why [it] is left out by the list's filters, or null when it passes. */
    @JvmStatic
    fun filteredOut(l: JSONObject, it: Item, watchedKeys: Set<String>?): String? {
        val yf = l.optInt("year_from", 0)
        val yt = l.optInt("year_to", 0)
        if (yf > 0 && it.year > 0 && it.year < yf) return "older than $yf"
        if (yt > 0 && it.year > yt) return "newer than $yt"
        val minR = l.optInt("min_rating", 0)
        if (minR > 0 && it.rating < minR) return "rated ${it.rating}% (< $minR%)"
        val gin = csv(l.optString("genres_in", ""))
        val gout = csv(l.optString("genres_out", ""))
        if (gin.isNotEmpty() && it.genres.none { g -> gin.contains(g) }) return "genre not wanted"
        for (g in it.genres) if (gout.contains(g)) return "genre $g excluded"
        val langs = csv(l.optString("languages", ""))
        if (langs.isNotEmpty() && it.language.isNotEmpty() && !langs.contains(it.language.lowercase(Locale.ROOT))) {
            return "language ${it.language}"
        }
        if (l.optBoolean("skip_watched", true) && !watchedKeys.isNullOrEmpty() && "movie" == it.type) {
            if ((it.tmdb > 0 && watchedKeys.contains("m:tmdb:${it.tmdb}")) ||
                (it.imdb.isNotEmpty() && watchedKeys.contains("m:imdb:${it.imdb}"))
            ) return "already watched"
        }
        return null
    }

    // ------------------------------------------------------------------ choices from Trakt / Radarr / Sonarr for the settings

    /** The user's own lists: {name, slug, privacy}. Blocking. */
    @JvmStatic
    @Throws(Exception::class)
    fun myLists(c: Context): List<Array<String>> {
        val out = ArrayList<Array<String>>()
        val a = JSONArray(TraktApi.get(c, "/users/me/lists"))
        for (i in 0 until a.length()) {
            val l = a.getJSONObject(i)
            val ids = l.optJSONObject("ids")
            out.add(arrayOf(l.optString("name"), ids?.optString("slug") ?: "", l.optString("privacy", "")))
        }
        return out
    }

    /** Lists the user liked: {name, owner, slug}. Blocking. */
    @JvmStatic
    @Throws(Exception::class)
    fun likedLists(c: Context): List<Array<String>> {
        val out = ArrayList<Array<String>>()
        val a = JSONArray(TraktApi.get(c, "/users/likes/lists?limit=100"))
        for (i in 0 until a.length()) {
            val l = a.getJSONObject(i).optJSONObject("list") ?: continue
            val ids = l.optJSONObject("ids")
            val user = l.optJSONObject("user")
            var owner = ""
            if (user != null) {
                val uids = user.optJSONObject("ids")
                owner = if (uids != null) uids.optString("slug", user.optString("username")) else user.optString("username")
            }
            out.add(arrayOf(l.optString("name"), owner, ids?.optString("slug") ?: ""))
        }
        return out
    }

    /**
     * Makes sure a private Trakt list called "Download" exists and that a list of this app reads it, so every movie or
     * series the user puts in it on Trakt is added to Radarr / Sonarr. Returns the report line. Blocking.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun createDownloadList(c: Context): String {
        val have = all(c)
        for (i in 0 until have.length()) {
            val l = have.optJSONObject(i) ?: continue
            if ("personal" == l.optString("source") && "Download".equals(l.optString("name"), true)) return "ALREADY"
        }
        var slug = myLists(c).firstOrNull { it[0].equals("Download", true) }?.get(1) ?: ""
        if (slug.isEmpty()) {
            val body = JSONObject().put("name", "Download").put("privacy", "private").put("display_numbers", false)
                .put("allow_comments", false)
                .put("description", "Movies and series in this list are added to my Aurel Server (Radarr / Sonarr).")
            slug = JSONObject(TraktApi.post(c, "/users/me/lists", body.toString())).optJSONObject("ids")?.optString("slug", "") ?: ""
        }
        if (slug.isEmpty()) throw Exception("Trakt did not return the new list.")
        val l = newList()
        l.put("name", "Download").put("source", "personal").put("list_user", "me").put("list_slug", slug)
        save(c, l)
        return "CREATED"
    }

    // ------------------------------------------------------------------ runs

    /** Called every few minutes by the app: runs every enabled list whose time has come. */
    @JvmStatic
    fun tick(c: Context) {
        try {
            if (!TraktApi.isConnected(c)) return
            val a = all(c)
            val now = System.currentTimeMillis()
            for (i in 0 until a.length()) {
                val l = a.optJSONObject(i)
                if (l == null || !l.optBoolean("enabled", true)) continue
                val every = l.optInt("interval", 60)
                if (every <= 0) continue
                val st = l.optJSONObject("state")
                val last = st?.optLong("last_run", 0) ?: 0L
                if (now - last >= every * 60_000L) run(c, l.optString("id"), false)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "tick: " + t.message)
        }
    }

    /** Picks the first root folder / quality profile when the list names none. */
    private fun defaults(roots: JSONArray, profiles: JSONArray, root: String, quality: Int): Pair<String, Int> {
        var r = root
        var q = quality
        if (r.isEmpty() && roots.length() > 0) r = roots.getJSONObject(0).optString("path")
        if (q <= 0 && profiles.length() > 0) q = profiles.getJSONObject(0).optInt("id")
        return r to q
    }

    /**
     * Runs one list. With [preview] nothing is added or removed: the answer says what would happen.
     * Returns the lines of the report. Blocking.
     */
    @JvmStatic
    fun run(c: Context, id: String, preview: Boolean): List<String> {
        synchronized(LOCK) {
            val report = ArrayList<String>()
            val l = find(c, id)
            if (l == null) {
                report.add(F.tr("This list no longer exists."))
                return report
            }
            try {
                val st = l.optJSONObject("state") ?: JSONObject()
                val firstRun = !st.has("seen")
                val seen = toSet(st.optJSONArray("seen"))
                val added = st.optJSONObject("added") ?: JSONObject()

                val items = fetch(c, l)
                var watched: Set<String> = HashSet()
                if (l.optBoolean("skip_watched", true)) {
                    try {
                        watched = TraktSync.watchedMovieKeys(JSONArray(TraktApi.get(c, "/sync/watched/movies")))
                    } catch (ignored: Throwable) {}
                }
                val current = LinkedHashMap<String, Item>()
                for (it in items) current[it.key()] = it

                var radarr: RadarrApi? = null
                var sonarr: SonarrApi? = null
                val haveMovies = HashSet<Long>()
                val haveShows = HashSet<Long>()
                val haveImdb = HashSet<String>()
                var addedCount = 0
                var skipped = 0
                var failed = 0
                var removed = 0

                for (it in current.values) {
                    val key = it.key()
                    if (firstRun && "new" == l.optString("first_run", "all") && !preview) { seen.add(key); continue }
                    if (seen.contains(key)) continue     // handled in an earlier run
                    val why = filteredOut(l, it, watched)
                    if (why != null) {
                        report.add(F.tf("– {0}: {1}", it.label(), F.tr(why)))
                        skipped++
                        if (!preview) seen.add(key)
                        continue
                    }
                    try {
                        if ("movie" == it.type) {
                            if (radarr == null) {
                                radarr = RadarrApi.get(c)
                                val ms = radarr.movies()
                                for (i in 0 until ms.length()) {
                                    val m = ms.getJSONObject(i)
                                    haveMovies.add(m.optLong("tmdbId", 0))
                                    haveImdb.add(m.optString("imdbId", ""))
                                }
                            }
                            if ((it.tmdb > 0 && haveMovies.contains(it.tmdb)) || (it.imdb.isNotEmpty() && haveImdb.contains(it.imdb))) {
                                report.add(F.tf("= {0}: {1}", it.label(), F.tr("already there")))
                                if (!preview) seen.add(key)
                                continue
                            }
                            if (preview) { report.add(F.tf("+ {0}: {1}", it.label(), "Radarr")); addedCount++; continue }
                            val r = l.optJSONObject("radarr")!!
                            val found = radarr.lookup(if (it.tmdb > 0) "tmdb:${it.tmdb}" else "imdb:${it.imdb}")
                            if (found.length() == 0) throw Exception("Radarr did not find it")
                            val lookup = found.getJSONObject(0)
                            lookup.put("tags", r.optJSONArray("tags") ?: JSONArray())
                            val profiles = radarr.qualityProfiles()
                            val requestedQuality = r.optInt("quality", 0)
                            val preferredQuality = if (requestedQuality > 0) requestedQuality
                                else DownloadQuality.selectedId(c, "radarr", profiles) ?: 0
                            val (root, q) = defaults(radarr.rootFolders(), profiles, r.optString("root", ""), preferredQuality)
                            val made = radarr.addMovie(
                                lookup, root, q, r.optBoolean("monitored", true),
                                r.optString("min_avail", "released"), r.optBoolean("search", true)
                            )
                            added.put(key, JSONObject().put("app", "radarr").put("id", made.optInt("id")).put("title", it.label()))
                            haveMovies.add(it.tmdb)
                            report.add(F.tf("+ {0}: {1}", it.label(), "Radarr"))
                            addedCount++
                        } else {
                            if (sonarr == null) {
                                sonarr = SonarrApi.get(c)
                                val ss = sonarr.series()
                                for (i in 0 until ss.length()) {
                                    val s = ss.getJSONObject(i)
                                    haveShows.add(s.optLong("tvdbId", 0))
                                    haveImdb.add(s.optString("imdbId", ""))
                                }
                            }
                            if ((it.tvdb > 0 && haveShows.contains(it.tvdb)) || (it.imdb.isNotEmpty() && haveImdb.contains(it.imdb))) {
                                report.add(F.tf("= {0}: {1}", it.label(), F.tr("already there")))
                                if (!preview) seen.add(key)
                                continue
                            }
                            if (preview) { report.add(F.tf("+ {0}: {1}", it.label(), "Sonarr")); addedCount++; continue }
                            val s = l.optJSONObject("sonarr")!!
                            val found = sonarr.lookup(if (it.tvdb > 0) "tvdb:${it.tvdb}" else "imdb:${it.imdb}")
                            if (found.length() == 0) throw Exception("Sonarr did not find it")
                            val lookup = found.getJSONObject(0)
                            lookup.put("tags", s.optJSONArray("tags") ?: JSONArray())
                            val profiles = sonarr.qualityProfiles()
                            val requestedQuality = s.optInt("quality", 0)
                            val preferredQuality = if (requestedQuality > 0) requestedQuality
                                else DownloadQuality.selectedId(c, "sonarr", profiles) ?: 0
                            val (root, q) = defaults(sonarr.rootFolders(), profiles, s.optString("root", ""), preferredQuality)
                            val made = sonarr.addSeries(
                                lookup, root, q, s.optString("monitor", "all"),
                                s.optBoolean("season_folder", true), s.optString("type", "standard"), s.optBoolean("search", true)
                            )
                            added.put(key, JSONObject().put("app", "sonarr").put("id", made.optInt("id")).put("title", it.label()))
                            haveShows.add(it.tvdb)
                            report.add(F.tf("+ {0}: {1}", it.label(), "Sonarr"))
                            addedCount++
                        }
                        seen.add(key)
                    } catch (t: Throwable) {
                        report.add(F.tf("! {0}: {1}", it.label(), ArrMessages.plain(t.message.orEmpty())))
                        failed++
                    }
                }

                // titles that left the list
                val onRemove = l.optString("on_remove", "none")
                val gone = ArrayList<String>()
                val keys = added.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (!current.containsKey(k)) gone.add(k)
                }
                for (k in gone) {
                    val a = added.getJSONObject(k)
                    if ("none" == onRemove) continue
                    val title = a.optString("title").ifEmpty { k }
                    val leaving = F.tf("× {0}: {1}", title, F.tr(label(ON_REMOVE, onRemove)))
                    if (preview) { report.add(leaving); continue }
                    try {
                        val files = "delete_files" == onRemove
                        if ("radarr" == a.optString("app")) {
                            val ra = radarr ?: RadarrApi.get(c)
                            if ("unmonitor" == onRemove) {
                                val m = ra.movie(a.optInt("id"))
                                m.put("monitored", false)
                                ra.putMovie(m)
                            } else {
                                ra.deleteMovie(a.optInt("id"), files, false)
                            }
                        } else {
                            val so = sonarr ?: SonarrApi.get(c)
                            if ("unmonitor" == onRemove) {
                                val s = so.series(a.optInt("id"))
                                s.put("monitored", false)
                                so.putSeries(s)
                            } else {
                                so.deleteSeries(a.optInt("id"), files)
                            }
                        }
                        report.add(leaving)
                        added.remove(k)
                        seen.remove(k)
                        removed++
                    } catch (t: Throwable) {
                        report.add(F.tf("! {0}: {1}", title, ArrMessages.plain(t.message.orEmpty())))
                        failed++
                    }
                }

                val summary = (if (preview) "Preview: " else "") + current.size + " in the list · " +
                    addedCount + (if (preview) " would be added" else " added") + " · " + skipped + " filtered" +
                    (if (removed > 0) " · $removed removed" else "") + (if (failed > 0) " · $failed failed" else "")
                report.add(0, summary)
                if (!preview) {
                    st.put("seen", JSONArray(seen))
                    st.put("added", added)
                    st.put("last_run", System.currentTimeMillis())
                    st.put("last_result", summary)
                    val log = st.optJSONArray("log")
                    val nl = JSONArray()
                    for (line in report) if (!line.startsWith("=")) nl.put(line)
                    if (log != null) {
                        var i = 0
                        while (i < log.length() && nl.length() < MAX_LOG) { nl.put(log.optString(i)); i++ }
                    }
                    st.put("log", nl)
                    l.put("state", st)
                    save(c, l)
                }
            } catch (t: Throwable) {
                report.add(0, "Failed: " + t.message)
                if (!preview) {
                    try {
                        val st = l.optJSONObject("state") ?: JSONObject()
                        st.put("last_run", System.currentTimeMillis())
                        st.put("last_result", "Failed: " + t.message)
                        l.put("state", st)
                        save(c, l)
                    } catch (ignored: Throwable) {}
                }
            }
            return report
        }
    }

    private fun toSet(a: JSONArray?): MutableSet<String> {
        val s = HashSet<String>()
        if (a != null) for (i in 0 until a.length()) s.add(a.optString(i))
        return s
    }

    /** Label of a choice value. */
    @JvmStatic
    fun label(choices: Array<Array<String>>, value: String): String {
        for (c in choices) if (c[0] == value) return c[1]
        return value
    }

    /** {id, name} of Radarr's / Sonarr's quality profiles, root folders and tags, for the settings. Blocking. */
    @JvmStatic
    @Throws(Exception::class)
    fun arrChoices(c: Context, radarr: Boolean): Map<String, List<Array<String>>> {
        val q: JSONArray
        val r: JSONArray
        val t: JSONArray
        if (radarr) {
            val a = RadarrApi.get(c)
            q = a.qualityProfiles(); r = a.rootFolders(); t = a.tags()
        } else {
            val a = SonarrApi.get(c)
            q = a.qualityProfiles(); r = a.rootFolders(); t = a.tags()
        }
        val ql = ArrayList<Array<String>>()
        val rl = ArrayList<Array<String>>()
        val tl = ArrayList<Array<String>>()
        for (i in 0 until q.length()) ql.add(arrayOf(q.getJSONObject(i).optInt("id").toString(), q.getJSONObject(i).optString("name")))
        for (i in 0 until r.length()) rl.add(arrayOf(r.getJSONObject(i).optString("path"), r.getJSONObject(i).optString("path")))
        for (i in 0 until t.length()) tl.add(arrayOf(t.getJSONObject(i).optInt("id").toString(), t.getJSONObject(i).optString("label")))
        return hashMapOf("quality" to ql, "root" to rl, "tags" to tl)
    }
}
