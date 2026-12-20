package com.medram.aurelserver

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.ui.ArrPage
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.dot
import com.medram.aurelserver.ui.page.Act
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.page.Cell
import com.medram.aurelserver.ui.page.IconAct
import com.medram.aurelserver.ui.page.Tag
import com.medram.aurelserver.ui.page.Toolbar
import com.termux.R
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TreeMap

/**
 * "Radarr" screen: movies (search, filter, sort, list or grid; a movie page with monitoring, automatic / interactive
 * search, refresh, rescan, file and movie deletion), and from "More": calendar, live queue, history, wanted
 * (missing / cutoff unmet) and system status. Movies are added in Discover.
 */
class RadarrTabView(activity: Activity) : ArrPage<RadarrApi>(
    activity, arrayOf("Movies", "Calendar", "Queue", "History", "Wanted", "System"),
    "Radarr", "radarr", S_QUEUE, primaryCount = 1,
) {

    private companion object {
        const val S_MOVIES = 0
        const val S_CALENDAR = 1
        const val S_QUEUE = 2
        const val S_HISTORY = 3
        const val S_WANTED = 4
        const val S_SYSTEM = 5
        val FILTERS = listOf("All", "Monitored", "Missing", "Downloaded")
        val SORTS = listOf("Title", "Recently added", "Year", "Size on disk")
        val AVAIL_LABELS = listOf("Announced", "In cinemas", "Released")
        val AVAIL_VALUES = listOf("announced", "inCinemas", "released")
        const val PREFS = "radarr_tab"
    }

    private var detailId = 0
    private var filterMode = 0
    private var sortMode = 0
    private var wantedCutoff = false
    private var query = ""
    private var movies: JSONArray? = null
    private var version: String? = null
    private var versionLoading = false
    private var grid = false

    init {
        sortMode = prefs().getInt("sort", 0).coerceIn(0, SORTS.size - 1)
        grid = prefs().getBoolean("grid", false)
    }

    override fun sectionIcon(i: Int): Int = when (i) {
        S_CALENDAR -> R.drawable.ic_calendar
        S_QUEUE -> R.drawable.ic_downloads
        S_HISTORY -> R.drawable.ic_history
        S_WANTED -> R.drawable.ic_warning
        else -> R.drawable.ic_settings
    }

    override fun api(): RadarrApi = RadarrApi.get(act)
    override fun isOffline(t: Throwable) = RadarrApi.isOffline(t)
    override fun isPortOpen() = RadarrApi.isPortOpen()
    override fun loadImage(api: RadarrApi, url: String, px: Int): Bitmap? = api.loadPoster(url, px)
    override fun command(api: RadarrApi, name: String) = api.simpleCommand(name)
    override fun inDetail() = detailId > 0

    override fun errorText(t: Throwable): String =
        if (t is org.json.JSONException) F.tr("Radarr sent an unexpected answer.") else super.errorText(t)

    override fun onLeaveSection() {
        page = 1
        detailId = 0
    }

    override fun onBack(): Boolean {
        if (detailId > 0) {
            detailId = 0
            refresh()
            return true
        }
        if ((section == S_WANTED || section == S_HISTORY) && page > 1) {
            goPage(page - 1)
            return true
        }
        if (section != S_MOVIES) {
            go(S_MOVIES)
            return true
        }
        return false
    }

    override fun refresh() {
        gen++
        loadVersionOnce()
        if (detailId > 0) {
            loadDetail()
        } else when (section) {
            S_CALENDAR -> loadCalendar()
            S_QUEUE -> loadQueue(false)
            S_HISTORY -> loadHistory()
            S_WANTED -> loadWanted()
            S_SYSTEM -> loadSystem()
            else -> loadMovies()
        }
        syncTicker()
    }

    private fun prefs() = act.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun onVersion(v: String) {
        version = v
    }

    private fun loadVersionOnce() {
        if (version != null || versionLoading) return
        versionLoading = true
        async({ api -> api.status() }, { versionLoading = false }) { st ->
            versionLoading = false
            str(st, "version").takeIf { it.isNotEmpty() }?.let { onVersion(it) }
        }
    }

    private fun openMovie(id: Int) {
        if (id <= 0) return
        detailId = id
        refresh()
    }

    /** Shows a movie page; the host switches to this tab next and its refresh loads it (Discover after adding). */
    fun showMovie(id: Int) {
        if (id <= 0) return
        section = S_MOVIES
        page = 1
        movies = null
        detailId = id
    }

    override fun openItem(id: Int) {
        section = S_MOVIES
        openMovie(id)
    }

    // ================================================================== movies list

    private fun loadMovies() {
        val g = gen
        if (movies != null) renderMovies() else showLoading("Loading movies…")
        async({ api -> api.movies() }, { t ->
            if (g != gen) return@async
            if (movies == null || isOffline(t)) {
                movies = null
                showFailure(t, "Could not load Radarr")
            } else toast(errorText(t))
        }) { arr ->
            if (g != gen) return@async
            movies = arr
            renderMovies()
        }
    }

    private fun matches(m: JSONObject, f: Int): Boolean {
        val mon = m.optBoolean("monitored")
        val has = m.optBoolean("hasFile")
        return when (f) {
            1 -> mon
            2 -> mon && !has
            3 -> has
            else -> true
        }
    }

    private fun sizeOf(m: JSONObject): Long =
        m.optJSONObject("movieFile")?.optLong("size")?.takeIf { it > 0 } ?: m.optLong("sizeOnDisk")

    private fun renderMovies() {
        if (section != S_MOVIES || detailId > 0) return
        val all = objects(movies ?: return)
        val f = query.trim().lowercase(Locale.ROOT)
        val list = all.filter { m ->
            matches(m, filterMode) && (f.isEmpty() ||
                "${m.optString("title")} ${m.optString("originalTitle")} ${m.optInt("year")}".lowercase(Locale.ROOT).contains(f))
        }.toMutableList()
        val byTitle = Comparator<JSONObject> { a, b -> sortKey(a).compareTo(sortKey(b), true) }
        list.sortWith(when (sortMode) {
            1 -> compareByDescending<JSONObject> { F.parseIso(str(it, "added")) }.then(byTitle)
            2 -> compareByDescending<JSONObject> { it.optInt("year") }.then(byTitle)
            3 -> compareByDescending<JSONObject> { sizeOf(it) }.then(byTitle)
            else -> byTitle
        })

        var have = 0
        var missing = 0
        var size = 0L
        for (m in all) {
            if (m.optBoolean("hasFile")) have++ else if (m.optBoolean("monitored")) missing++
            size += sizeOf(m)
        }
        val summary = if (all.isEmpty()) null else Block.Summary(R.drawable.ic_service_radarr,
            num("$have / ${all.size}"), if (size > 0) num(F.size(size)) else null,
            dot(F.tf("{0} movies", all.size), F.tf("{0} missing", missing), version?.let { "v$it" }))

        val toolbar = Toolbar("Search your movies", query, { query = it; renderMovies() },
            icons = listOf(
                IconAct(R.drawable.ic_sort, "Sort by") {
                    choose("Sort by", SORTS, sortMode) {
                        sortMode = it
                        prefs().edit().putInt("sort", it).apply()
                        renderMovies()
                    }
                },
                IconAct(if (grid) R.drawable.ic_view_list else R.drawable.ic_view_grid, if (grid) "List view" else "Grid view") {
                    grid = !grid
                    prefs().edit().putBoolean("grid", grid).apply()
                    renderMovies()
                },
            ),
            filters = FILTERS, filter = filterMode, onFilter = { filterMode = it; renderMovies() })

        val blocks = ArrayList<Block>()
        when {
            all.isEmpty() -> blocks.add(Block.Empty("No movies yet", "Find a movie in Discover and add it.", R.drawable.ic_service_radarr,
                Act("Open Discover") { openDiscover?.run() }))
            list.isEmpty() -> blocks.add(Block.Empty("No matches", "Try another search or filter.", R.drawable.ic_search))
            else -> {
                blocks.add(Block.Label((if (list.size == all.size) F.tf("{0} movies", all.size) else F.tf("{0} of {1} movies", list.size, all.size))
                    + " · " + F.tr(SORTS[sortMode])))
                if (grid) blocks.add(Block.Grid(list.map { movieCell(it) }))
                else list.forEach { blocks.add(movieItem(it)) }
            }
        }
        show(blocks, summary, toolbar, key = "movies-$filterMode-$sortMode-$grid")
    }

    private fun sortKey(m: JSONObject) = str(m, "sortTitle").ifEmpty { m.optString("title", "") }

    private fun titleYear(m: JSONObject?): String {
        if (m == null) return "?"
        val y = m.optInt("year")
        return m.optString("title", "?") + if (y > 0) " ($y)" else ""
    }

    private fun movieCell(m: JSONObject): Cell {
        val tag = if (!m.optBoolean("hasFile") && m.optBoolean("monitored") && m.optBoolean("isAvailable", true))
            Tag("Missing", AppTheme.warning()) else null
        val sub = dot(if (m.optInt("year") > 0) m.optInt("year").toString() else "", F.runtime(m.optInt("runtime")))
        return Cell(m.optString("title", "?"), sub, poster(m), tag) { openMovie(m.optInt("id")) }
    }

    private fun movieItem(m: JSONObject): Block.Item {
        val id = m.optInt("id")
        return Block.Item(titleYear(m), subtitle = F.runtime(m.optInt("runtime")), meta = movieMeta(m), tag = movieTag(m),
            poster = poster(m), posterW = 44, onClick = { openMovie(id) }, key = "m$id")
    }

    private fun movieMeta(m: JSONObject): String {
        if (m.optBoolean("hasFile")) {
            val size = sizeOf(m)
            return dot(qualityName(m.optJSONObject("movieFile")), if (size > 0) num(F.size(size)) else "")
        }
        return dot(str(m, "studio"), F.tr(statusLabel(str(m, "status"))))
    }

    private fun movieTag(m: JSONObject): Tag = when {
        m.optBoolean("hasFile") -> Tag("Downloaded", AppTheme.success())
        !m.optBoolean("monitored") -> Tag("Unmonitored", AppTheme.textMuted())
        m.optBoolean("isAvailable", true) -> Tag("Missing", AppTheme.warning())
        else -> Tag("Not released", AppTheme.textMuted())
    }

    private fun statusLabel(s: String) = when (s) {
        "tba", "TBA" -> "TBA"
        "announced" -> "Announced"
        "inCinemas" -> "In cinemas"
        "released" -> "Released"
        "deleted" -> "Removed from TMDb"
        else -> F.capitalize(s)
    }

    private fun availabilityLabel(s: String) = AVAIL_VALUES.indexOf(s).let { if (it >= 0) AVAIL_LABELS[it] else statusLabel(s) }

    // ================================================================== movie detail

    private fun loadDetail() {
        val g = gen
        val id = detailId
        show(listOf(Block.Loading("Loading movie…")), back = "Movies", key = "d$id")
        async({ api ->
            val pack = JSONObject()
            pack.put("movie", api.movie(id))
            try { pack.put("profiles", api.qualityProfiles()) } catch (ignored: Throwable) {}
            pack
        }, { t ->
            if (g != gen || detailId != id) return@async
            if (RadarrApi.statusOf(t) == 404) {
                detailId = 0
                movies = null
                toast("This movie is no longer in Radarr.")
                refresh()
            } else show(listOf(failureBlock(t, "Could not load the movie")), back = "Movies", key = "d$id")
        }) { pack ->
            if (g == gen && detailId == id) renderDetail(pack.optJSONObject("movie"), pack.optJSONArray("profiles"))
        }
    }

    private fun renderDetail(movie: JSONObject?, profiles: JSONArray?) {
        if (movie == null || movie.optInt("id") <= 0) {
            show(listOf(Block.Empty("Movie not found", "It may have been removed from Radarr.")), back = "Movies", key = "d$detailId")
            return
        }
        val id = movie.optInt("id")
        val title = titleYear(movie)
        val blocks = ArrayList<Block>()
        val tmdb = movie.optJSONObject("ratings")?.optJSONObject("tmdb")
        val rating = if (tmdb != null && tmdb.optDouble("value", 0.0) > 0) String.format(Locale.US, "TMDb %.1f", tmdb.optDouble("value")) else ""
        blocks.add(Block.Hero(poster(movie), title,
            dot(F.runtime(movie.optInt("runtime")), str(movie, "certification"), str(movie, "studio"), rating),
            listOf(movieTag(movie)), str(movie, "overview").ifEmpty { null }))

        blocks.add(Block.Panel(null, listOf(
            Block.Buttons(listOf(
                Act("Automatic search", PillStyle.PRIMARY, R.drawable.ic_search, key = "msearch-$id") {
                    action("msearch-$id", "Search started. Radarr grabs the best release it finds.") { api -> api.searchMovie(id) }
                },
                Act("Manual search", PillStyle.OUTLINE) { if (!debounce()) showReleases(title, preview(movie)) { api -> api.releasesForMovie(id) } },
                Act("Refresh", PillStyle.OUTLINE, key = "mref-$id") {
                    action("mref-$id", "Refreshing metadata…", { movies = null }) { api -> api.refreshMovie(id) }
                },
                Act("Rescan", PillStyle.OUTLINE, key = "mscan-$id") {
                    action("mscan-$id", "Rescanning the movie folder…", { movies = null }) { api -> api.rescanMovie(id) }
                },
                Act("Delete", PillStyle.DANGER, R.drawable.ic_trash) { if (!debounce()) confirmDeleteMovie(movie) },
            )),
            monitorToggle("Monitored", "Radarr searches for monitored movies and upgrades them automatically.", movie.optBoolean("monitored"),
                { api, on -> api.putMovie(copyWith(movie, "monitored", on)) }) { on ->
                movie.put("monitored", on)
                movies = null
                toast(if (on) "Monitoring on" else "Monitoring off")
            },
        )))

        val file = movie.optJSONObject("movieFile")
        val fileRows = ArrayList<Block>()
        if (movie.optBoolean("hasFile") && file != null) {
            fileRows.add(Block.KV("Quality", qualityName(file)))
            fileRows.add(Block.KV("Size", F.size(file.optLong("size")), mono = true))
            file.optJSONObject("mediaInfo")?.let { mi ->
                val video = dot(str(mi, "videoCodec"), str(mi, "resolution"), str(mi, "videoDynamicRangeType"))
                val audio = dot(str(mi, "audioCodec"), str(mi, "audioChannels"), str(mi, "audioLanguages"))
                val subs = str(mi, "subtitles")
                if (video.isNotEmpty()) fileRows.add(Block.KV("Video", video))
                if (audio.isNotEmpty()) fileRows.add(Block.KV("Audio", audio))
                if (subs.isNotEmpty()) fileRows.add(Block.KV("Subtitles", subs))
            }
            val added = F.dateTime(str(file, "dateAdded"))
            if (added.isNotEmpty()) fileRows.add(Block.KV("Added", added))
            val rel = str(file, "relativePath")
            if (rel.isNotEmpty()) fileRows.add(Block.Body(rel, mono = true, small = true))
            val fileId = file.optInt("id")
            fileRows.add(Block.Buttons(listOf(Act("Delete file", PillStyle.DANGER, key = "mfdel-$fileId") {
                confirm("Delete file?",
                    "The downloaded file is deleted from disk. The movie stays in Radarr and can be downloaded again.", "Delete file", true) {
                    action("mfdel-$fileId", "File deleted", {
                        movies = null
                        refresh()
                    }) { api -> api.deleteMovieFile(fileId) }
                }
            })))
        } else {
            fileRows.add(Block.Body(if (movie.optBoolean("isAvailable", true)) "No file yet. Use Search to look for a release."
            else "No file yet. The movie is not available for download yet.", translate = true))
        }
        blocks.add(Block.Panel("File", fileRows))

        val pid = movie.optInt("qualityProfileId")
        val profName = objects(profiles).firstOrNull { it.optInt("id") == pid }?.optString("name") ?: ""
        val details = arrayListOf<Block>(
            Block.KV("Status", F.tr(statusLabel(str(movie, "status")))),
            Block.KV("Quality profile", profName.ifEmpty { if (pid > 0) "#$pid" else "" }),
            Block.KV("Minimum availability", F.tr(availabilityLabel(str(movie, "minimumAvailability")))),
        )
        for ((label, key) in listOf("In cinemas" to "inCinemas", "Digital release" to "digitalRelease", "Physical release" to "physicalRelease")) {
            val d = F.day(str(movie, key))
            if (d.isNotEmpty()) details.add(Block.KV(label, d))
        }
        val addedM = F.dateTime(str(movie, "added"))
        if (addedM.isNotEmpty()) details.add(Block.KV("Added to Radarr", addedM))
        val path = str(movie, "path")
        if (path.isNotEmpty()) details.add(Block.KV("Path", path, mono = true))
        blocks.add(Block.Panel("Details", details))
        show(blocks, back = "Movies", key = "d$id")
    }

    private fun confirmDeleteMovie(movie: JSONObject) {
        val s = Sheet("Delete movie?", titleYear(movie))
        val files = mutableStateOf(false)
        val excl = mutableStateOf(false)
        s.blocks = listOf(
            Block.Body("The movie is removed from Radarr.", translate = true),
            Block.Toggle("Also delete the files", "Removes the movie folder from disk.", files),
            Block.Toggle("Don't add it again", "Adds an import list exclusion so lists cannot re-add it.", excl),
        )
        val id = movie.optInt("id")
        s.confirmButtons("Delete", destructive = true, key = "mdel-$id") {
            action("mdel-$id", "Movie deleted", {
                s.dismiss()
                movies = null
                detailId = 0
                refresh()
            }, slow = true) { api -> api.deleteMovie(id, files.value, excl.value) }
        }
        s.show()
    }

    // ================================================================== calendar

    private fun loadCalendar() {
        val g = gen
        showLoading("Loading calendar…")
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val c = Calendar.getInstance()
        c.add(Calendar.DAY_OF_YEAR, -7)
        val start = f.format(c.time)
        c.add(Calendar.DAY_OF_YEAR, 7 + 60)
        val end = f.format(c.time)
        async({ api -> api.calendar(start, end) }, { t -> if (g == gen) showFailure(t, "Could not load the calendar") }) { arr ->
            if (g != gen) return@async
            val byDay = TreeMap<String, MutableList<Pair<JSONObject, String>>>()
            val keys = listOf("inCinemas" to "In cinemas", "digitalRelease" to "Digital release", "physicalRelease" to "Physical release")
            for (m in objects(arr)) for ((k, kind) in keys) {
                val iso = str(m, k)
                if (iso.length < 10) continue
                val day = iso.substring(0, 10)
                if (day < start || day > end) continue
                byDay.getOrPut(day) { ArrayList() }.add(m to kind)
            }
            if (byDay.isEmpty()) {
                showEmpty("Nothing scheduled", "No monitored movie is released between last week and the next two months.", R.drawable.ic_calendar)
                return@async
            }
            val blocks = ArrayList<Block>()
            val today = f.format(Date())
            for ((day, items) in byDay) {
                val isToday = day == today
                blocks.add(Block.Label(if (isToday) F.tf("Today · {0}", F.day(day)) else F.day(day), accent = isToday))
                items.forEach { (m, kind) ->
                    val mid = m.optInt("id")
                    blocks.add(Block.Item(titleYear(m), subtitle = dot(F.tr(kind), F.runtime(m.optInt("runtime"))), tag = movieTag(m),
                        poster = poster(m), posterW = 36, onClick = if (mid > 0) ({ openItem(mid) }) else null))
                }
            }
            show(blocks)
        }
    }

    // ================================================================== queue / history hooks

    override fun fetchQueue(api: RadarrApi): JSONObject = api.queue(1, 100)
    override fun queueTitle(r: JSONObject) = r.optJSONObject("movie")?.let { titleYear(it) } ?: str(r, "title")
    override fun queueSubtitle(r: JSONObject) = qualityName(r)

    override fun showRemoveQueue(id: Int, title: String) {
        val s = Sheet("Remove from queue?", title)
        val client = mutableStateOf(true)
        val block = mutableStateOf(false)
        s.blocks = listOf(
            Block.Toggle("Remove from the download client", "Also deletes the torrent and its data in the download client.", client),
            Block.Toggle("Block this release", "Adds it to the blocklist so Radarr does not grab it again.", block),
        )
        s.confirmButtons("Remove", destructive = true, key = "qrm-$id") {
            action("qrm-$id", "Removed from the queue", {
                s.dismiss()
                if (section == S_QUEUE) loadQueue(true)
            }) { api -> api.removeQueueItem(id, client.value, block.value) }
        }
        s.show()
    }

    override fun fetchHistory(api: RadarrApi, page: Int): JSONObject = api.history(page, PAGE_SIZE)
    override fun historyTitle(r: JSONObject) = r.optJSONObject("movie")?.let { titleYear(it) } ?: str(r, "sourceTitle")
    override fun historyMeta(r: JSONObject) = ""
    override fun historyItemId(r: JSONObject) = r.optJSONObject("movie")?.optInt("id") ?: r.optInt("movieId")

    override fun grab(api: RadarrApi, release: JSONObject) = api.grabRelease(release)
    override fun push(api: RadarrApi, release: JSONObject) = api.pushRelease(release)

    /** The text each Prowlarr site is asked for while Radarr searches: title and year. */
    private fun preview(m: JSONObject): ArrPage.Preview? {
        val t = m.optString("title", "")
        if (t.isEmpty()) return null
        val y = m.optInt("year")
        return ArrPage.Preview(if (y > 0) "$t $y" else t, intArrayOf(2000))
    }

    // ================================================================== wanted

    private fun loadWanted() {
        val g = gen
        val pg = page
        val cutoff = wantedCutoff
        showLoading("Loading wanted movies…")
        async({ api ->
            try {
                if (cutoff) api.wantedCutoff(pg, PAGE_SIZE) else api.wantedMissing(pg, PAGE_SIZE)
            } catch (e: RadarrApi.ApiException) {
                // Older Radarr builds have no /wanted endpoints: compute the same list from the library.
                if (e.status == 404) api.wantedFromLibrary(cutoff, pg, PAGE_SIZE) else throw e
            }
        }, { t -> if (g == gen) showFailure(t, "Could not load wanted movies") }) { o ->
            if (g == gen) renderWanted(o, pg, cutoff)
        }
    }

    private fun renderWanted(o: JSONObject, pg: Int, cutoff: Boolean) {
        val blocks = ArrayList<Block>()
        val total = o.optInt("totalRecords")
        blocks.add(Block.Segments(listOf("Missing", "Cutoff unmet"), if (wantedCutoff) 1 else 0) {
            wantedCutoff = it == 1
            page = 1
            refresh()
        })
        blocks.add(Block.Label(F.tf("{0} movies", total), action = if (total > 0) Act("Search all", key = "wall") {
            confirm("Search all?", if (cutoff) "Radarr searches for an upgrade for every monitored movie below its quality cutoff."
            else "Radarr searches for every monitored missing movie. This can send many requests to your indexers.", "Search all") {
                action("wall", "Search started") { api -> if (cutoff) api.searchCutoffUnmet() else api.searchMissing() }
            }
        } else null))
        val recs = objects(o.optJSONArray("records"))
        if (recs.isEmpty()) {
            blocks.add(Block.Empty(if (cutoff) "Nothing below cutoff" else "Nothing missing",
                if (cutoff) "Every monitored movie meets its quality cutoff." else "Every monitored, available movie has a file.",
                R.drawable.ic_check_all))
        } else {
            recs.forEach { blocks.add(wantedItem(it, cutoff)) }
            blocks.add(Block.Pager(pg, total, PAGE_SIZE) { goPage(it) })
        }
        show(blocks, key = "w$cutoff$pg")
    }

    private fun wantedItem(m: JSONObject, cutoff: Boolean): Block.Item {
        val dig = F.day(str(m, "digitalRelease"))
        val phys = F.day(str(m, "physicalRelease"))
        val cin = F.day(str(m, "inCinemas"))
        val whenS = when {
            dig.isNotEmpty() -> F.tf("Digital {0}", dig)
            phys.isNotEmpty() -> F.tf("Physical {0}", phys)
            cin.isNotEmpty() -> F.tf("In cinemas {0}", cin)
            else -> F.tr(statusLabel(str(m, "status")))
        }
        val mid = m.optInt("id")
        val mtitle = titleYear(m)
        return Block.Item(mtitle, subtitle = dot(if (cutoff) qualityName(m.optJSONObject("movieFile")) else "", whenS),
            poster = poster(m), posterW = 36,
            acts = listOf(
                Act("Manual", PillStyle.OUTLINE) { if (!debounce()) showReleases(mtitle, preview(m)) { api -> api.releasesForMovie(mid) } },
                Act("Automatic", key = "wauto-$mid") { action("wauto-$mid", "Search started") { api -> api.searchMovie(mid) } },
            ),
            onClick = if (mid > 0) ({ openItem(mid) }) else null)
    }

    /** Screenshot tests: show sample data without a server. */
    internal fun preview(list: JSONArray, gridView: Boolean, detail: JSONObject? = null) {
        movies = list
        grid = gridView
        version = "5.14.0"
        if (detail != null) {
            detailId = detail.optInt("id")
            renderDetail(detail, null)
        } else renderMovies()
    }

    // ================================================================== system hooks

    override fun fetchStatus(api: RadarrApi): JSONObject = api.status()
    override fun systemExtras(): List<Pair<String, (RadarrApi) -> Any>> = listOf(
        "health" to { a -> a.health() }, "disk" to { a -> a.diskSpace() }, "roots" to { a -> a.rootFolders() },
        "profiles" to { a -> a.qualityProfiles() }, "indexers" to { a -> a.indexers() }, "clients" to { a -> a.downloadClients() },
    )

    override fun tasks() = listOf(
        Triple("RSS sync", "RssSync", "RSS sync started"),
        Triple("Check downloads", "RefreshMonitoredDownloads", "Checking downloads…"),
        Triple("Refresh all", "RefreshMovie", "Refreshing all movies…"),
        Triple("Rescan all", "RescanMovie", "Rescanning all movie folders…"),
        Triple("Backup", "Backup", "Backup started"),
    )

    override fun addRootFolder(api: RadarrApi, path: String) = api.addRootFolder(path)
    override fun deleteRootFolder(api: RadarrApi, id: Int) = api.deleteRootFolder(id)
    override fun testAll(api: RadarrApi, kind: String): JSONArray = api.testAll(kind)
}
