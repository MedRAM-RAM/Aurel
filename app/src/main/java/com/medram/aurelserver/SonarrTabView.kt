package com.medram.aurelserver

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import com.medram.aurelserver.services.AutomationPrefs
import com.medram.aurelserver.services.SonarrApi
import com.medram.aurelserver.services.SonarrMissingSearch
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
import java.util.Locale
import java.util.TreeMap

/**
 * "Sonarr" screen: series (search, filter, sort, list or grid), a series page with seasons and episodes, monitoring,
 * automatic and interactive search, refresh / rescan, file and series deletion; and from "More": calendar, live
 * queue, history, wanted, system and the periodic missing-episode search. Series are added in Discover.
 */
class SonarrTabView(activity: Activity) : ArrPage<SonarrApi>(
    activity, arrayOf("Series", "Calendar", "Queue", "History", "Wanted", "System", "Auto Search"),
    "Sonarr", "sonarr", S_QUEUE, primaryCount = 1,
) {

    private companion object {
        const val S_SERIES = 0
        const val S_CALENDAR = 1
        const val S_QUEUE = 2
        const val S_HISTORY = 3
        const val S_WANTED = 4
        const val S_SYSTEM = 5
        const val S_AUTO = 6
        val FILTERS = listOf("All", "Monitored", "Missing", "Continuing", "Ended")
        val SORTS = listOf("Title", "Recently added", "Next airing", "Size on disk")
        const val PREFS = "sonarr_tab"
    }

    private var detailId = 0
    private var series: JSONArray? = null
    private var query = ""
    private var filter = 0
    private var sortMode = 0
    private var version = ""
    private var versionRequested = false
    private val expandedSeasons = HashSet<Int>()
    private var grid = false
    private var detailSeries: JSONObject? = null
    private var detailEpisodes: JSONArray? = null
    private var autoStatus: String? = null

    init {
        sortMode = prefs().getInt("sort", 0).coerceIn(0, SORTS.size - 1)
        grid = prefs().getBoolean("grid", false)
    }

    override fun sectionIcon(i: Int): Int = when (i) {
        S_CALENDAR -> R.drawable.ic_calendar
        S_QUEUE -> R.drawable.ic_downloads
        S_HISTORY -> R.drawable.ic_history
        S_WANTED -> R.drawable.ic_warning
        S_SYSTEM -> R.drawable.ic_settings
        else -> R.drawable.ic_sync
    }

    override fun api(): SonarrApi = SonarrApi.get(act)
    override fun isOffline(t: Throwable) = SonarrApi.isNotRunning(t)
    override fun isPortOpen(): Boolean = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", com.medram.aurelserver.services.Ports.sonarr), 700) }
        true
    } catch (t: Throwable) {
        false
    }

    override fun loadImage(api: SonarrApi, url: String, px: Int): Bitmap? = api.loadImage(url, px)
    override fun command(api: SonarrApi, name: String) = api.simpleCommand(name)
    override fun inDetail() = detailId > 0

    private fun sonarrFailure(t: Throwable, what: String): Block = when {
        SonarrApi.isNoKey(t) -> errorBlock("Sonarr is not set up yet", SonarrApi.NO_KEY)
        SonarrApi.isAuthError(t) -> errorBlock("Sonarr rejected the API key", F.firstLine(t))
        else -> failureBlock(t, what)
    }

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
        if (section != S_SERIES) {
            go(S_SERIES)
            return true
        }
        return false
    }

    override fun refresh() {
        gen++
        requestVersion()
        if (detailId > 0) {
            loadDetail(false)
        } else when (section) {
            S_SERIES -> loadSeries()
            S_CALENDAR -> loadCalendar()
            S_QUEUE -> loadQueue(false)
            S_HISTORY -> loadHistory()
            S_WANTED -> loadWanted()
            S_SYSTEM -> loadSystem()
            else -> renderAuto()
        }
        syncTicker()
    }

    private fun prefs() = act.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun requestVersion() {
        if (versionRequested) return
        versionRequested = true
        async({ api -> api.status().optString("version", "") }, { versionRequested = false }) { v -> onVersion(v) }
    }

    override fun onVersion(v: String) {
        version = v.trim()
    }

    private fun openSeries(id: Int) {
        if (id <= 0) return
        detailId = id
        detailSeries = null
        expandedSeasons.clear()
        refresh()
    }

    /** Shows a series page; the host switches to this tab next and its refresh loads it (Discover after adding). */
    fun showSeries(id: Int) {
        if (id <= 0) return
        section = S_SERIES
        page = 1
        series = null
        detailId = id
        detailSeries = null
        expandedSeasons.clear()
    }

    override fun openItem(id: Int) {
        section = S_SERIES
        openSeries(id)
    }

    // ================================================================== series list

    private fun loadSeries() {
        val g = gen
        if (series != null) renderSeriesList() else showLoading("Loading series…")
        async({ api -> api.series() }, { t ->
            if (g != gen) return@async
            if (series == null) show(listOf(sonarrFailure(t, "Could not load series"))) else toast(errorText(t))
        }) { arr ->
            if (g != gen) return@async
            series = arr
            renderSeriesList()
        }
    }

    private fun missingCount(s: JSONObject): Int {
        val st = s.optJSONObject("statistics") ?: return 0
        return maxOf(0, st.optInt("episodeCount") - st.optInt("episodeFileCount"))
    }

    private fun matches(s: JSONObject, f: Int): Boolean {
        val status = str(s, "status")
        return when (f) {
            1 -> s.optBoolean("monitored")
            2 -> s.optBoolean("monitored") && missingCount(s) > 0
            3 -> status == "continuing" || status == "upcoming"
            4 -> status == "ended"
            else -> true
        }
    }

    private fun renderSeriesList() {
        if (section != S_SERIES || detailId > 0) return
        val all = objects(series ?: return)
        val q = query.trim().lowercase(Locale.ROOT)
        val list = all.filter { s -> matches(s, filter) && (q.isEmpty() || s.optString("title", "").lowercase(Locale.ROOT).contains(q)) }
            .toMutableList()
        val byTitle = Comparator<JSONObject> { a, b ->
            str(a, "sortTitle").ifEmpty { str(a, "title") }.compareTo(str(b, "sortTitle").ifEmpty { str(b, "title") }, true)
        }
        list.sortWith(when (sortMode) {
            1 -> compareByDescending<JSONObject> { F.parseIso(str(it, "added")) }.then(byTitle)
            2 -> compareBy<JSONObject> { F.parseIso(str(it, "nextAiring")).let { t -> if (t <= 0) Long.MAX_VALUE else t } }.then(byTitle)
            3 -> compareByDescending<JSONObject> { it.optJSONObject("statistics")?.optLong("sizeOnDisk") ?: 0L }.then(byTitle)
            else -> byTitle
        })

        var eps = 0
        var files = 0
        var size = 0L
        var missing = 0
        for (s in all) {
            val st = s.optJSONObject("statistics") ?: continue
            eps += st.optInt("episodeCount")
            files += st.optInt("episodeFileCount")
            size += st.optLong("sizeOnDisk")
            if (s.optBoolean("monitored")) missing += missingCount(s)
        }
        val summary = if (all.isEmpty()) null else Block.Summary(R.drawable.ic_service_sonarr,
            F.tf("{0} of {1} episodes", files, eps), if (size > 0) num(F.size(size)) else null,
            dot(if (all.size == 1) F.tr("1 series") else F.tf("{0} series", all.size), F.tf("{0} missing", missing),
                version.takeIf { it.isNotEmpty() }?.let { "v$it" }))

        val toolbar = Toolbar("Filter series", query, { query = it; renderSeriesList() },
            icons = listOf(
                IconAct(R.drawable.ic_sort, "Sort by") {
                    choose("Sort by", SORTS, sortMode) {
                        sortMode = it
                        prefs().edit().putInt("sort", it).apply()
                        renderSeriesList()
                    }
                },
                IconAct(if (grid) R.drawable.ic_view_list else R.drawable.ic_view_grid, if (grid) "List view" else "Grid view") {
                    grid = !grid
                    prefs().edit().putBoolean("grid", grid).apply()
                    renderSeriesList()
                },
            ),
            filters = FILTERS, filter = filter, onFilter = { filter = it; renderSeriesList() })

        val blocks = ArrayList<Block>()
        when {
            all.isEmpty() -> blocks.add(Block.Empty("No series yet", "Add a show in Discover and Sonarr will find its episodes.",
                R.drawable.ic_service_sonarr, Act("Open Discover") { openDiscover?.run() }))
            list.isEmpty() -> blocks.add(Block.Empty("No matches", "Try another search or filter.", R.drawable.ic_search))
            else -> {
                blocks.add(Block.Label(dot(F.tf("{0} of {1} series", list.size, all.size), F.tr(SORTS[sortMode]))))
                if (grid) blocks.add(Block.Grid(list.map { seriesCell(it) }))
                else list.forEach { blocks.add(seriesItem(it)) }
            }
        }
        show(blocks, summary, toolbar, key = "series-$filter-$sortMode-$grid")
    }

    private fun seasonsText(s: JSONObject): String {
        val st = s.optJSONObject("statistics")
        val seasons = st?.optInt("seasonCount") ?: (s.optJSONArray("seasons")?.length() ?: 0)
        return if (seasons == 1) F.tr("1 season") else F.tf("{0} seasons", seasons)
    }

    private fun seriesCell(s: JSONObject): Cell {
        val missing = missingCount(s)
        val tag = if (s.optBoolean("monitored") && missing > 0) Tag(num(missing.toString()), AppTheme.warning()) else null
        return Cell(s.optString("title", "?"), dot(if (s.optInt("year") > 0) s.optInt("year").toString() else "", seasonsText(s)),
            poster(s), tag) { openSeries(s.optInt("id")) }
    }

    private fun seriesTag(s: JSONObject): Tag? {
        val missing = missingCount(s)
        val st = s.optJSONObject("statistics")
        return when {
            !s.optBoolean("monitored") -> Tag("Unmonitored", AppTheme.textMuted())
            missing > 0 -> Tag(F.tf("{0} missing", missing), AppTheme.warning())
            st != null && st.optInt("episodeCount") > 0 -> Tag("Complete", AppTheme.success())
            else -> null
        }
    }

    private fun seriesItem(s: JSONObject): Block.Item {
        val st = s.optJSONObject("statistics")
        val files = st?.optInt("episodeFileCount") ?: 0
        val eps = st?.optInt("episodeCount") ?: 0
        val size = st?.optLong("sizeOnDisk") ?: 0L
        val next = F.parseIso(str(s, "nextAiring"))
        val monitored = s.optBoolean("monitored")
        val id = s.optInt("id")
        return Block.Item(
            s.optString("title", "?"), poster = poster(s), posterW = 44, tag = seriesTag(s),
            subtitle = dot(if (s.optInt("year") > 0) s.optInt("year").toString() else "", str(s, "network"),
                if (next > 0) F.tf("Next {0}", F.relTime(next)) else F.tr(F.capitalize(str(s, "status")))),
            meta = dot(seasonsText(s), F.tf("{0} of {1} episodes", files, eps), if (size > 0) num(F.size(size)) else ""),
            progress = if (eps > 0) files.toFloat() / eps else null,
            progressColor = if (!monitored) AppTheme.textMuted() else if (files >= eps) AppTheme.success() else AppTheme.accent(),
            onClick = { openSeries(id) }, key = "s$id",
        )
    }

    // ================================================================== series detail

    private fun loadDetail(keep: Boolean) {
        val g = gen
        val id = detailId
        if (!keep || detailSeries == null) show(listOf(Block.Loading("Loading series…")), back = "Series", key = "d$id")
        async({ api -> JSONObject().put("series", api.series(id)).put("episodes", api.episodes(id)) }, { t ->
            if (g != gen || detailId != id) return@async
            if (keep && detailSeries != null) toast(errorText(t))
            else show(listOf(sonarrFailure(t, "Could not load the series")), back = "Series", key = "d$id")
        }) { pack ->
            if (g != gen || detailId != id) return@async
            val s = pack.optJSONObject("series")
            if (s == null) {
                show(listOf(errorBlock("Could not load the series", "Series not found.")), back = "Series", key = "d$id")
                return@async
            }
            detailSeries = s
            detailEpisodes = pack.optJSONArray("episodes") ?: JSONArray()
            renderDetail()
        }
    }

    /** Reloads the open series in place (after monitor changes, deletions...). */
    private fun reloadDetail() {
        if (detailId <= 0) return
        gen++
        loadDetail(true)
    }

    private fun renderDetail() {
        val s = detailSeries ?: return
        val episodes = detailEpisodes ?: JSONArray()
        val id = s.optInt("id")
        val blocks = ArrayList<Block>()
        val st = s.optJSONObject("statistics")
        val next = F.parseIso(str(s, "nextAiring"))
        blocks.add(Block.Hero(poster(s), s.optString("title", "?"),
            listOf(
                dot(if (s.optInt("year") > 0) s.optInt("year").toString() else "", F.tr(F.capitalize(str(s, "status"))), str(s, "network"),
                    if (s.optInt("runtime") > 0) F.tf("{0} min", s.optInt("runtime")) else ""),
                if (st != null) dot(F.tf("{0} of {1} episodes", st.optInt("episodeFileCount"), st.optInt("episodeCount")),
                    if (st.optLong("sizeOnDisk") > 0) num(F.size(st.optLong("sizeOnDisk"))) else "") else "",
                if (next > 0) F.tf("Next episode {0}", F.dateTime(next)) else "",
            ).filter { it.isNotEmpty() }.joinToString("\n"),
            listOfNotNull(seriesTag(s)), str(s, "overview").ifEmpty { null }))

        val head = arrayListOf<Block>(
            Block.Buttons(listOf(
                Act("Automatic search", PillStyle.PRIMARY, R.drawable.ic_search, key = "ssearch-$id") {
                    action("ssearch-$id", "Search started for monitored episodes.") { api -> api.searchSeries(id) }
                },
                Act("Refresh", PillStyle.OUTLINE, key = "sref-$id") { action("sref-$id", "Refresh queued.") { api -> api.refreshSeries(id) } },
                Act("Rescan", PillStyle.OUTLINE, key = "sscan-$id") { action("sscan-$id", "Disk rescan queued.") { api -> api.rescanSeries(id) } },
                Act("Delete series", PillStyle.DANGER, R.drawable.ic_trash) { if (!debounce()) confirmDeleteSeries(s) },
            )),
            monitorToggle("Monitored", "Sonarr searches for and grabs monitored episodes.", s.optBoolean("monitored"),
                { api, on -> api.putSeries(copyWith(s, "monitored", on)) }) { on ->
                series = null
                toast(if (on) "Monitoring on" else "Monitoring off")
                reloadDetail()
            },
        )
        val path = str(s, "path")
        if (path.isNotEmpty()) head.add(Block.Body(path, mono = true, small = true))
        blocks.add(Block.Panel(null, head))

        // seasons, newest first
        val seasonMap = TreeMap<Int, JSONObject>(Comparator.reverseOrder())
        objects(s.optJSONArray("seasons")).forEach { seasonMap[it.optInt("seasonNumber")] = it }
        val bySeason = HashMap<Int, MutableList<JSONObject>>()
        for (e in objects(episodes)) {
            val sn = e.optInt("seasonNumber")
            bySeason.getOrPut(sn) { ArrayList() }.add(e)
            if (!seasonMap.containsKey(sn)) seasonMap[sn] = JSONObject()
        }
        if (seasonMap.isNotEmpty()) blocks.add(Block.Label("Seasons"))
        for ((sn, so) in seasonMap) blocks.add(seasonPanel(s, sn, so, bySeason[sn] ?: ArrayList()))
        show(blocks, back = "Series", key = "d$id")
    }

    private fun seasonPanel(s: JSONObject, seasonNo: Int, seasonObj: JSONObject, eps: List<JSONObject>): Block.Panel {
        val id = s.optInt("id")
        val now = System.currentTimeMillis()
        val have = eps.count { it.optBoolean("hasFile") }
        val bytes = eps.sumOf { it.optJSONObject("episodeFile")?.optLong("size") ?: 0L }
        val aired = eps.count { e -> e.optBoolean("hasFile") || F.parseIso(str(e, "airDateUtc")).let { it in 1..now } }
        val label = if (seasonNo == 0) F.tr("Specials") else F.tf("Season {0}", seasonNo)
        val monitored = seasonObj.optBoolean("monitored")
        val open = seasonNo in expandedSeasons
        val rows = ArrayList<Block>()
        rows.add(Block.Meter(if (aired > 0) have.toFloat() / aired else 0f,
            if (!monitored) AppTheme.textMuted() else if (aired in 1..have) AppTheme.success() else AppTheme.accent(),
            null, dot(F.tf("{0} of {1} episodes", have, eps.size), if (bytes > 0) num(F.size(bytes)) else "")))
        rows.add(monitorToggle("Monitored", null, monitored, { api, on ->
            val copy = JSONObject(s.toString())
            objects(copy.optJSONArray("seasons")).forEach { if (it.optInt("seasonNumber") == seasonNo) it.put("monitored", on) }
            api.putSeries(copy)
        }) { on ->
            series = null
            toast(if (on) "Season monitored." else "Season unmonitored.")
            reloadDetail()
        })
        rows.add(Block.Buttons(listOf(
            Act("Automatic", PillStyle.OUTLINE, key = "season-$id-$seasonNo") {
                action("season-$id-$seasonNo", "Season search started.") { api -> api.searchSeason(id, seasonNo) }
            },
            Act("Manual", PillStyle.OUTLINE) {
                if (!debounce()) showReleases(dot(s.optString("title", ""), label), preview(s, seasonNo, null)) { api -> api.releasesForSeason(id, seasonNo) }
            },
            Act(if (open) "Hide" else "Episodes", PillStyle.TONAL, if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down) {
                if (!expandedSeasons.remove(seasonNo)) expandedSeasons.add(seasonNo)
                renderDetail()
            },
        )))
        if (open) eps.sortedByDescending { it.optInt("episodeNumber") }.forEach { e -> rows.add(episodeItem(s, e)) }
        return Block.Panel(label, rows)
    }

    private fun episodeCode(e: JSONObject) =
        String.format(Locale.US, "S%02dE%02d", e.optInt("seasonNumber"), e.optInt("episodeNumber"))

    private fun episodeStatus(e: JSONObject): Pair<String, Int> {
        val air = F.parseIso(str(e, "airDateUtc"))
        val file = e.optJSONObject("episodeFile")
        return when {
            e.optBoolean("hasFile") -> dot(F.tr("Downloaded"), qualityName(file),
                if ((file?.optLong("size") ?: 0) > 0) num(F.size(file!!.optLong("size"))) else "") to AppTheme.success()
            air > System.currentTimeMillis() -> F.tf("Airs {0}", F.dateTime(air)) to AppTheme.textMuted()
            air <= 0 && str(e, "airDate").isEmpty() -> F.tr("Air date unknown") to AppTheme.textMuted()
            !e.optBoolean("monitored") -> dot(F.tr("Unmonitored"), if (air > 0) F.tf("Aired {0}", F.date(air)) else "") to AppTheme.textMuted()
            else -> dot(F.tr("Missing"), if (air > 0) F.tf("Aired {0}", F.date(air)) else "") to AppTheme.warning()
        }
    }

    private fun episodeItem(s: JSONObject, e: JSONObject): Block.Item {
        val (text, color) = episodeStatus(e)
        val et = str(e, "title")
        val no = e.optInt("episodeNumber")
        // Sonarr calls an episode without a title "Episode 3" or "TBA": the number says it already.
        val plain = et.isEmpty() || et == "TBA" || et.equals("Episode $no", ignoreCase = true)
        return Block.Item(if (plain) F.tf("Episode {0}", no) else dot(num(no.toString()), et), titleLines = 1,
            tag = Tag(text, color), onClick = { if (!debounce()) showEpisodeActions(s, e) }, key = "e${e.optInt("id")}")
    }

    private fun showEpisodeActions(s: JSONObject, e: JSONObject) {
        val epId = e.optInt("id")
        val code = episodeCode(e)
        val sheet = Sheet(dot(num(code), F.tr(str(e, "title"))), s.optString("title", ""))
        val (text, color) = episodeStatus(e)
        val blocks = arrayListOf<Block>(Block.Body(text, color))
        val ov = str(e, "overview")
        if (ov.isNotEmpty()) blocks.add(Block.Body(ov, raw = true))
        blocks.add(monitorToggle("Monitored", null, e.optBoolean("monitored"), { api, on -> api.monitorEpisodes(intArrayOf(epId), on) }) { on ->
            e.put("monitored", on)
            renderDetail()
        })
        val acts = arrayListOf(
            Act("Automatic search", PillStyle.PRIMARY, key = "ep-$epId") {
                action("ep-$epId", "Episode search started.", { sheet.dismiss() }) { api -> api.searchEpisode(epId) }
            },
            Act("Manual search", PillStyle.OUTLINE) {
                sheet.dismiss()
                showReleases(dot(s.optString("title", ""), num(code)), preview(s, 0, e)) { api -> api.releasesForEpisode(epId) }
            },
        )
        val file = e.optJSONObject("episodeFile")
        if (e.optBoolean("hasFile") && file != null && file.optInt("id") > 0) {
            val fileId = file.optInt("id")
            val rel = str(file, "relativePath")
            if (rel.isNotEmpty()) blocks.add(Block.Body(rel, mono = true, small = true))
            acts.add(Act("Delete file", PillStyle.DANGER) {
                sheet.dismiss()
                confirm("Delete file?", "Delete the downloaded file of this episode from disk? This cannot be undone.", "Delete", true) {
                    action(null, "File deleted.", { reloadDetail() }) { api -> api.deleteEpisodeFile(fileId) }
                }
            })
        }
        blocks.add(Block.Buttons(acts))
        sheet.blocks = blocks
        sheet.show()
    }

    private fun confirmDeleteSeries(s: JSONObject) {
        val sheet = Sheet("Delete series", s.optString("title", ""))
        val files = mutableStateOf(false)
        sheet.blocks = listOf(
            Block.Body("The series is removed from Sonarr. Its files stay on disk unless you choose to delete them."),
            Block.Toggle("Also delete the files on disk", null, files),
        )
        sheet.confirmButtons("Delete", destructive = true) {
            val id = s.optInt("id")
            val df = files.value
            sheet.dismiss()
            val go = {
                action(null, "Series deleted.", {
                    series = null
                    detailId = 0
                    refresh()
                }, slow = true) { api -> api.deleteSeries(id, df) }
            }
            if (df) confirm("Delete files?", "Permanently delete every file of this series from disk? This cannot be undone.",
                "Delete", true) { go() }
            else go()
        }
        sheet.show()
    }

    // ================================================================== calendar

    private fun loadCalendar() {
        val g = gen
        showLoading("Loading calendar…")
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        c.add(Calendar.DAY_OF_YEAR, -3)
        val start = SonarrApi.isoUtc(c.timeInMillis)
        c.add(Calendar.DAY_OF_YEAR, 24)
        val end = SonarrApi.isoUtc(c.timeInMillis)
        async({ api -> api.calendar(start, end) }, { t -> if (g == gen) show(listOf(sonarrFailure(t, "Could not load the calendar"))) }) { arr ->
            if (g != gen) return@async
            val eps = objects(arr)
            if (eps.isEmpty()) {
                showEmpty("Nothing scheduled", "No monitored episodes air in the next three weeks.", R.drawable.ic_calendar)
                return@async
            }
            val byDay = TreeMap<String, MutableList<Pair<JSONObject, Long>>>()
            for (e in eps) {
                val air = F.parseIso(str(e, "airDateUtc"))
                val day = if (air > 0) F.date(air) else str(e, "airDate").ifEmpty { "?" }
                byDay.getOrPut(day) { ArrayList() }.add(e to air)
            }
            val blocks = ArrayList<Block>()
            val today = F.date(System.currentTimeMillis())
            for ((day, list) in byDay) {
                blocks.add(Block.Label(dayLabel(day), accent = day == today))
                list.sortedBy { it.second }.forEach { (e, air) -> blocks.add(calendarItem(e, air)) }
            }
            show(blocks)
        }
    }

    private fun dayLabel(isoDay: String): String {
        val c = Calendar.getInstance()
        val today = F.date(c.timeInMillis)
        c.add(Calendar.DAY_OF_YEAR, 1)
        val tomorrow = F.date(c.timeInMillis)
        c.add(Calendar.DAY_OF_YEAR, -2)
        val yesterday = F.date(c.timeInMillis)
        return when (isoDay) {
            today -> F.tr("Today")
            tomorrow -> F.tr("Tomorrow")
            yesterday -> F.tr("Yesterday")
            else -> try {
                SimpleDateFormat("EEEE, d MMM", Locale.getDefault()).format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(isoDay)!!)
            } catch (t: Throwable) {
                isoDay
            }
        }
    }

    private fun calendarItem(e: JSONObject, air: Long): Block.Item {
        val s = e.optJSONObject("series")
        val has = e.optBoolean("hasFile")
        val aired = air > 0 && air <= System.currentTimeMillis()
        val tag = when {
            has -> Tag("Downloaded", AppTheme.success())
            aired -> Tag("Missing", AppTheme.warning())
            else -> Tag(if (air > 0) F.time(air) else F.tr("Upcoming"), AppTheme.accent())
        }
        val sid = s?.optInt("id") ?: 0
        return Block.Item(s?.optString("title", "?") ?: "?", subtitle = dot(episodeCode(e), str(e, "title").ifEmpty { F.tr("TBA") }),
            tag = tag, poster = poster(s), posterW = 36, onClick = if (sid > 0) ({ openItem(sid) }) else null)
    }

    // ================================================================== queue / history hooks

    override fun fetchQueue(api: SonarrApi): JSONObject = api.queue(1, 100)
    override fun queueTitle(r: JSONObject) = r.optJSONObject("series")?.optString("title", "") ?: str(r, "title")
    override fun queueSubtitle(r: JSONObject) = r.optJSONObject("episode")?.let { episodeCode(it) + " · " + str(it, "title") } ?: ""

    override fun showRemoveQueue(id: Int, title: String) {
        val s = Sheet("Remove from queue", title)
        val client = mutableStateOf(true)
        val block = mutableStateOf(false)
        val replace = mutableStateOf(true)
        s.blocks = listOf(
            Block.Toggle("Remove from the download client", "Also deletes the partial download.", client),
            Block.Toggle("Add the release to the blocklist", "Sonarr will not grab this release again.", block),
            Block.Toggle("Search for a replacement", "Only applies when blocklisting.", replace),
        )
        s.confirmButtons("Remove", destructive = true, key = "qrm-$id") {
            action("qrm-$id", "Removed from the queue.", {
                s.dismiss()
                loadQueue(true)
            }) { api -> api.removeQueueItem(id, client.value, block.value, !replace.value) }
        }
        s.show()
    }

    override fun fetchHistory(api: SonarrApi, page: Int): JSONObject = api.history(page, PAGE_SIZE)
    override fun historyTitle(r: JSONObject) = r.optJSONObject("series")?.optString("title", "?") ?: "?"
    override fun historyMeta(r: JSONObject) = r.optJSONObject("episode")?.let { episodeCode(it) } ?: ""
    override fun historyItemId(r: JSONObject) = r.optJSONObject("series")?.optInt("id") ?: r.optInt("seriesId")
    override fun grab(api: SonarrApi, release: JSONObject) = api.grabRelease(release)
    override fun push(api: SonarrApi, release: JSONObject) = api.pushRelease(release)

    /** The text each Prowlarr site is asked for: anime by title and absolute number (how anime releases are named). */
    private fun preview(s: JSONObject?, season: Int, e: JSONObject?): ArrPage.Preview? {
        val title = s?.optString("title", "").orEmpty()
        if (title.isEmpty()) return null
        val anime = str(s, "seriesType") == "anime"
        val abs = e?.optInt("absoluteEpisodeNumber") ?: 0
        val q = when {
            e != null && anime && abs > 0 -> String.format(Locale.US, "%s %02d", title, abs)
            e != null -> title + " " + episodeCode(e)
            anime -> title
            else -> String.format(Locale.US, "%s S%02d", title, season)
        }
        return ArrPage.Preview(q, intArrayOf(5000, 5070), s?.optInt("id") ?: 0)
    }

    // ================================================================== wanted

    private fun loadWanted() {
        val g = gen
        val pg = page
        showLoading("Loading missing episodes…")
        async({ api -> api.wantedMissing(pg, PAGE_SIZE) }, { t -> if (g == gen) show(listOf(sonarrFailure(t, "Could not load missing episodes"))) }) { o ->
            if (g != gen) return@async
            val total = o.optInt("totalRecords")
            val recs = objects(o.optJSONArray("records"))
            if (recs.isEmpty()) {
                showEmpty("Nothing missing", "Every monitored episode that has aired is downloaded.", R.drawable.ic_check_all)
                return@async
            }
            val blocks = ArrayList<Block>()
            blocks.add(Block.Label(if (total == 1) F.tr("1 missing episode") else F.tf("{0} missing episodes", total),
                action = Act("Search all", key = "wall-s") {
                    confirm("Search all missing?", "Ask Sonarr to search for every monitored missing episode? This can hit your indexers hard.",
                        "Search") { action("wall-s", "Search started.") { api -> api.searchAllMissing() } }
                }))
            recs.forEach { blocks.add(wantedItem(it)) }
            blocks.add(Block.Pager(pg, total, PAGE_SIZE) { goPage(it) })
            show(blocks, key = "w$pg")
        }
    }

    private fun wantedItem(e: JSONObject): Block.Item {
        val s = e.optJSONObject("series")
        val air = F.parseIso(str(e, "airDateUtc"))
        val epId = e.optInt("id")
        val title = (s?.optString("title", "") ?: "") + " · " + episodeCode(e)
        val sid = s?.optInt("id") ?: 0
        return Block.Item(s?.optString("title", "?") ?: "?",
            subtitle = dot(episodeCode(e), str(e, "title").ifEmpty { F.tr("TBA") }, if (air > 0) F.tf("Aired {0}", F.date(air)) else ""),
            acts = listOf(
                Act("Manual", PillStyle.OUTLINE) { if (!debounce()) showReleases(title, preview(s, 0, e)) { api -> api.releasesForEpisode(epId) } },
                Act("Automatic", key = "wep-$epId") { action("wep-$epId", "Episode search started.") { api -> api.searchEpisode(epId) } },
            ),
            onClick = if (sid > 0) ({ openItem(sid) }) else null)
    }

    /** Screenshot tests: show sample data without a server. */
    internal fun preview(list: JSONArray, gridView: Boolean, detail: JSONObject? = null, episodes: JSONArray? = null) {
        series = list
        grid = gridView
        version = "4.0.15"
        if (detail != null) {
            detailId = detail.optInt("id")
            detailSeries = detail
            detailEpisodes = episodes ?: JSONArray()
            expandedSeasons.add(2)
            renderDetail()
        } else renderSeriesList()
    }

    // ================================================================== system hooks

    override fun fetchStatus(api: SonarrApi): JSONObject = api.status()
    override fun systemExtras(): List<Pair<String, (SonarrApi) -> Any>> = listOf(
        "health" to { a -> a.health() }, "disk" to { a -> a.diskSpace() }, "roots" to { a -> a.rootFolders() },
        "profiles" to { a -> a.qualityProfiles() }, "indexers" to { a -> a.indexers() }, "clients" to { a -> a.downloadClients() },
    )

    override fun tasks() = listOf(
        Triple("RSS sync", "RssSync", "RSS sync queued."),
        Triple("Check downloads", "RefreshMonitoredDownloads", "Checking downloads…"),
        Triple("Refresh all", "RefreshSeries", "Refresh queued for every series."),
        Triple("Rescan all", "RescanSeries", "Rescan queued for every series."),
        Triple("Backup", "Backup", "Backup queued."),
    )

    override fun addRootFolder(api: SonarrApi, path: String) = api.addRootFolder(path)
    override fun deleteRootFolder(api: SonarrApi, id: Int) = api.deleteRootFolder(id)

    override fun testAll(api: SonarrApi, kind: String): JSONArray {
        val body = api.testAll(kind)?.trim() ?: ""
        return if (body.startsWith("[")) JSONArray(body) else JSONArray()
    }

    // ================================================================== auto search

    private val minutes = mutableStateOf("")

    private fun renderAuto() {
        val on = mutableStateOf(AutomationPrefs.isSonarrMissingEnabled(act))
        minutes.value = AutomationPrefs.getSonarrMissingMinutes(act).toString()
        val last = AutomationPrefs.getSonarrMissingLastRun(act)
        val status = autoStatus ?: if (last > 0) F.dateTime(last) + "\n" + F.tr(AutomationPrefs.getSonarrMissingLastSummary(act))
        else F.tr("Not run yet. Checked every 5 minutes while Sonarr is running.")
        val busy = isBusy("auto-run")
        show(listOf(
            Block.Panel("Missing episode search", listOf(
                Block.Toggle("Search missing episodes automatically",
                    "Ask Sonarr to search every monitored missing episode on a fixed interval.", on) { checked ->
                    AutomationPrefs.setSonarrMissingEnabled(act, checked)
                    toast(if (checked) "Auto search on." else "Auto search off.")
                },
                Block.Field("Interval (minutes)", minutes, AutomationPrefs.DEFAULT_SONARR_MINUTES.toString(), number = true),
                Block.Body(F.tf("Between {0} and {1} minutes.", AutomationPrefs.MIN_SONARR_MINUTES, AutomationPrefs.MAX_SONARR_MINUTES), small = true),
                Block.Buttons(listOf(Act("Save", PillStyle.TONAL) {
                    AutomationPrefs.setSonarrMissingMinutes(act, minutes.value.trim().toIntOrNull() ?: AutomationPrefs.DEFAULT_SONARR_MINUTES)
                    toast(F.tf("Saved: every {0} min", AutomationPrefs.getSonarrMissingMinutes(act)))
                    renderAuto()
                })),
            )),
            Block.Panel("Last run", listOf(
                Block.Body(status),
                Block.Buttons(listOf(
                    Act("Preview", PillStyle.OUTLINE, enabled = !busy) { runAuto(true) },
                    Act("Search now", PillStyle.PRIMARY, key = "auto-run") { runAuto(false) },
                )),
            )),
            Block.Body("Only monitored episodes are searched. Keep Prowlarr and Transmission running. Very short intervals can get you rate-limited by indexers.",
                small = true),
        ))
    }

    private fun runAuto(dryRun: Boolean) {
        if (isBusy("auto-run")) return
        setBusy("auto-run", true)
        autoStatus = F.tr(if (dryRun) "Checking…" else "Searching…")
        renderAuto()
        async({ _ -> SonarrMissingSearch.run(act, dryRun) }, { t ->
            setBusy("auto-run", false)
            autoStatus = F.tf("Failed: {0}", errorText(t))
            if (section == S_AUTO) renderAuto()
        }, slow = true) { res ->
            setBusy("auto-run", false)
            autoStatus = F.tr(res ?: "Done")
            if (section == S_AUTO) renderAuto()
        }
    }
}
