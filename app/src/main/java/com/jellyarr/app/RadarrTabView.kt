package com.jellyarr.app

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.jellyarr.app.services.RadarrApi
import com.jellyarr.app.ui.ArrScreen
import com.jellyarr.app.ui.F
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TreeMap

/**
 * "Radarr" tab: movies (search, filter, sort; a movie page with monitoring, automatic / interactive search, refresh,
 * rescan, file and movie deletion; add from TMDb), calendar, live queue, history, wanted (missing / cutoff unmet)
 * and system status.
 */
class RadarrTabView(activity: Activity) : ArrScreen<RadarrApi>(
    activity, "Radarr", "Movies, downloads and releases",
    arrayOf("Movies", "Calendar", "Queue", "History", "Wanted", "System"),
    "Radarr", "radarr", S_QUEUE,
) {

    private companion object {
        const val S_MOVIES = 0
        const val S_CALENDAR = 1
        const val S_QUEUE = 2
        const val S_HISTORY = 3
        const val S_WANTED = 4
        const val S_SYSTEM = 5
        val FILTERS = arrayOf("All", "Monitored", "Missing", "Downloaded")
        val SORTS = listOf("Title", "Recently added", "Year", "Size on disk")
        val AVAIL_LABELS = listOf("Announced", "In cinemas", "Released")
        val AVAIL_VALUES = listOf("announced", "inCinemas", "released")
        const val PREFS = "radarr_tab"
    }

    private var detailId = 0
    private var filterMode = 0
    private var sortMode = 0
    private var movieLimit = LIST_CHUNK
    private var wantedCutoff = false
    private var query = ""
    private var movies: JSONArray? = null
    private var version: String? = null
    private var versionLoading = false

    private var rowsBox: LinearLayout? = null
    private var countView: TextView? = null
    private var filterChipViews: List<TextView>? = null

    init {
        sortMode = prefs().getInt("sort", 0).coerceIn(0, SORTS.size - 1)
        addHeaderAction("Add movie") { showAddDialog() }
        updateHeader()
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

    override fun clearRefs() {
        super.clearRefs()
        rowsBox = null
        countView = null
        filterChipViews = null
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
        renderNav()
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

    private fun updateHeader() {
        val n = movies?.length()
        setSubtitle(when {
            version != null && n != null -> F.tf("Radarr v{0} · {1} movies", version, n)
            version != null -> F.tf("Radarr v{0}", version)
            else -> null
        })
    }

    override fun onVersion(v: String) {
        if (v != version) {
            version = v
            updateHeader()
        }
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
        scroll.scrollTo(0, 0)
        refresh()
    }

    /**
     * Shows a movie page without loading it yet: the host switches to this tab next, and its refresh loads the page
     * (used by Discover after adding a movie).
     */
    fun showMovie(id: Int) {
        if (id <= 0) return
        section = S_MOVIES
        page = 1
        movies = null
        detailId = id
        scroll.scrollTo(0, 0)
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
            val fresh = rowsBox?.parent == null
            movies = arr
            updateHeader()
            if (fresh) renderMovies() else fillRows()
        }
    }

    private fun renderMovies() {
        val shell = UiKit.column(act)
        val bar = UiKit.row(act)
        bar.addView(searchField("Search your movies", query) {
            query = it
            movieLimit = LIST_CHUNK
            fillRows()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val sort = iconButton("⇅", F.tr("Sort")) {
            choose("Sort by", SORTS, sortMode) {
                sortMode = it
                prefs().edit().putInt("sort", it).apply()
                movieLimit = LIST_CHUNK
                fillRows()
            }
        }
        bar.addView(sort, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginStart = dp(8) })
        shell.addView(bar, LinearLayout.LayoutParams(-1, -2))
        val chips = filterChips(shell, FILTERS, { filterMode }) {
            filterMode = it
            movieLimit = LIST_CHUNK
            scroll.scrollTo(0, 0)
            fillRows()
        }
        val count = UiKit.caption(act, "")
        count.setPadding(dp(2), dp(8), dp(2), dp(8))
        shell.addView(count)
        val rows = UiKit.column(act)
        shell.addView(rows, LinearLayout.LayoutParams(-1, -2))
        showState(shell)
        filterChipViews = chips
        countView = count
        rowsBox = rows
        fillRows()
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

    private fun fillRows() {
        val rows = rowsBox ?: return
        val all = objects(movies ?: return)
        val f = query.trim().lowercase(Locale.ROOT)
        val counts = IntArray(FILTERS.size)
        val list = ArrayList<JSONObject>()
        for (m in all) {
            for (i in counts.indices) if (matches(m, i)) counts[i]++
            if (!matches(m, filterMode)) continue
            if (f.isNotEmpty()) {
                val hay = "${m.optString("title")} ${m.optString("originalTitle")} ${m.optInt("year")}".lowercase(Locale.ROOT)
                if (!hay.contains(f)) continue
            }
            list.add(m)
        }
        filterChipViews?.forEachIndexed { i, c -> setText(c, F.tr(FILTERS[i]) + "  " + counts[i]) }
        val byTitle = Comparator<JSONObject> { a, b -> sortKey(a).compareTo(sortKey(b), true) }
        list.sortWith(when (sortMode) {
            1 -> compareByDescending<JSONObject> { F.parseIso(str(it, "added")) }.then(byTitle)
            2 -> compareByDescending<JSONObject> { it.optInt("year") }.then(byTitle)
            3 -> compareByDescending<JSONObject> { sizeOf(it) }.then(byTitle)
            else -> byTitle
        })
        setText(countView, if (list.size == all.size) F.tf("{0} movies", all.size) else F.tf("{0} of {1} movies", list.size, all.size)
            + " · " + F.tr(SORTS[sortMode]))
        rows.removeAllViews()
        if (list.isEmpty()) {
            rows.addView(if (all.isEmpty())
                UiKit.empty(act, F.tr("No movies yet"), F.tr("Tap Add movie to find a movie on TMDb and add it."))
            else UiKit.empty(act, F.tr("No matches"), F.tr("Try another search or filter.")))
            return
        }
        val card = listCard()
        val n = minOf(list.size, movieLimit)
        for (i in 0 until n) {
            if (i > 0) card.addView(separator(64))
            card.addView(movieRow(list[i]))
        }
        rows.addView(card)
        if (list.size > n) {
            rows.addView(UiKit.outline(act, F.tf("Show {0} more", minOf(list.size - n, LIST_CHUNK))) {
                movieLimit += LIST_CHUNK
                fillRows()
            }, LinearLayout.LayoutParams(-1, dp(42)))
        }
    }

    private fun sortKey(m: JSONObject) = str(m, "sortTitle").ifEmpty { m.optString("title", "") }

    private fun titleYear(m: JSONObject?): String {
        if (m == null) return "?"
        val y = m.optInt("year")
        return m.optString("title", "?") + if (y > 0) " ($y)" else ""
    }

    private fun movieRow(m: JSONObject): View {
        val row = listRow()
        row.addView(poster(m, 40), posterLp(40))
        val tx = UiKit.column(act)
        tx.addView(rowTitle(titleYear(m)))
        tx.addView(rowMeta(movieMeta(m)))
        row.addView(tx, textLp())
        row.addView(movieBadge(m))
        val id = m.optInt("id")
        row.setOnClickListener { openMovie(id) }
        return row
    }

    private fun movieMeta(m: JSONObject): String {
        val runtime = F.runtime(m.optInt("runtime"))
        if (m.optBoolean("hasFile")) {
            val size = sizeOf(m)
            return F.joinDot(runtime, qualityName(m.optJSONObject("movieFile")), if (size > 0) F.size(size) else "")
        }
        return F.joinDot(runtime, str(m, "studio"), F.tr(statusLabel(str(m, "status"))))
    }

    private fun movieBadge(m: JSONObject): View = when {
        m.optBoolean("hasFile") -> UiKit.badge(act, F.tr("Downloaded"), AppTheme.success())
        !m.optBoolean("monitored") -> UiKit.badge(act, F.tr("Unmonitored"), AppTheme.textMuted())
        m.optBoolean("isAvailable", true) -> UiKit.badge(act, F.tr("Missing"), AppTheme.warning())
        else -> UiKit.badge(act, F.tr("Not released"), AppTheme.textMuted())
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
        showLoading("Loading movie…")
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
            } else showFailure(t, "Could not load the movie")
        }) { pack ->
            if (g == gen && detailId == id) renderDetail(pack.optJSONObject("movie"), pack.optJSONArray("profiles"))
        }
    }

    private fun renderDetail(movie: JSONObject?, profiles: JSONArray?) {
        if (movie == null || movie.optInt("id") <= 0) {
            showEmpty("Movie not found", "It may have been removed from Radarr.")
            return
        }
        val id = movie.optInt("id")
        val title = titleYear(movie)
        val shell = UiKit.column(act)
        shell.addView(backChip())

        // ---- hero
        val hero = card()
        val top = UiKit.row(act)
        top.gravity = Gravity.TOP
        top.addView(poster(movie, 96), posterLp(96))
        val info = UiKit.column(act)
        info.addView(UiKit.title(act, title).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        })
        val tmdb = movie.optJSONObject("ratings")?.optJSONObject("tmdb")
        val rating = if (tmdb != null && tmdb.optDouble("value", 0.0) > 0) String.format(Locale.US, "TMDb %.1f", tmdb.optDouble("value")) else ""
        info.addView(UiKit.caption(act, F.joinDot(F.runtime(movie.optInt("runtime")), str(movie, "certification"),
            str(movie, "studio"), rating)).apply { setPadding(0, dp(4), 0, 0) })
        val badges = UiKit.row(act)
        badges.setPadding(0, dp(10), 0, 0)
        badges.addView(movieBadge(movie))
        info.addView(badges)
        top.addView(info, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
        hero.addView(top)

        val ov = str(movie, "overview")
        if (ov.isNotEmpty()) {
            val o = UiKit.body(act, ov)
            o.maxLines = 4
            o.ellipsize = TextUtils.TruncateAt.END
            o.setPadding(0, dp(12), 0, 0)
            o.setOnClickListener { o.maxLines = if (o.maxLines == 4) Int.MAX_VALUE else 4 }
            hero.addView(o)
        }

        val search = UiKit.primary(act, F.tr("Automatic search"), null)
        search.setOnClickListener {
            action(search, "Search started. Radarr grabs the best release it finds.") { api -> api.searchMovie(id) }
        }
        val manual = UiKit.outline(act, F.tr("Manual search")) {
            if (!debounce()) showReleases(title) { api -> api.releasesForMovie(id) }
        }
        hero.addView(UiKit.buttonRow(act, search, manual))
        val refreshB = UiKit.outline(act, F.tr("Refresh"), null)
        refreshB.setOnClickListener { action(refreshB, "Refreshing metadata…", { movies = null }) { api -> api.refreshMovie(id) } }
        val rescan = UiKit.outline(act, F.tr("Rescan"), null)
        rescan.setOnClickListener { action(rescan, "Rescanning the movie folder…", { movies = null }) { api -> api.rescanMovie(id) } }
        val del = UiKit.danger(act, F.tr("Delete")) { if (!debounce()) confirmDeleteMovie(movie) }
        hero.addView(UiKit.buttonRow(act, refreshB, rescan, del))

        val sw = switchRow(hero, "Monitored", "Radarr searches for monitored movies and upgrades them automatically.",
            movie.optBoolean("monitored"))
        bindMonitorSwitch(sw, { api, on -> api.putMovie(copyWith(movie, "monitored", on)) }) { on ->
            movie.put("monitored", on)
            movies = null
            toast(if (on) "Monitoring on" else "Monitoring off")
        }
        shell.addView(hero)

        // ---- file
        val file = movie.optJSONObject("movieFile")
        val fc = card()
        fc.addView(overline("File"))
        if (movie.optBoolean("hasFile") && file != null) {
            fc.addView(kv("Quality", qualityName(file)))
            fc.addView(kv("Size", F.size(file.optLong("size"))))
            file.optJSONObject("mediaInfo")?.let { mi ->
                val video = F.joinDot(str(mi, "videoCodec"), str(mi, "resolution"), str(mi, "videoDynamicRangeType"))
                val audio = F.joinDot(str(mi, "audioCodec"), str(mi, "audioChannels"), str(mi, "audioLanguages"))
                val subs = str(mi, "subtitles")
                if (video.isNotEmpty()) fc.addView(kv("Video", video))
                if (audio.isNotEmpty()) fc.addView(kv("Audio", audio))
                if (subs.isNotEmpty()) fc.addView(kv("Subtitles", subs))
            }
            val added = F.dateTime(str(file, "dateAdded"))
            if (added.isNotEmpty()) fc.addView(kv("Added", added))
            val rel = str(file, "relativePath")
            if (rel.isNotEmpty()) fc.addView(UiKit.mono(act, rel).apply {
                setTextColor(AppTheme.textSecondary())
                setPadding(0, dp(6), 0, 0)
            })
            val fileId = file.optInt("id")
            val delFile = UiKit.danger(act, F.tr("Delete file"), null)
            delFile.setOnClickListener {
                confirm("Delete file?",
                    "The downloaded file is deleted from disk. The movie stays in Radarr and can be downloaded again.",
                    "Delete file", true) {
                    action(delFile, "File deleted", {
                        movies = null
                        refresh()
                    }) { api -> api.deleteMovieFile(fileId) }
                }
            }
            fc.addView(UiKit.buttonRow(act, delFile))
        } else {
            fc.addView(UiKit.body(act, F.tr(if (movie.optBoolean("isAvailable", true))
                "No file yet. Use Search to look for a release." else "No file yet. The movie is not available for download yet.")))
        }
        shell.addView(fc)

        // ---- details
        val pid = movie.optInt("qualityProfileId")
        val profName = objects(profiles).firstOrNull { it.optInt("id") == pid }?.optString("name") ?: ""
        val dc = card()
        dc.addView(overline("Details"))
        dc.addView(kv("Status", F.tr(statusLabel(str(movie, "status")))))
        dc.addView(kv("Quality profile", profName.ifEmpty { if (pid > 0) "#$pid" else "" }))
        dc.addView(kv("Minimum availability", F.tr(availabilityLabel(str(movie, "minimumAvailability")))))
        for ((label, key) in listOf("In cinemas" to "inCinemas", "Digital release" to "digitalRelease", "Physical release" to "physicalRelease")) {
            val d = F.day(str(movie, key))
            if (d.isNotEmpty()) dc.addView(kv(label, d))
        }
        val addedM = F.dateTime(str(movie, "added"))
        if (addedM.isNotEmpty()) dc.addView(kv("Added to Radarr", addedM))
        val path = str(movie, "path")
        if (path.isNotEmpty()) dc.addView(kvMono("Path", path))
        shell.addView(dc)
        showState(shell)
    }

    private fun confirmDeleteMovie(movie: JSONObject) {
        val s = Sheet("Delete movie?", titleYear(movie))
        s.add(UiKit.body(act, F.tr("The movie is removed from Radarr.")))
        val files = switchRow(s.box, "Also delete the files", "Removes the movie folder from disk.", false)
        val excl = switchRow(s.box, "Don't add it again", "Adds an import list exclusion so lists cannot re-add it.", false)
        var del: Button? = null
        del = s.buttons("Delete", destructive = true) {
            val id = movie.optInt("id")
            val df = files.isChecked
            val ex = excl.isChecked
            action(del, "Movie deleted", {
                s.dismiss()
                movies = null
                detailId = 0
                refresh()
            }, slow = true) { api -> api.deleteMovie(id, df, ex) }
        }
        s.show()
    }

    // ================================================================== add movie

    private fun showAddDialog() {
        showLookupSheet("Add movie", "Movie title", "Tip: tmdb:603 or imdb:tt0133093 finds an exact movie.",
            { api, q -> api.lookup(q) }) { r, parent -> lookupRow(r, parent) }
    }

    private fun lookupRow(r: JSONObject, parent: Sheet): View {
        val row = listRow()
        row.setPadding(dp(2), dp(10), dp(2), dp(10))
        row.gravity = Gravity.TOP
        row.addView(poster(r, 40), posterLp(40))
        val tx = UiKit.column(act)
        tx.addView(rowTitle(titleYear(r)))
        tx.addView(rowMeta(F.joinDot(F.runtime(r.optInt("runtime")), str(r, "studio"))))
        val ov = str(r, "overview")
        if (ov.isNotEmpty()) tx.addView(UiKit.caption(act, ov).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(tx, textLp())
        val existing = r.optInt("id")
        if (existing > 0) row.addView(UiKit.badge(act, F.tr("In library"), AppTheme.success()))
        row.setOnClickListener {
            if (debounce()) return@setOnClickListener
            if (existing > 0) {
                parent.dismiss()
                openItem(existing)
            } else showAddOptions(r, parent)
        }
        return row
    }

    private fun showAddOptions(lookup: JSONObject, parent: Sheet) {
        val title = titleYear(lookup)
        val s = Sheet("Add movie", title)
        val form = UiKit.column(act)
        form.addView(UiKit.loading(act, F.tr("Loading options…")))
        s.add(form)
        s.show()
        async({ api ->
            JSONObject().put("roots", api.rootFolders()).put("profiles", api.qualityProfiles())
        }, { t ->
            form.removeAllViews()
            form.addView(inlineError(t))
        }) { o ->
            if (!s.isShowing) return@async
            form.removeAllViews()
            val roots = objects(o.optJSONArray("roots"))
            val profiles = objects(o.optJSONArray("profiles"))
            if (roots.isEmpty() || profiles.isEmpty()) {
                form.addView(UiKit.error(act, F.tr(if (roots.isEmpty()) "No root folder" else "No quality profile"),
                    F.tr(if (roots.isEmpty()) "Add a root folder in the System section first, then try again."
                    else "Radarr has no quality profile. Create one in Radarr's web interface."), null, null))
                return@async
            }
            val sp = prefs()
            val rootPaths = roots.map { it.optString("path") }
            val rootLabels = roots.map { rf ->
                val free = rf.optLong("freeSpace")
                rf.optString("path") + if (free > 0) "  ·  " + F.tf("{0} free", F.size(free)) else ""
            }
            // Remembered folder, else the Jellyarr Movies folder: the one Jellyfin reads and library auto-delete cleans.
            var rootIdx = rootPaths.indexOf(sp.getString("root", ""))
            if (rootIdx < 0) rootIdx = jellyarrRootIndex(rootPaths, true)
            val selRoot = intArrayOf(rootIdx.coerceAtLeast(0))
            val profIds = profiles.map { it.optInt("id") }
            val selProf = intArrayOf(profIds.indexOf(sp.getInt("profile", -1)).coerceAtLeast(0))
            val selAvail = intArrayOf(AVAIL_VALUES.indexOf(sp.getString("availability", "released")).let { if (it < 0) 2 else it })
            pickField(form, "Root folder", rootLabels, selRoot, mono = true)
            pickField(form, "Quality profile", profiles.map { it.optString("name") }, selProf)
            pickField(form, "Minimum availability", AVAIL_LABELS.map { F.tr(it) }, selAvail)
            val monitored = switchRow(form, "Monitored", "Search for it now and upgrade it later.", true)
            val search = switchRow(form, "Start search now", "Look for a release right after adding.", true)
            val err = UiKit.caption(act, "")
            err.setTextColor(AppTheme.danger())
            err.visibility = View.GONE
            err.setPadding(0, dp(8), 0, 0)
            form.addView(err)
            var add: Button? = null
            add = s.buttons("Add movie") {
                val root0 = rootPaths[selRoot[0]]
                val prof0 = profIds[selProf[0]]
                val avail0 = AVAIL_VALUES[selAvail[0]]
                val mon0 = monitored.isChecked
                val search0 = search.isChecked && mon0
                setBusy(add, true)
                add?.text = F.tr("Adding…")
                err.visibility = View.GONE
                async({ api -> api.addMovie(lookup, root0, prof0, mon0, avail0, search0) }, { t ->
                    setBusy(add, false)
                    add?.text = F.tr("Add movie")
                    err.text = errorText(t)
                    err.visibility = View.VISIBLE
                }, slow = true) { created ->
                    prefs().edit().putString("root", root0).putInt("profile", prof0).putString("availability", avail0).apply()
                    s.dismiss()
                    parent.dismiss()
                    movies = null
                    toast(F.tf("{0} added", title))
                    val nid = created.optInt("id")
                    section = S_MOVIES
                    if (nid > 0) openMovie(nid) else refresh()
                }
            }
        }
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
                showEmpty("Nothing scheduled", "No monitored movie is released between last week and the next two months.")
                return@async
            }
            val shell = UiKit.column(act)
            val today = f.format(Date())
            for ((day, items) in byDay) {
                val isToday = day == today
                val h = overline(if (isToday) F.tf("Today · {0}", F.day(day)) else F.day(day))
                if (isToday) h.setTextColor(AppTheme.accent())
                h.setPadding(dp(4), dp(6), 0, dp(8))
                shell.addView(h)
                val card = listCard()
                items.forEachIndexed { i, (m, kind) ->
                    if (i > 0) card.addView(separator(56))
                    card.addView(calendarRow(m, kind))
                }
                shell.addView(card)
            }
            showState(shell)
        }
    }

    private fun calendarRow(m: JSONObject, kind: String): View {
        val row = listRow()
        row.addView(poster(m, 32), posterLp(32))
        val tx = UiKit.column(act)
        tx.addView(rowTitle(titleYear(m)))
        tx.addView(rowMeta(F.joinDot(F.tr(kind), F.runtime(m.optInt("runtime")))))
        row.addView(tx, textLp())
        row.addView(movieBadge(m))
        val mid = m.optInt("id")
        if (mid > 0) row.setOnClickListener { openItem(mid) }
        return row
    }

    // ================================================================== queue / history hooks

    override fun fetchQueue(api: RadarrApi): JSONObject = api.queue(1, 100)
    override fun queueTitle(r: JSONObject) = r.optJSONObject("movie")?.let { titleYear(it) } ?: str(r, "title")
    override fun queueSubtitle(r: JSONObject) = qualityName(r)

    override fun showRemoveQueue(id: Int, title: String) {
        val s = Sheet("Remove from queue?", title)
        val client = switchRow(s.box, "Remove from the download client", "Also deletes the torrent and its data in the download client.", true)
        val block = switchRow(s.box, "Block this release", "Adds it to the blocklist so Radarr does not grab it again.", false)
        var rm: Button? = null
        rm = s.buttons("Remove", destructive = true) {
            val rc = client.isChecked
            val bl = block.isChecked
            action(rm, "Removed from the queue", {
                s.dismiss()
                if (section == S_QUEUE) loadQueue(true)
            }) { api -> api.removeQueueItem(id, rc, bl) }
        }
        s.show()
    }

    override fun fetchHistory(api: RadarrApi, page: Int): JSONObject = api.history(page, PAGE_SIZE)
    override fun historyTitle(r: JSONObject) = r.optJSONObject("movie")?.let { titleYear(it) } ?: str(r, "sourceTitle")
    override fun historyMeta(r: JSONObject) = ""
    override fun historyItemId(r: JSONObject) = r.optJSONObject("movie")?.optInt("id") ?: r.optInt("movieId")

    override fun grab(api: RadarrApi, release: JSONObject) = api.grabRelease(release)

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
        val shell = UiKit.column(act)
        val total = o.optInt("totalRecords")
        filterChips(shell, arrayOf("Missing", "Cutoff unmet"), { if (wantedCutoff) 1 else 0 }) {
            wantedCutoff = it == 1
            page = 1
            refresh()
        }
        val bar = UiKit.row(act)
        bar.setPadding(dp(2), dp(8), 0, dp(10))
        bar.addView(UiKit.caption(act, F.tf("{0} movies", total)), LinearLayout.LayoutParams(0, -2, 1f))
        val all = compact(UiKit.tonal(act, F.tr("Search all"), null))
        all.isEnabled = total > 0
        all.setOnClickListener {
            confirm("Search all?", if (cutoff) "Radarr searches for an upgrade for every monitored movie below its quality cutoff."
            else "Radarr searches for every monitored missing movie. This can send many requests to your indexers.", "Search all") {
                action(all, "Search started") { api -> if (cutoff) api.searchCutoffUnmet() else api.searchMissing() }
            }
        }
        bar.addView(all, LinearLayout.LayoutParams(-2, dp(34)))
        shell.addView(bar, LinearLayout.LayoutParams(-1, -2))
        val recs = objects(o.optJSONArray("records"))
        if (recs.isEmpty()) {
            shell.addView(UiKit.empty(act, F.tr(if (cutoff) "Nothing below cutoff" else "Nothing missing"),
                F.tr(if (cutoff) "Every monitored movie meets its quality cutoff." else "Every monitored, available movie has a file.")))
        } else {
            val card = listCard()
            recs.forEachIndexed { i, m ->
                if (i > 0) card.addView(separator(60))
                card.addView(wantedRow(m, cutoff))
            }
            shell.addView(card)
            pager(shell, pg, total, PAGE_SIZE) { goPage(it) }
        }
        showState(shell)
    }

    private fun wantedRow(m: JSONObject, cutoff: Boolean): View {
        val row = listRow()
        row.addView(poster(m, 36), posterLp(36))
        val tx = UiKit.column(act)
        tx.addView(rowTitle(titleYear(m)))
        val dig = F.day(str(m, "digitalRelease"))
        val phys = F.day(str(m, "physicalRelease"))
        val cin = F.day(str(m, "inCinemas"))
        val whenS = when {
            dig.isNotEmpty() -> F.tf("Digital {0}", dig)
            phys.isNotEmpty() -> F.tf("Physical {0}", phys)
            cin.isNotEmpty() -> F.tf("In cinemas {0}", cin)
            else -> F.tr(statusLabel(str(m, "status")))
        }
        tx.addView(rowMeta(F.joinDot(if (cutoff) qualityName(m.optJSONObject("movieFile")) else "", whenS)))
        row.addView(tx, textLp())
        val mid = m.optInt("id")
        val mtitle = titleYear(m)
        val manual = compact(UiKit.outline(act, F.tr("Manual")) {
            if (!debounce()) showReleases(mtitle) { api -> api.releasesForMovie(mid) }
        })
        row.addView(manual, LinearLayout.LayoutParams(-2, dp(32)).apply { marginEnd = dp(6) })
        val auto = compact(UiKit.tonal(act, F.tr("Automatic"), null))
        auto.setOnClickListener {
            action(auto, "Search started", {
                auto.text = F.tr("Queued")
                setBusy(auto, true)
            }) { api -> api.searchMovie(mid) }
        }
        row.addView(auto, LinearLayout.LayoutParams(-2, dp(32)))
        if (mid > 0) row.setOnClickListener { openItem(mid) }
        return row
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
