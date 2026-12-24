package com.medram.aurelserver.gateway

import android.content.Context
import android.os.StatFs
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.discover.AddFailed
import com.medram.aurelserver.discover.AddOptions
import com.medram.aurelserver.discover.DiscoverPrefs
import com.medram.aurelserver.discover.DiscoverRepository
import com.medram.aurelserver.discover.LibItem
import com.medram.aurelserver.discover.Monitor
import com.medram.aurelserver.discover.Title
import com.medram.aurelserver.services.JellyfinLibraryClient
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.services.SonarrApi
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * The gateway's own calls (`<link>/aurel/api/<name>`, or `/aurel/api/<name>` with a Jellyfin token) for the watch page and
 * Aurel Player: titles to ask for (Cinemeta lists, as on the Discover screen), sending a request to Radarr / Sonarr, what is
 * coming, and how the server is doing. Every refusal carries a `reason` the apps put into words of their own.
 */
class GatewayApi(
    private val ctx: Context,
    private val radarr: () -> RadarrApi = { RadarrApi.get(ctx) },
    private val sonarr: () -> SonarrApi = { SonarrApi.get(ctx) },
    private val repo: DiscoverRepository = DiscoverRepository(ctx, radarr, sonarr),
) {
    private class Refused(val status: Int, val reason: String, message: String = reason) : Exception(message)

    @Volatile private var libraryReadAt = 0L

    fun handle(who: Caller, method: String, name: String, query: String, body: String): Pair<Int, String> = try {
        val q = parseQuery(query)
        val b = if (method == "POST" && body.isNotBlank()) JSONObject(body) else JSONObject()
        if (name in ASKING && !who.mayAsk) throw Refused(403, "not_allowed", "This person may not ask for titles.")
        if (name in RULING && !who.admin) throw Refused(403, "not_admin", "Only an administrator may do this.")
        val answer = when (if (name == "info") name else "$method $name") {
            "info" -> JSONObject().put("userId", who.userId).put("userName", who.userName).put("version", AurelGateway.VERSION)
                .put("api", LEVEL).put("request", who.mayAsk).put("manage", who.admin).put("people", GatewayPeople.open(ctx)).put("guest", GatewayPeople.isMade(ctx, who.userId))
            "GET discover" -> discover(q)
            "GET title" -> title(q)
            "GET item" -> JSONObject().put("item", itemOf(imdb(q["imdb"]), true))
            "POST request" -> request(b)
            "GET downloads" -> downloads()
            "GET wanted" -> wanted()
            "POST search" -> search(b)
            "POST another" -> another(b)
            "POST cancel" -> cancel(b)
            "POST forget" -> forget(b)
            "GET releases" -> releases(q)
            "POST grab" -> grab(b)
            "GET status" -> status()
            "POST start" -> start(b)
            "POST person" -> person(who, b)
            else -> throw Refused(404, "unknown_call", "unknown call")
        }
        200 to answer.toString()
    } catch (e: Refused) {
        e.status to error(e.reason, e.message)
    } catch (t: Throwable) {
        502 to error(reason(t), t.message ?: t.javaClass.simpleName)
    }

    private fun error(reason: String, message: String?) = JSONObject().put("error", message.orEmpty()).put("reason", reason).toString()

    private fun reason(t: Throwable): String = when {
        RadarrApi.isOffline(t) || t is SonarrApi.ApiException && t.kind == SonarrApi.ApiException.NOT_RUNNING -> "off"
        t is AddFailed -> if (t.why == AddFailed.Why.NO_FOLDER) "no_folder" else "unknown_title"
        else -> "failed"
    }

    private fun imdb(raw: String?): String = raw?.takeIf { it.matches(IMDB) } ?: throw Refused(400, "bad_id", "bad id")

    private fun type(raw: String?): String = if (raw == "series") "series" else "movie"

    /** What Radarr and Sonarr hold, read again at most once a minute. */
    private fun library(): Map<String, LibItem> {
        val now = System.currentTimeMillis()
        if (now - libraryReadAt > 60_000) {
            repo.refreshLibrary()
            libraryReadAt = now
        }
        return repo.library.items
    }

    // ---- To ask for ----

    /** With `page=1` the lists come in whole pages, each with where the next one starts; without it, what fits a shelf. */
    private fun discover(q: Map<String, String>): JSONObject {
        val type = type(q["type"])
        val search = q["search"]?.trim().orEmpty()
        val skip = q["skip"]?.toIntOrNull() ?: 0
        val out = JSONObject()
        val here = library()
        val list = when {
            search.isNotEmpty() -> repo.search(type, search)
            q["list"] == "latest" && type == "movie" -> repo.latestReleases()
            else -> {
                val catalog = q["list"]?.takeIf { it in setOf("top", "imdbRating", "year") } ?: "top"
                val extra = q["genre"]?.takeIf { it.isNotBlank() }?.let { "genre=" + java.net.URLEncoder.encode(it, "UTF-8") }
                if (skip > 0 || q["page"] == "1") {
                    val page = repo.catalogPage(type, catalog, extra, skip) ?: throw Refused(502, "no_internet", "The lists cannot be read now.")
                    if (page.rawCount > 0) out.put("next", skip + page.rawCount)
                    page.titles
                } else repo.catalog(type, catalog, extra)
            }
        }
        return out.put("items", JSONArray(list.map { GatewayTitles.brief(it, here[it.imdb]) }))
    }

    private fun title(q: Map<String, String>): JSONObject {
        val imdb = imdb(q["imdb"])
        val type = type(q["type"])
        val here = library()[imdb]
        // Each of these can take seconds, so they are asked at once.
        val about = later { repo.about(type, imdb) }
        val own = later {
            if (type == "movie") if (here != null && here.id > 0) radarr().movie(here.id) else radarr().lookup("imdb:$imdb").optJSONObject(0)
            else if (here != null && here.id > 0) sonarr().series(here.id) else sonarr().lookup("imdb:$imdb").optJSONObject(0)
        }
        val item = later { itemOf(imdb, here != null) }
        val meta = about.within(12)
        val record = own.within(20)
        if (meta == null && record == null) throw Refused(502, "no_internet", "Nothing is known about this title now.")
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        return GatewayTitles.details(type, imdb, meta, record, here, today).put("item", item.within(8).orEmpty())
    }

    /**
     * Asks for a title, for more of one that is here in part, or again for one nobody waited for any more. With `quiet` nothing
     * is searched for: somebody is about to pick a release by hand.
     */
    private fun request(b: JSONObject): JSONObject {
        val imdb = imdb(b.optString("imdb"))
        val type = type(b.optString("type"))
        val picked = b.optJSONArray("seasons")?.let { a -> (0 until a.length()).map { a.optInt(it) }.filter { it > 0 } }.orEmpty()
        val what = if (picked.isNotEmpty()) Monitor.PICKED else when (b.optString("what")) {
            "all" -> Monitor.ALL
            "latest" -> Monitor.LATEST
            "first" -> Monitor.FIRST
            "future" -> Monitor.FUTURE
            else -> Monitor.valueOf(DiscoverPrefs.defaultMonitor(ctx))
        }
        val quiet = b.optBoolean("quiet")
        val how = AddOptions(searchNow = !quiet)
        val t = Title(imdb = imdb, type = type, name = b.optString("name"), poster = null, background = null,
            year = b.optString("year"), rating = "", genres = emptyList(), description = "")
        val known = library()[imdb]?.id ?: 0
        val id = when {
            known > 0 && type == "movie" -> known.also {
                val movie = radarr().movie(it)
                if (movie.optBoolean("hasFile")) return done().put("id", it).put("state", "available")
                if (!movie.optBoolean("monitored")) radarr().putMovie(movie.put("monitored", true))
                if (!quiet) radarr().searchMovie(it)
            }
            known > 0 -> known.also { more(it, what, picked, !quiet) }
            type == "movie" -> repo.add(t, how)
            else -> repo.addSeries(repo.lookupSeries(t), what, picked, how)
        }
        repo.markWanted(imdb, id, type)
        // How much of it is here is known again only after the next look.
        if (known > 0) libraryReadAt = 0
        return done().put("id", id).put("state", "wanted")
    }

    /** More seasons of a series Sonarr already has. */
    private fun more(id: Int, what: Monitor, picked: List<Int>, search: Boolean) {
        val api = sonarr()
        val series = api.series(id)
        val seasons = series.optJSONArray("seasons") ?: JSONArray()
        val all = (0 until seasons.length()).mapNotNull { seasons.optJSONObject(it) }.filter { it.optInt("seasonNumber") > 0 }
        val numbers = all.map { it.optInt("seasonNumber") }
        val wanted = when (what) {
            Monitor.PICKED -> picked
            Monitor.LATEST -> listOfNotNull(numbers.maxOrNull())
            Monitor.FIRST -> listOfNotNull(numbers.minOrNull())
            Monitor.FUTURE -> emptyList()
            else -> numbers
        }
        all.filter { it.optInt("seasonNumber") in wanted }.forEach { it.put("monitored", true) }
        if (what == Monitor.ALL || what == Monitor.FUTURE) series.put("monitorNewItems", "all")
        api.putSeries(series.put("monitored", true))
        if (!search) return
        if (what != Monitor.FUTURE && wanted.size == numbers.size) api.searchSeries(id) else wanted.forEach { api.searchSeason(id, it) }
    }

    // ---- What is coming ----

    private fun downloads(): JSONObject {
        val items = JSONArray()
        val errors = JSONArray()
        for (service in listOf("radarr", "sonarr")) {
            try {
                GatewayTitles.queue(records(service), service).forEach { items.put(it) }
            } catch (_: Throwable) {
                errors.put(service)
            }
        }
        return JSONObject().put("items", items).put("unavailable", errors)
    }

    private fun records(service: String): JSONArray? =
        (if (service == "radarr") radarr().queue(1, 200) else sonarr().queue(1, 200)).optJSONArray("records")

    private fun wanted(): JSONObject {
        val errors = JSONArray()
        fun <T> ask(service: String, block: () -> T): T? = try { block() } catch (_: Throwable) { errors.put(service); null }
        val films = later { ask("radarr") { radarr().movies() } }
        val shows = later { ask("sonarr") { sonarr().series() } }
        return JSONObject().put("items", GatewayTitles.wanted(films.within(60), shows.within(60))).put("unavailable", errors)
    }

    private fun held(b: JSONObject): LibItem = library()[imdb(b.optString("imdb"))]?.takeIf { it.id > 0 } ?: throw Refused(404, "gone", "This title is not asked for.")

    /** Looks again for a title that was not found so far. */
    private fun search(b: JSONObject): JSONObject {
        val here = held(b)
        if (here.type == "series") sonarr().searchSeries(here.id) else radarr().searchMovie(here.id)
        return done()
    }

    /** Every release the search sites have of a title now, for somebody to pick one. For a series: of a season, or of one episode of it. */
    private fun releases(q: Map<String, String>): JSONObject {
        val here = held(JSONObject().put("imdb", q["imdb"].orEmpty()))
        val list = if (here.type != "series") radarr().releasesForMovie(here.id) else {
            val season = q["season"]?.toIntOrNull() ?: throw Refused(400, "bad_id", "no season")
            val episode = q["episode"]?.toIntOrNull()
            if (episode == null) sonarr().releasesForSeason(here.id, season) else {
                val all = sonarr().episodes(here.id)
                val one = (0 until all.length()).mapNotNull { all.optJSONObject(it) }.find { it.optInt("seasonNumber") == season && it.optInt("episodeNumber") == episode }
                sonarr().releasesForEpisode(one?.optInt("id") ?: throw Refused(404, "gone", "There is no such episode."))
            }
        }
        return JSONObject().put("items", GatewayTitles.releases(list))
    }

    /** Downloads the release that was picked, whatever the quality settings say. It has to be one of the last half hour's search. */
    private fun grab(b: JSONObject): JSONObject {
        val here = held(b)
        if (b.optString("guid").isEmpty()) throw Refused(400, "bad_id", "no release")
        if (here.type == "series") sonarr().grabRelease(b) else radarr().grabRelease(b)
        return done()
    }

    /** The records of the download the entry [b] names: one for a film, one for each episode of a season. */
    private fun download(b: JSONObject): Pair<String, List<JSONObject>> {
        val service = b.optString("service").takeIf { it == "radarr" || it == "sonarr" } ?: throw Refused(400, "bad_id", "bad service")
        val all = records(service).let { a -> (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it) } }
        val one = all.find { it.optInt("id") == b.optInt("id") } ?: throw Refused(404, "gone", "This download has ended.")
        val hash = one.optString("downloadId")
        return service to if (hash.isEmpty()) listOf(one) else all.filter { it.optString("downloadId") == hash }
    }

    /** Another copy instead of a download that hangs: this one is never taken again, and the search starts anew. */
    private fun another(b: JSONObject): JSONObject {
        val (service, parts) = download(b)
        val id = parts.first().optInt("id")
        if (service == "radarr") radarr().removeQueueItem(id, removeFromClient = true, blocklist = true)
        else sonarr().removeQueueItem(id, removeFromClient = true, blocklist = true, skipRedownload = false)
        return done()
    }

    /** Ends a download, and nobody waits for it any more: it would come back by itself otherwise. */
    private fun cancel(b: JSONObject): JSONObject {
        val (service, parts) = download(b)
        val one = parts.first()
        if (service == "radarr") {
            val movie = one.optInt("movieId").takeIf { it > 0 }?.let { radarr().movie(it) }
            if (movie != null && !movie.optBoolean("hasFile")) radarr().putMovie(movie.put("monitored", false))
            radarr().removeQueueItem(one.optInt("id"), removeFromClient = true, blocklist = false)
        } else {
            val episodes = parts.map { it.optInt("episodeId") }.filter { it > 0 }
            if (episodes.isNotEmpty()) sonarr().monitorEpisodes(episodes.toIntArray(), false)
            sonarr().removeQueueItem(one.optInt("id"), removeFromClient = true, blocklist = false, skipRedownload = true)
        }
        libraryReadAt = 0
        return done()
    }

    /** Takes a request back. A title of which something is here stays, it is only not looked for any more. */
    private fun forget(b: JSONObject): JSONObject {
        val here = held(b)
        if (here.type == "series") {
            val series = sonarr().series(here.id)
            if ((series.optJSONObject("statistics")?.optInt("episodeFileCount") ?: 0) == 0) sonarr().deleteSeries(here.id, false)
            else sonarr().putSeries(series.put("monitored", false))
        } else {
            val movie = radarr().movie(here.id)
            if (movie.optBoolean("hasFile")) radarr().putMovie(movie.put("monitored", false)) else radarr().deleteMovie(here.id, false, false)
        }
        libraryReadAt = 0
        return done()
    }

    // ---- The server ----

    private fun status(): JSONObject {
        val services = JSONArray()
        MediaServiceManager.getInstance(ctx).allServices.filter { it.id in SHOWN && it.isInstalled }.sortedBy { SHOWN.indexOf(it.id) }.forEach {
            services.put(JSONObject().put("id", it.id).put("state", if (it.isRunning) "on" else if (it.isStarting) "starting" else "off"))
        }
        val out = JSONObject().put("services", services).put("version", AurelGateway.VERSION)
        runCatching {
            val disk = StatFs(MediaStorageManager.getInstance(ctx).mediaRoot.path)
            out.put("free", disk.availableBytes).put("total", disk.totalBytes)
        }
        return out
    }

    private fun start(b: JSONObject): JSONObject {
        val id = b.optString("service").takeIf { it in SHOWN } ?: throw Refused(400, "bad_id", "bad service")
        MediaServiceManager.getInstance(ctx).startService(id, ctx)
        return done()
    }

    // ---- People ----

    /** Somebody who came in as another person goes on as one of their own, with a history of their own. */
    private fun person(who: Caller, b: JSONObject): JSONObject {
        if (!GatewayPeople.open(ctx)) throw Refused(403, "not_allowed", "The owner adds people.")
        val link = try {
            GatewayPeople.add(ctx, b.optString("name"), who.userId)
        } catch (e: GatewayPeople.Failed) {
            throw Refused(if (e.reason == "off") 503 else 400, e.reason)
        }
        return JSONObject().put("key", link.key).put("user", link.userName).put("port", AurelGateway.PORT)
    }

    // ---- The library ----

    @Volatile private var items: Map<String, String> = emptyMap()
    @Volatile private var itemsReadAt = 0L

    /**
     * The Jellyfin id of a film or series, empty when it is not in the library (yet). The whole list has to be read for it,
     * so that happens again soon only for a title that is [likely] there.
     */
    private fun itemOf(imdb: String, likely: Boolean): String {
        val age = System.currentTimeMillis() - itemsReadAt
        items[imdb]?.takeIf { age < 60 * 60_000L }?.let { return it }
        if (age > if (likely) 20_000 else 15 * 60_000) {
            items = JellyfinLibraryClient.byImdb(ctx)
            itemsReadAt = System.currentTimeMillis()
        }
        return items[imdb].orEmpty()
    }

    private fun done() = JSONObject().put("ok", true)

    private fun <T> later(block: () -> T): Future<T> = pool.submit<T> { block() }

    private fun <T> Future<T>.within(seconds: Long): T? = runCatching { get(seconds, TimeUnit.SECONDS) }.getOrElse { cancel(true); null }

    companion object {
        /** Rises when calls are added. The first level (5.1.01) had info, discover, request and downloads; the third added person,
         *  the fourth releases, grab and quiet requests. */
        const val LEVEL = 4

        private val IMDB = Regex("tt\\d{4,10}")
        private val ASKING = setOf("discover", "title", "request", "search", "wanted")
        private val RULING = setOf("another", "cancel", "forget", "status", "start", "releases", "grab")

        /** The services a viewer may care about, in the order they are shown. */
        private val SHOWN = listOf("radarr", "sonarr", "prowlarr", "transmission")

        private val pool = Executors.newCachedThreadPool { r -> Thread(r, "aurel-gateway-api").apply { isDaemon = true } }

        fun parseQuery(query: String): Map<String, String> = query.split('&').filter { it.contains('=') }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
    }
}
