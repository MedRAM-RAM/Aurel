package com.medram.aurelserver.discover

import android.content.Context
import androidx.compose.runtime.Immutable
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.services.SonarrApi
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** A movie or series shown on the Discover screen (from Cinemeta, keyed by its IMDb id). */
@Immutable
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
    /** ISO release date (yyyy-mm-dd) when the source gives one, else empty. */
    val released: String = "",
) {
    /** Cinemeta's small backdrop (480 px, ~25 KB): shown first while the full one (~800 KB) loads. */
    val backgroundSmall: String? get() = background?.replace("/background/medium/", "/background/small/")
        ?.replace("/background/large/", "/background/small/")
}

enum class LibState { NONE, WANTED, AVAILABLE }

/** A title already in Radarr / Sonarr: its state and its id there (to open its page). One not [monitored] is not looked for. */
@Immutable
data class LibItem(val state: LibState, val id: Int, val type: String = "", val monitored: Boolean = true)

/** Radarr / Sonarr contents by IMDb id; a stable holder so Compose can skip unchanged rows. */
@Immutable
class Library(val items: Map<String, LibItem> = emptyMap()) {
    operator fun get(imdb: String): LibState? = items[imdb]?.state
    fun id(imdb: String): Int = items[imdb]?.id ?: 0
    /** imdb id -> "movie" / "series" for what Radarr and Sonarr hold. */
    fun typed(): List<Pair<String, String>> = items.entries.filter { it.value.type.isNotEmpty() }.map { it.key to it.value.type }
    fun with(imdb: String, item: LibItem) = Library(items + (imdb to item))
}

/** What to download when a series is added. */
/** What the user chose in the "Advanced options" of a title; zero / null mean the app's defaults. */
data class AddOptions(
    val profileId: Int = 0,
    val root: String? = null,
    /** Movies only: announced, inCinemas or released. */
    val minAvailability: String = "released",
    val searchNow: Boolean = true,
)

/** What Radarr / Sonarr offer when adding: quality profiles (id, name) and root folders. */
data class AddChoices(val profiles: List<Pair<Int, String>>, val roots: List<String>, val defaultProfile: Int)

/** Why a title could not be added, for those who word it themselves. */
class AddFailed(val why: Why, message: String) : IllegalStateException(message) {
    enum class Why { UNKNOWN_TITLE, NO_FOLDER }
}

/** Extra details Cinemeta has for one title: a YouTube trailer id and the running time. */
data class TitleMeta(val trailer: String?, val runtime: String)

enum class Monitor {
    ALL, LATEST, FUTURE, MISSING, FIRST, PICKED;

    companion object {
        fun valueOf(i: Int): Monitor = when (i) { 1 -> LATEST; 2 -> FUTURE; 3 -> MISSING; 4 -> FIRST; else -> ALL }
    }
}

/** Discover's own choices, kept in the app's preferences. */
object DiscoverPrefs {
    private fun sp(c: Context) = c.getSharedPreferences("jellyarr_discover", Context.MODE_PRIVATE)
    fun askEpisodes(c: Context) = sp(c).getBoolean("ask_episodes", true)
    fun setAskEpisodes(c: Context, v: Boolean) = sp(c).edit().putBoolean("ask_episodes", v).apply()
    /** 0 whole series, 1 latest season, 2 future episodes, 3 missing episodes, 4 first season. */
    fun defaultMonitor(c: Context) = sp(c).getInt("default_monitor", 0)
    fun setDefaultMonitor(c: Context, v: Int) = sp(c).edit().putInt("default_monitor", v).apply()
    fun hideLibrary(c: Context) = sp(c).getBoolean("hide_library", false)
    fun setHideLibrary(c: Context, v: Boolean) = sp(c).edit().putBoolean("hide_library", v).apply()
    /** "s" | "m" | "l" */
    fun posterSize(c: Context) = sp(c).getString("poster", "m") ?: "m"
    fun setPosterSize(c: Context, v: String) = sp(c).edit().putString("poster", v).apply()

    fun minAvailability(c: Context) = sp(c).getString("min_availability", "released") ?: "released"
    fun setMinAvailability(c: Context, v: String) = sp(c).edit().putString("min_availability", v).apply()
    fun searchNow(c: Context) = sp(c).getBoolean("search_now", true)
    fun dismissed(c: Context): Set<String> = sp(c).getStringSet("dismissed", emptySet()) ?: emptySet()
    fun dismiss(c: Context, id: String) { sp(c).edit().putStringSet("dismissed", dismissed(c) + id).apply() }
    fun setSearchNow(c: Context, v: Boolean) = sp(c).edit().putBoolean("search_now", v).apply()
}

/**
 * Data for the Discover screen. Lists come from Cinemeta (free, no key); "in your library" comes from Radarr and
 * Sonarr; adding a title sends it to Radarr / Sonarr with a search, so it downloads on its own.
 */
class DiscoverRepository(
    private val ctx: Context,
    private val radarr: () -> RadarrApi = { RadarrApi.get(ctx) },
    private val sonarr: () -> SonarrApi = { SonarrApi.get(ctx) },
    private val cinemeta: String = CINEMETA,
) {

    private val cache = ConcurrentHashMap<String, Pair<Long, List<Title>>>()
    private val diskDir = File(ctx.cacheDir, "discover")

    /** imdb id -> state and id, for movies (Radarr) and series (Sonarr). */
    @Volatile var library: Library = Library()
        private set

    private fun pathOf(type: String, catalog: String, extra: String?) = "$type/$catalog" + (extra?.let { "/$it" } ?: "")

    /**
     * The last copy of a list, however old (memory, then the disk copy from an earlier run), or null. The screen shows
     * it at once and then asks [catalog] for a fresh one, so opening Discover never waits for the network.
     */
    fun cached(type: String, catalog: String, extra: String? = null): List<Title>? {
        val path = pathOf(type, catalog, extra)
        cache[path]?.let { return it.second }
        val f = diskFile(path)
        if (!f.isFile) return null
        return try {
            val list = parse(type, JSONArray(f.readText()))
            cache[path] = f.lastModified() to list
            list
        } catch (_: Throwable) { null }
    }

    /** One page of a list and how many entries the server sent (the next skip moves by that, not by what was kept). */
    class CatalogPage(val titles: List<Title>, val rawCount: Int)

    /** One page of a list from [skip] on (not cached, not cut to the shelf size), for "View all". Null when it fails. */
    fun catalogPage(type: String, catalog: String, extra: String?, skip: Int): CatalogPage? {
        val ex = if (extra == null) "skip=$skip" else "$extra&skip=$skip"
        val arr = getJson("$cinemeta/catalog/${pathOf(type, catalog, ex)}.json")?.optJSONArray("metas") ?: return null
        val slim = JSONArray()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val id = m.optString("imdb_id", m.optString("id"))
            if (id.startsWith("tt")) slim.put(m.put("id", id))
        }
        return CatalogPage(parse(type, slim), arr.length())
    }

    /** True when the list was fetched in the last 30 minutes (no network needed). */
    fun isFresh(type: String, catalog: String, extra: String? = null): Boolean =
        cache[pathOf(type, catalog, extra)]?.let { System.currentTimeMillis() - it.first < FRESH_MS } ?: false

    fun catalog(type: String, catalog: String, extra: String? = null, persist: Boolean = true): List<Title> {
        val path = pathOf(type, catalog, extra)
        val now = System.currentTimeMillis()
        cache[path]?.let { if (now - it.first < FRESH_MS) return it.second }
        val json = getJson("$cinemeta/catalog/$path.json") ?: return cache[path]?.second ?: emptyList()
        val arr = json.optJSONArray("metas") ?: JSONArray()
        // Keep only what the screen shows: the first rows and the few fields a card and the sheet need.
        val slim = JSONArray()
        for (i in 0 until arr.length()) {
            if (slim.length() >= MAX_PER_LIST) break
            val m = arr.optJSONObject(i) ?: continue
            val id = m.optString("imdb_id", m.optString("id"))
            if (!id.startsWith("tt")) continue
            val o = JSONObject().put("id", id).put("name", m.optString("name"))
            for (k in arrayOf("poster", "background", "releaseInfo", "year", "imdbRating", "description", "released")) {
                val v = m.optString(k)
                if (v.isNotEmpty()) o.put(k, v)
            }
            m.optJSONArray("genres")?.let { o.put("genres", it) }
            slim.put(o)
        }
        val out = parse(type, slim)
        cache[path] = now to out
        if (persist) try {
            diskDir.mkdirs()
            val f = diskFile(path)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(slim.toString())
            tmp.renameTo(f)
        } catch (_: Throwable) {}
        return out
    }

    /**
     * The newest movies that have come out: Cinemeta's current-year movie catalog (a few pages), kept when the
     * release date is today or earlier and within the last [LATEST_DAYS] days, newest first. Last year is read as
     * well in the first months of a year. Falls back to the saved copy when offline.
     */
    fun latestReleases(): List<Title> {
        val now = System.currentTimeMillis()
        latestCache?.let { if (now - it.first < FRESH_MS) return it.second }
        val f = diskFile("latest")
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val today = fmt.format(java.util.Date(now))
        val oldest = fmt.format(java.util.Date(now - CINEMA_DAYS * 86_400_000L))
        val year = today.take(4).toInt()
        val slim = JSONArray()
        var fetched = false
        for (y in listOf(year, year - 1)) {
            if (y < year && slim.length() >= LATEST_COUNT) break
            for (skip in listOf(0, 100, 200)) {
                val path = "movie/year/genre=$y" + if (skip > 0) "&skip=$skip" else ""
                val metas = getJson("$cinemeta/catalog/$path.json")?.optJSONArray("metas") ?: break
                fetched = true
                if (metas.length() == 0) break
                for (i in 0 until metas.length()) {
                    val m = metas.optJSONObject(i) ?: continue
                    val id = m.optString("imdb_id", m.optString("id"))
                    val rel = m.optString("released").take(10)
                    if (!id.startsWith("tt") || m.optString("poster").isEmpty() || rel.length < 10 || rel > today || rel < oldest) continue
                    val o = JSONObject().put("id", id).put("name", m.optString("name")).put("released", rel)
                    for (k in arrayOf("poster", "background", "releaseInfo", "year", "imdbRating", "description")) {
                        val v = m.optString(k)
                        if (v.isNotEmpty()) o.put(k, v)
                    }
                    m.optJSONArray("genres")?.let { o.put("genres", it) }
                    slim.put(o)
                }
            }
        }
        if (!fetched) {
            return try { parse("movie", JSONArray(f.readText())).also { latestCache = now - FRESH_MS + 60_000L to it } } catch (_: Throwable) { emptyList() }
        }
        // Cinemeta only knows the cinema date. The digital (streaming / home) release comes from Radarr's own metadata:
        // keep the films whose digital release is today or earlier and recent, dated by that day.
        val cand = parse("movie", slim).distinctBy { it.imdb }.sortedByDescending { it.released }.take(LATEST_CANDIDATES)
        val digital = digitalDates(cand.map { it.imdb })
        if (digital == null) {
            return try { parse("movie", JSONArray(f.readText())).also { latestCache = now - FRESH_MS + 60_000L to it } } catch (_: Throwable) { emptyList() }
        }
        val digitalOldest = fmt.format(java.util.Date(now - LATEST_DAYS * 86_400_000L))
        val out = cand.mapNotNull { t -> digital[t.imdb]?.let { d -> if (d <= today && d >= digitalOldest) t.copy(released = d) else null } }
            .sortedByDescending { it.released }.take(LATEST_COUNT)
        latestCache = now to out
        try {
            diskDir.mkdirs()
            val arr = JSONArray()
            out.forEach { t ->
                arr.put(JSONObject().put("id", t.imdb).put("name", t.name).put("released", t.released)
                    .put("poster", t.poster ?: "").put("background", t.background ?: "").put("releaseInfo", t.year)
                    .put("imdbRating", t.rating).put("description", t.description).put("genres", JSONArray(t.genres)))
            }
            f.writeText(arr.toString())
        } catch (_: Throwable) {}
        return out
    }

    private val digitalCache = ConcurrentHashMap<String, String>()

    /** IMDb id -> digital release day (yyyy-MM-dd) from Radarr's lookup; null when Radarr cannot be reached at all. */
    private fun digitalDates(ids: List<String>): Map<String, String>? {
        val api = try { radarr() } catch (_: Throwable) { return null }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
        var answered = 0
        try {
            val jobs = ids.map { id ->
                pool.submit<Boolean> {
                    if (digitalCache.containsKey(id)) return@submit true
                    try {
                        val hit = api.lookup("imdb:$id").optJSONObject(0)
                        digitalCache[id] = hit?.optString("digitalRelease", "")?.take(10) ?: ""
                        true
                    } catch (_: Throwable) { false }
                }
            }
            jobs.forEach { if (runCatching { it.get(60, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)) answered++ }
        } finally { pool.shutdownNow() }
        if (answered == 0) return null
        return ids.mapNotNull { id -> digitalCache[id]?.takeIf { it.length == 10 }?.let { id to it } }.toMap()
    }

    @Volatile private var latestCache: Pair<Long, List<Title>>? = null

    private fun parse(type: String, arr: JSONArray): List<Title> {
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
                released = m.optString("released").take(10),
            )
        }
        return out
    }

    private fun diskFile(path: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(diskDir, "$h.json")
    }

    /** Remembers that a title was just added (shown as downloading until the library is read again). */
    fun markWanted(imdb: String, id: Int = 0, type: String = "") { library = library.with(imdb, LibItem(LibState.WANTED, id, type)) }

    fun clearCache() {
        cache.clear()
        diskDir.listFiles()?.forEach { it.delete() }
    }

    /** Cinemeta knows the English names only; Radarr and Sonarr find a title by its name in any language. */
    fun search(type: String, query: String): List<Title> {
        val name = query.trim()
        val foreign = name.any { it.isLetter() && it.code > 0x24F }
        val found = if (foreign) emptyList() else catalog(type, "top", "search=" + URLEncoder.encode(name, "UTF-8").replace("+", "%20"), persist = false)
        return found.ifEmpty { lookup(type, name) }
    }

    private val lookups = ConcurrentHashMap<String, Pair<Long, List<Title>>>()

    private fun lookup(type: String, name: String): List<Title> {
        val now = System.currentTimeMillis()
        lookups["$type $name"]?.let { if (now - it.first < FRESH_MS) return it.second }
        val answer = try { if (type == "movie") radarr().lookup(name) else sonarr().lookup(name) } catch (_: Throwable) { return emptyList() }
        if (lookups.size > 60) lookups.clear()
        return parseLookup(type, answer).take(MAX_PER_LIST).also { lookups["$type $name"] = now to it }
    }

    /** Reads what is already in Radarr / Sonarr. Services that are not running are skipped. */
    fun refreshLibrary() {
        val map = HashMap<String, LibItem>()
        try {
            val movies = radarr().movies()
            for (i in 0 until movies.length()) {
                val m = movies.optJSONObject(i) ?: continue
                val imdb = m.optString("imdbId")
                if (imdb.startsWith("tt")) map[imdb] = LibItem(if (m.optBoolean("hasFile")) LibState.AVAILABLE else LibState.WANTED, m.optInt("id"), "movie", m.optBoolean("monitored", true))
            }
        } catch (_: Throwable) {}
        try {
            val series = sonarr().series()
            for (i in 0 until series.length()) {
                val s = series.optJSONObject(i) ?: continue
                val imdb = s.optString("imdbId")
                if (!imdb.startsWith("tt")) continue
                val pct = s.optJSONObject("statistics")?.optDouble("percentOfEpisodes", 0.0) ?: 0.0
                map[imdb] = LibItem(if (pct >= 99.9) LibState.AVAILABLE else LibState.WANTED, s.optInt("id"), "series", s.optBoolean("monitored", true))
            }
        } catch (_: Throwable) {}
        library = Library(map)
    }

    /**
     * Adds the title to Radarr / Sonarr (first root folder and quality profile) and starts a search. Returns its id
     * there (0 when unknown), so the screen can open its page.
     */
    fun add(t: Title, opts: AddOptions = AddOptions()): Int {
        if (t.type == "movie") {
            val api = radarr()
            val found = api.lookup("imdb:" + t.imdb)
            val lookup = (0 until found.length()).map { found.getJSONObject(it) }
                .firstOrNull { it.optString("imdbId") == t.imdb } ?: (if (found.length() > 0) found.getJSONObject(0) else null)
                ?: throw AddFailed(AddFailed.Why.UNKNOWN_TITLE, "Radarr could not find this movie.")
            val root = opts.root ?: firstRoot(api.rootFolders()) ?: throw AddFailed(AddFailed.Why.NO_FOLDER, "Radarr has no movies folder yet.")
            val prof = pickProfile(api.qualityProfiles(), opts.profileId, "radarr")
            val id = api.addMovie(lookup, root, prof, true, opts.minAvailability, opts.searchNow)?.optInt("id", 0) ?: 0
            markWanted(t.imdb, id, t.type)
            return id
        } else {
            // A series goes through lookupSeries() and addSeries(): the user may pick which episodes to get.
            val id = addSeries(lookupSeries(t), Monitor.valueOf(DiscoverPrefs.defaultMonitor(ctx)), emptyList(), opts)
            markWanted(t.imdb, id, t.type)
            return id
        }
    }

    /** Sonarr's record for a series (with its seasons), by IMDb id and then by name. */
    fun lookupSeries(t: Title): JSONObject {
        val api = sonarr()
        val byId = try { api.lookup("imdb:" + t.imdb) } catch (_: Throwable) { JSONArray() }
        // Sonarr resolves "imdb:<id>" itself: the first answer is the series.
        pick(byId, t)?.let { return it }
        if (byId.length() > 0) byId.optJSONObject(0)?.let { return it }
        return pick(api.lookup(t.name), t) ?: throw AddFailed(AddFailed.Why.UNKNOWN_TITLE, "Sonarr could not find this series.")
    }

    /**
     * Adds the series and downloads what was chosen. For picked seasons Sonarr is told to monitor nothing, and then
     * exactly those seasons are switched on (its add options would otherwise overwrite the seasons' flags) and searched.
     * Returns the series' id in Sonarr (0 when unknown).
     */
    fun addSeries(lookup: JSONObject, monitor: Monitor, seasons: List<Int>, opts: AddOptions = AddOptions()): Int {
        val api = sonarr()
        val root = opts.root ?: firstRoot(api.rootFolders()) ?: throw AddFailed(AddFailed.Why.NO_FOLDER, "Sonarr has no series folder yet.")
        val prof = pickProfile(api.qualityProfiles(), opts.profileId, "sonarr")
        if (monitor != Monitor.PICKED) {
            val kind = when (monitor) {
                Monitor.LATEST -> "lastSeason"
                Monitor.FUTURE -> "future"
                Monitor.MISSING -> "missing"
                Monitor.FIRST -> "firstSeason"
                else -> "all"
            }
            return api.addSeries(lookup, root, prof, kind, true, "standard", monitor != Monitor.FUTURE && opts.searchNow)?.optInt("id", 0) ?: 0
        }
        val created = api.addSeries(lookup, root, prof, "none", true, "standard", false)
        val id = created.optInt("id", 0)
        if (id <= 0) throw IllegalStateException("Sonarr did not add the series.")
        val arr = created.optJSONArray("seasons") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val se = arr.optJSONObject(i) ?: continue
            se.put("monitored", seasons.contains(se.optInt("seasonNumber", -1)))
        }
        created.put("monitored", true)
        api.putSeries(created)
        if (opts.searchNow) for (n in seasons) api.searchSeason(id, n)
        return id
    }

    /** The profile chosen for this title, else the app's default for the service (Download quality). */
    private fun pickProfile(profiles: JSONArray, chosen: Int, service: String): Int =
        DiscoverQuality.resolve(profiles, if (chosen > 0) chosen else DiscoverQuality.selected(ctx, service))

    /** Profiles and folders the service offers, for the Advanced options of a title. Blocking: call off the main thread. */
    fun choices(type: String): AddChoices {
        val movie = type == "movie"
        val profiles = if (movie) radarr().qualityProfiles() else sonarr().qualityProfiles()
        val roots = if (movie) radarr().rootFolders() else sonarr().rootFolders()
        val list = (0 until profiles.length()).mapNotNull { profiles.optJSONObject(it) }
            .filter { it.optInt("id", 0) > 0 }.map { it.optInt("id") to it.optString("name") }
        val paths = (0 until roots.length()).mapNotNull { roots.optJSONObject(it)?.optString("path")?.ifEmpty { null } }
        val def = try { DiscoverQuality.resolve(profiles, DiscoverQuality.selected(ctx, if (movie) "radarr" else "sonarr")) } catch (_: Throwable) { list.firstOrNull()?.first ?: 0 }
        return AddChoices(list, paths, def)
    }

    /** All Cinemeta knows of one title (cast, trailers, every episode), or null when it has nothing or the network fails. */
    fun about(type: String, imdb: String): JSONObject? = getJson("$cinemeta/meta/$type/$imdb.json")?.optJSONObject("meta")

    /** Trailer and running time from Cinemeta, or null when it has nothing (or the network fails). */
    fun meta(t: Title): TitleMeta? = about(t.type, t.imdb)?.let { TitleMeta(trailerOf(it), it.optString("runtime")) }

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
        c.connectTimeout = 6000
        c.readTimeout = 10000
        c.instanceFollowRedirects = true
        try {
            if (c.responseCode >= 400) null else JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    } catch (_: Throwable) {
        null
    }

    companion object {
        const val CINEMETA = "https://v3-cinemeta.strem.io"
        private const val FRESH_MS = 30 * 60_000L
        private const val MAX_PER_LIST = 24
        private const val LATEST_DAYS = 120
        private const val LATEST_COUNT = 20
        private const val LATEST_CANDIDATES = 60
        private const val CINEMA_DAYS = 300

        /** The YouTube id of the trailer in Cinemeta's answer. */
        fun trailerOf(meta: JSONObject): String? {
            val all = meta.optJSONArray("trailers") ?: return null
            return (0 until all.length()).mapNotNull { all.optJSONObject(it) }
                .firstOrNull { it.optString("type", "Trailer").equals("Trailer", true) && it.optString("source").length == 11 }?.optString("source")
        }

        /** A picture on the web from Radarr's or Sonarr's list, never one of their local, keyed paths, and not in its print size. */
        fun picture(images: JSONArray?, kind: String): String? {
            for (i in 0 until (images?.length() ?: 0)) {
                val im = images?.optJSONObject(i)?.takeIf { it.optString("coverType") == kind } ?: continue
                val url = im.optString("remoteUrl")
                if (url.startsWith("https://")) return url.replace("/t/p/original/", if (kind == "poster") "/t/p/w342/" else "/t/p/w1280/")
            }
            return null
        }

        /** Titles as Radarr and Sonarr describe them in a search. Those without an IMDb id cannot be told apart here. */
        fun parseLookup(type: String, found: JSONArray): List<Title> = (0 until found.length()).mapNotNull { i ->
            val o = found.optJSONObject(i) ?: return@mapNotNull null
            val imdb = o.optString("imdbId").takeIf { it.startsWith("tt") } ?: return@mapNotNull null
            val ratings = o.optJSONObject("ratings")
            val rating = (ratings?.optJSONObject("imdb") ?: ratings?.optJSONObject("tmdb") ?: ratings)?.optDouble("value", 0.0) ?: 0.0
            Title(
                imdb = imdb, type = type, name = o.optString("title"), poster = picture(o.optJSONArray("images"), "poster"),
                background = picture(o.optJSONArray("images"), "fanart"), year = o.optInt("year").takeIf { it > 0 }?.toString().orEmpty(),
                rating = if (rating > 0) "%.1f".format(java.util.Locale.US, rating) else "",
                genres = o.optJSONArray("genres")?.let { g -> (0 until g.length()).map { g.optString(it) } }.orEmpty(), description = o.optString("overview"),
            )
        }.distinctBy { it.imdb }
    }
}
