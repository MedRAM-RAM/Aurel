package com.jellyarr.app

import com.termux.R
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.jellyarr.app.services.AutomationPrefs
import com.jellyarr.app.services.SonarrApi
import com.jellyarr.app.services.SonarrMissingSearch
import com.jellyarr.app.ui.ArrScreen
import com.jellyarr.app.ui.F
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TreeMap

/**
 * "Sonarr" tab: series library (filters with counts, search, sort), a series page with seasons / episodes,
 * monitoring, automatic and interactive search, refresh / rescan, file deletion; add and delete series; calendar,
 * live queue, history, wanted, system and the periodic missing-episode search.
 */
class SonarrTabView(activity: Activity) : ArrScreen<SonarrApi>(
    activity, "Sonarr", "TV series",
    arrayOf("Series", "Calendar", "Queue", "History", "Wanted", "System", "Auto Search"),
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
        val FILTERS = arrayOf("All", "Monitored", "Missing", "Continuing", "Ended")
        val SORTS = listOf("Title", "Recently added", "Next airing", "Size on disk")
        const val PREFS = "sonarr_tab"
    }

    private var detailId = 0
    private var series: JSONArray? = null
    private var query = ""
    private var filter = 0
    private var sortMode = 0
    private var limit = LIST_CHUNK
    private var version = ""
    private var versionRequested = false
    private val expandedSeasons = HashSet<Int>()

    private var rowsBox: LinearLayout? = null
    private var countView: TextView? = null
    private var summaryBox: LinearLayout? = null
    private var grid = false
    private var detailShown = false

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
        java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", 8989), 700) }
        true
    } catch (t: Throwable) {
        false
    }

    override fun loadImage(api: SonarrApi, url: String, px: Int): Bitmap? = api.loadImage(url, px)
    override fun command(api: SonarrApi, name: String) = api.simpleCommand(name)
    override fun inDetail() = detailId > 0

    override fun failureView(t: Throwable, what: String): View = when {
        SonarrApi.isNoKey(t) -> errorCard("Sonarr is not set up yet", SonarrApi.NO_KEY)
        SonarrApi.isAuthError(t) -> errorCard("Sonarr rejected the API key", F.firstLine(t))
        else -> super.failureView(t, what)
    }

    override fun onLeaveSection() {
        page = 1
        detailId = 0
    }

    override fun clearRefs() {
        super.clearRefs()
        rowsBox = null
        countView = null
        summaryBox = null
        detailShown = false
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
        renderNav()
        requestVersion()
        if (detailId > 0) {
            loadDetail(detailShown)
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
        updateHeader()
    }

    private fun updateHeader() {
        val parts = ArrayList<String>()
        if (version.isNotEmpty()) parts.add("v$version")
        series?.length()?.let { parts.add(if (it == 1) F.tr("1 series") else F.tf("{0} series", it)) }
        setSubtitle(parts.joinToString(" · "))
    }

    private fun openSeries(id: Int) {
        if (id <= 0) return
        detailId = id
        detailShown = false
        expandedSeasons.clear()
        scroll.scrollTo(0, 0)
        refresh()
    }

    /**
     * Shows a series page without loading it yet: the host switches to this tab next, and its refresh loads the page
     * (used by Discover after adding a series).
     */
    fun showSeries(id: Int) {
        if (id <= 0) return
        section = S_SERIES
        page = 1
        series = null
        detailId = id
        detailShown = false
        expandedSeasons.clear()
        scroll.scrollTo(0, 0)
    }

    override fun openItem(id: Int) {
        section = S_SERIES
        openSeries(id)
    }

    // ================================================================== series list

    private fun loadSeries() {
        val g = gen
        if (series != null) {
            if (rowsBox?.parent == null) renderSeriesList()
        } else showLoading("Loading series…")
        async({ api -> api.series() }, { t ->
            if (g != gen) return@async
            if (series == null) showFailure(t, "Could not load series") else toast(errorText(t))
        }) { arr ->
            if (g != gen) return@async
            series = arr
            updateHeader()
            if (rowsBox?.parent == null) renderSeriesList() else fillRows()
        }
    }

    private fun renderSeriesList() {
        val shell = UiKit.column(act)
        val summary = UiKit.column(act)
        shell.addView(summary, LinearLayout.LayoutParams(-1, -2))
        val count = overline("")
        count.setPadding(dp(2), dp(4), 0, dp(8))
        shell.addView(count)
        val rows = UiKit.column(act)
        shell.addView(rows, LinearLayout.LayoutParams(-1, -2))
        showState(shell)
        val tb = listToolbar("Filter series", query, {
            query = it
            limit = LIST_CHUNK
            fillRows()
        }, {
            choose("Sort by", SORTS, sortMode) {
                sortMode = it
                prefs().edit().putInt("sort", it).apply()
                limit = LIST_CHUNK
                fillRows()
            }
        }, grid, {
            grid = !grid
            prefs().edit().putBoolean("grid", grid).apply()
            limit = LIST_CHUNK
            renderSeriesList()
        }, FILTERS, { filter }) {
            filter = it
            limit = LIST_CHUNK
            scroll.scrollTo(0, 0)
            fillRows()
        }
        setToolbar(tb.view)
        summaryBox = summary
        countView = count
        rowsBox = rows
        fillRows()
    }

    private fun fillSummary(all: List<JSONObject>) {
        val box = summaryBox ?: return
        box.removeAllViews()
        if (all.isEmpty()) return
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
        val pct = if (eps > 0) Math.round(files * 100.0 / eps).toInt() else 0
        box.addView(summaryCard(R.drawable.ic_service_sonarr, F.tf("{0} series", all.size), F.tf("{0} missing", missing),
            F.joinDot(F.tf("{0}% of episodes downloaded", pct), if (size > 0) F.size(size) else "")))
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

    private fun fillRows() {
        val rows = rowsBox ?: return
        val all = objects(series ?: return)
        val y = scroll.scrollY
        val counts = IntArray(FILTERS.size)
        val q = query.trim().lowercase(Locale.ROOT)
        val list = ArrayList<JSONObject>()
        for (s in all) {
            for (f in counts.indices) if (matches(s, f)) counts[f]++
            if (!matches(s, filter)) continue
            if (q.isNotEmpty() && !s.optString("title", "").lowercase(Locale.ROOT).contains(q)) continue
            list.add(s)
        }
        fillSummary(all)
        val byTitle = Comparator<JSONObject> { a, b ->
            str(a, "sortTitle").ifEmpty { str(a, "title") }.compareTo(str(b, "sortTitle").ifEmpty { str(b, "title") }, true)
        }
        list.sortWith(when (sortMode) {
            1 -> compareByDescending<JSONObject> { F.parseIso(str(it, "added")) }.then(byTitle)
            2 -> compareBy<JSONObject> { F.parseIso(str(it, "nextAiring")).let { t -> if (t <= 0) Long.MAX_VALUE else t } }.then(byTitle)
            3 -> compareByDescending<JSONObject> { it.optJSONObject("statistics")?.optLong("sizeOnDisk") ?: 0L }.then(byTitle)
            else -> byTitle
        })
        setText(countView, F.tf("{0} of {1} series", list.size, all.size) + " · " + F.tr(SORTS[sortMode]))
        rows.removeAllViews()
        if (list.isEmpty()) {
            if (all.isEmpty()) {
                val box = UiKit.column(act)
                box.addView(UiKit.empty(act, F.tr("No series yet"), F.tr("Add a show in Discover and Sonarr will find its episodes.")))
                box.addView(UiKit.tonal(act, F.tr("Open Discover")) { openDiscover?.run() },
                    LinearLayout.LayoutParams(-2, dp(42)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        bottomMargin = dp(20)
                    })
                rows.addView(box, LinearLayout.LayoutParams(-1, -2))
            } else {
                rows.addView(UiKit.empty(act, F.tr("No matches"), F.tr("Try another search or filter.")))
            }
            return
        }
        val shown = minOf(list.size, limit)
        if (grid) {
            rows.addView(gridOf(list.take(shown).map { seriesCell(it) }))
        } else {
            val card = listCard()
            for (i in 0 until shown) {
                if (i > 0) card.addView(separator(64))
                card.addView(seriesRow(list[i]), LinearLayout.LayoutParams(-1, -2))
            }
            rows.addView(card)
        }
        if (shown < list.size) {
            rows.addView(UiKit.outline(act, F.tf("Show {0} more", minOf(list.size - shown, LIST_CHUNK))) {
                limit += LIST_CHUNK
                fillRows()
            }, LinearLayout.LayoutParams(-1, dp(42)))
        }
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun seriesCell(s: JSONObject): View {
        val w = gridCellDp()
        val missing = missingCount(s)
        val badge = when {
            !s.optBoolean("monitored") -> null
            missing > 0 -> UiKit.badge(act, missing.toString(), AppTheme.warning())
            else -> null
        }
        val st = s.optJSONObject("statistics")
        val seasons = st?.optInt("seasonCount") ?: (s.optJSONArray("seasons")?.length() ?: 0)
        val sub = F.joinDot(if (s.optInt("year") > 0) s.optInt("year").toString() else "",
            if (seasons == 1) F.tr("1 season") else F.tf("{0} seasons", seasons))
        return gridCell(poster(s, w), w, s.optString("title", "?"), sub, badge) { openSeries(s.optInt("id")) }
    }

    private fun seriesRow(s: JSONObject): View {
        val row = listRow()
        row.setPadding(dp(8), dp(10), dp(12), dp(10))
        row.addView(poster(s, 40), posterLp(40))
        val tx = UiKit.column(act)
        val top = UiKit.row(act)
        top.addView(rowTitle(s.optString("title", "?")), LinearLayout.LayoutParams(0, -2, 1f))
        val monitored = s.optBoolean("monitored")
        val missing = missingCount(s)
        val badge = when {
            !monitored -> UiKit.badge(act, F.tr("Unmonitored"), AppTheme.textMuted())
            missing > 0 -> UiKit.badge(act, F.tf("{0} missing", missing), AppTheme.warning())
            else -> null
        }
        if (badge != null) top.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        tx.addView(top)
        val st = s.optJSONObject("statistics")
        val files = st?.optInt("episodeFileCount") ?: 0
        val eps = st?.optInt("episodeCount") ?: 0
        val seasons = st?.optInt("seasonCount") ?: (s.optJSONArray("seasons")?.length() ?: 0)
        val size = st?.optLong("sizeOnDisk") ?: 0L
        val next = F.parseIso(str(s, "nextAiring"))
        tx.addView(rowMeta(F.joinDot(if (s.optInt("year") > 0) s.optInt("year").toString() else "",
            F.tr(F.capitalize(str(s, "status"))), str(s, "network"),
            if (next > 0) F.tf("Next {0}", F.relTime(next)) else "")))
        tx.addView(UiKit.singleLine(UiKit.caption(act, F.joinDot(
            if (seasons == 1) F.tr("1 season") else F.tf("{0} seasons", seasons),
            F.tf("{0}/{1} episodes", files, eps), if (size > 0) F.size(size) else ""))))
        if (eps > 0) {
            val pct = Math.round(files * 100.0 / eps).toInt()
            val color = if (!monitored) AppTheme.textMuted() else if (files >= eps) AppTheme.success() else AppTheme.accent()
            tx.addView(UiKit.progress(act, pct, color))
        }
        row.addView(tx, textLp(12, 0))
        row.setOnClickListener { openSeries(s.optInt("id")) }
        return row
    }

    // ================================================================== series detail

    private fun loadDetail(keepScroll: Boolean) {
        val g = gen
        val id = detailId
        if (!keepScroll) showLoading("Loading series…")
        async({ api -> JSONObject().put("series", api.series(id)).put("episodes", api.episodes(id)) }, { t ->
            if (g != gen || detailId != id) return@async
            if (keepScroll && detailShown) toast(errorText(t)) else showFailure(t, "Could not load the series")
        }) { pack ->
            if (g != gen || detailId != id) return@async
            val s = pack.optJSONObject("series")
            if (s == null) {
                showState(errorCard("Could not load the series", "Series not found."))
                return@async
            }
            val y = scroll.scrollY
            renderDetail(s, pack.optJSONArray("episodes") ?: JSONArray())
            if (keepScroll) scroll.post { scroll.scrollTo(0, y) }
        }
    }

    /** Reloads the open series in place (after monitor changes, deletions...). */
    private fun reloadDetail() {
        if (detailId <= 0) return
        gen++
        loadDetail(detailShown)
    }

    private fun renderDetail(s: JSONObject, episodes: JSONArray) {
        val id = s.optInt("id")
        val shell = UiKit.column(act)
        shell.addView(backChip())

        val card = card()
        val head = UiKit.row(act)
        head.gravity = Gravity.TOP
        head.addView(poster(s, 92), posterLp(92))
        val info = UiKit.column(act)
        info.addView(UiKit.title(act, s.optString("title", "?")).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        })
        info.addView(UiKit.caption(act, F.joinDot(if (s.optInt("year") > 0) s.optInt("year").toString() else "",
            F.tr(F.capitalize(str(s, "status"))), str(s, "network"),
            if (s.optInt("runtime") > 0) F.tf("{0} min", s.optInt("runtime")) else "")).apply { setPadding(0, dp(4), 0, 0) })
        val st = s.optJSONObject("statistics")
        if (st != null) {
            info.addView(UiKit.caption(act, F.joinDot(F.tf("{0}/{1} episodes", st.optInt("episodeFileCount"), st.optInt("episodeCount")),
                if (st.optLong("sizeOnDisk") > 0) F.size(st.optLong("sizeOnDisk")) else "")).apply { setPadding(0, dp(2), 0, 0) })
        }
        val next = F.parseIso(str(s, "nextAiring"))
        if (next > 0) info.addView(UiKit.caption(act, F.tf("Next episode {0}", F.dateTime(next))).apply { setPadding(0, dp(2), 0, 0) })
        val missing = missingCount(s)
        val badge = when {
            !s.optBoolean("monitored") -> UiKit.badge(act, F.tr("Unmonitored"), AppTheme.textMuted())
            missing > 0 -> UiKit.badge(act, F.tf("{0} missing", missing), AppTheme.warning())
            st != null && st.optInt("episodeCount") > 0 -> UiKit.badge(act, F.tr("Complete"), AppTheme.success())
            else -> null
        }
        if (badge != null) info.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        head.addView(info, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
        card.addView(head)

        val ov = str(s, "overview")
        if (ov.isNotEmpty()) {
            val o = UiKit.body(act, ov)
            o.maxLines = 4
            o.ellipsize = TextUtils.TruncateAt.END
            o.setPadding(0, dp(12), 0, 0)
            o.setOnClickListener { o.maxLines = if (o.maxLines == 4) Int.MAX_VALUE else 4 }
            card.addView(o)
        }
        val path = str(s, "path")
        if (path.isNotEmpty()) card.addView(UiKit.mono(act, path).apply {
            textSize = 11.5f
            setTextColor(AppTheme.textMuted())
            setPadding(0, dp(10), 0, 0)
        })

        val monSw = switchRow(card, "Monitored", "Sonarr searches for and grabs monitored episodes.", s.optBoolean("monitored"))
        bindMonitorSwitch(monSw, { api, on -> api.putSeries(copyWith(s, "monitored", on)) }) { on ->
            series = null
            toast(if (on) "Monitoring on" else "Monitoring off")
            reloadDetail()
        }

        val search = UiKit.primary(act, F.tr("Automatic search"), null)
        search.setOnClickListener { action(search, "Search started for monitored episodes.") { api -> api.searchSeries(id) } }
        val refreshBtn = UiKit.outline(act, F.tr("Refresh"), null)
        refreshBtn.setOnClickListener { action(refreshBtn, "Refresh queued.") { api -> api.refreshSeries(id) } }
        val rescan = UiKit.outline(act, F.tr("Rescan"), null)
        rescan.setOnClickListener { action(rescan, "Disk rescan queued.") { api -> api.rescanSeries(id) } }
        card.addView(UiKit.buttonRow(act, search, refreshBtn, rescan))
        card.addView(UiKit.buttonRow(act, UiKit.danger(act, F.tr("Delete series")) { if (!debounce()) confirmDeleteSeries(s) }))
        shell.addView(card)

        // seasons, newest first
        val seasonMap = TreeMap<Int, JSONObject>(Comparator.reverseOrder())
        objects(s.optJSONArray("seasons")).forEach { seasonMap[it.optInt("seasonNumber")] = it }
        val bySeason = HashMap<Int, MutableList<JSONObject>>()
        for (e in objects(episodes)) {
            val sn = e.optInt("seasonNumber")
            bySeason.getOrPut(sn) { ArrayList() }.add(e)
            if (!seasonMap.containsKey(sn)) seasonMap[sn] = JSONObject()
        }
        if (seasonMap.isNotEmpty()) shell.addView(overline("Seasons").apply { setPadding(dp(4), dp(4), 0, dp(8)) })
        for ((sn, so) in seasonMap) shell.addView(seasonCard(s, sn, so, bySeason[sn] ?: ArrayList()))
        showState(shell)
        detailShown = true
    }

    private fun seasonCard(s: JSONObject, seasonNo: Int, seasonObj: JSONObject, eps: List<JSONObject>): View {
        val id = s.optInt("id")
        val card = card()
        val now = System.currentTimeMillis()
        val have = eps.count { it.optBoolean("hasFile") }
        val bytes = eps.sumOf { it.optJSONObject("episodeFile")?.optLong("size") ?: 0L }
        val aired = eps.count { e -> e.optBoolean("hasFile") || F.parseIso(str(e, "airDateUtc")).let { it in 1..now } }
        val label = if (seasonNo == 0) F.tr("Specials") else F.tf("Season {0}", seasonNo)

        val top = UiKit.row(act)
        val tx = UiKit.column(act)
        tx.addView(UiKit.subtitle(act, label))
        tx.addView(UiKit.caption(act, F.joinDot(F.tf("{0} of {1} episodes", have, eps.size), if (bytes > 0) F.size(bytes) else ""))
            .apply { setPadding(0, dp(2), 0, 0) })
        top.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) })
        val sw = UiStyle.newSwitch(act)
        sw.isChecked = seasonObj.optBoolean("monitored")
        UiStyle.styleSwitch(act, sw)
        top.addView(sw)
        card.addView(top)
        if (aired > 0) {
            val pct = Math.round(have * 100.0 / aired).toInt()
            card.addView(UiKit.progress(act, pct, if (!seasonObj.optBoolean("monitored")) AppTheme.textMuted()
            else if (have >= aired) AppTheme.success() else AppTheme.accent()))
        }
        bindMonitorSwitch(sw, { api, on ->
            val copy = JSONObject(s.toString())
            objects(copy.optJSONArray("seasons")).forEach { if (it.optInt("seasonNumber") == seasonNo) it.put("monitored", on) }
            api.putSeries(copy)
        }) { on ->
            series = null
            toast(if (on) "Season monitored." else "Season unmonitored.")
            reloadDetail()
        }

        val search = UiKit.outline(act, F.tr("Automatic"), null)
        search.setOnClickListener { action(search, "Season search started.") { api -> api.searchSeason(id, seasonNo) } }
        val releases = UiKit.outline(act, F.tr("Manual")) {
            if (!debounce()) showReleases(s.optString("title", "") + " · " + label) { api -> api.releasesForSeason(id, seasonNo) }
        }
        val toggle = UiKit.tonal(act, F.tr(if (seasonNo in expandedSeasons) "Hide" else "Episodes"), null)
        card.addView(UiKit.buttonRow(act, search, releases, toggle))

        val list = UiKit.column(act)
        card.addView(list, LinearLayout.LayoutParams(-1, -2))
        val fill = {
            list.removeAllViews()
            if (seasonNo in expandedSeasons) {
                list.addView(UiKit.space(act, 8))
                eps.sortedByDescending { it.optInt("episodeNumber") }.forEachIndexed { i, e ->
                    if (i > 0) list.addView(separator(8))
                    list.addView(episodeRow(s, e), LinearLayout.LayoutParams(-1, -2))
                }
            }
        }
        toggle.setOnClickListener {
            if (!expandedSeasons.remove(seasonNo)) expandedSeasons.add(seasonNo)
            toggle.text = F.tr(if (seasonNo in expandedSeasons) "Hide" else "Episodes")
            fill()
        }
        fill()
        return card
    }

    private fun episodeCode(e: JSONObject) =
        String.format(Locale.US, "S%02dE%02d", e.optInt("seasonNumber"), e.optInt("episodeNumber"))

    private fun episodeRow(s: JSONObject, e: JSONObject): View {
        val row = listRow()
        row.setPadding(dp(8), dp(10), dp(4), dp(10))
        val tx = UiKit.column(act)
        val et = str(e, "title")
        tx.addView(rowTitle(e.optInt("episodeNumber").toString() + " · " + et.ifEmpty { F.tr("TBA") }))
        val status = rowMeta("")
        bindEpisodeStatus(status, e)
        tx.addView(status)
        row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        val sw = UiStyle.newSwitch(act)
        sw.isChecked = e.optBoolean("monitored")
        UiStyle.styleSwitch(act, sw)
        row.addView(sw)
        val epId = e.optInt("id")
        bindMonitorSwitch(sw, { api, on -> api.monitorEpisodes(intArrayOf(epId), on) }) { on -> e.put("monitored", on) }
        row.setOnClickListener { if (!debounce()) showEpisodeActions(s, e) }
        return row
    }

    private fun bindEpisodeStatus(status: TextView, e: JSONObject) {
        val air = F.parseIso(str(e, "airDateUtc"))
        val file = e.optJSONObject("episodeFile")
        val (text, color) = when {
            e.optBoolean("hasFile") -> F.joinDot(F.tr("Downloaded"), qualityName(file),
                if ((file?.optLong("size") ?: 0) > 0) F.size(file!!.optLong("size")) else "") to AppTheme.success()
            air > System.currentTimeMillis() -> F.tf("Airs {0}", F.dateTime(air)) to AppTheme.textMuted()
            air <= 0 && str(e, "airDate").isEmpty() -> F.tr("Air date unknown") to AppTheme.textMuted()
            !e.optBoolean("monitored") -> F.joinDot(F.tr("Unmonitored"), if (air > 0) F.tf("Aired {0}", F.date(air)) else "") to AppTheme.textMuted()
            else -> F.joinDot(F.tr("Missing"), if (air > 0) F.tf("Aired {0}", F.date(air)) else "") to AppTheme.warning()
        }
        status.text = text
        status.setTextColor(color)
    }

    private fun showEpisodeActions(s: JSONObject, e: JSONObject) {
        val epId = e.optInt("id")
        val code = episodeCode(e)
        val sheet = Sheet(code + " · " + str(e, "title"), s.optString("title", ""))
        val cap = UiKit.caption(act, "")
        bindEpisodeStatus(cap, e)
        sheet.add(cap)
        val ov = str(e, "overview")
        if (ov.isNotEmpty()) sheet.add(UiKit.body(act, ov).apply { setPadding(0, dp(8), 0, 0) })
        val search = UiKit.primary(act, F.tr("Automatic search"), null)
        search.setOnClickListener { action(search, "Episode search started.", { sheet.dismiss() }) { api -> api.searchEpisode(epId) } }
        val releases = UiKit.outline(act, F.tr("Manual search")) {
            sheet.dismiss()
            showReleases(s.optString("title", "") + " · " + code) { api -> api.releasesForEpisode(epId) }
        }
        sheet.box.addView(UiKit.buttonRow(act, search, releases))
        val file = e.optJSONObject("episodeFile")
        if (e.optBoolean("hasFile") && file != null && file.optInt("id") > 0) {
            val fileId = file.optInt("id")
            val rel = str(file, "relativePath")
            if (rel.isNotEmpty()) sheet.add(UiKit.mono(act, rel).apply {
                textSize = 11.5f
                setTextColor(AppTheme.textMuted())
                setPadding(0, dp(12), 0, 0)
            })
            sheet.box.addView(UiKit.buttonRow(act, UiKit.danger(act, F.tr("Delete file")) {
                sheet.dismiss()
                confirm("Delete file?", "Delete the downloaded file of this episode from disk? This cannot be undone.", "Delete", true) {
                    action(null, "File deleted.", { reloadDetail() }) { api -> api.deleteEpisodeFile(fileId) }
                }
            }))
        }
        sheet.show()
    }

    private fun confirmDeleteSeries(s: JSONObject) {
        val sheet = Sheet("Delete series", s.optString("title", ""))
        sheet.add(UiKit.body(act, F.tr("The series is removed from Sonarr. Its files stay on disk unless you choose to delete them.")))
        val files = switchRow(sheet.box, "Also delete the files on disk", null, false)
        sheet.buttons("Delete", destructive = true) {
            val id = s.optInt("id")
            val df = files.isChecked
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
        async({ api -> api.calendar(start, end) }, { t -> if (g == gen) showFailure(t, "Could not load the calendar") }) { arr ->
            if (g != gen) return@async
            val eps = objects(arr)
            if (eps.isEmpty()) {
                showEmpty("Nothing scheduled", "No monitored episodes air in the next three weeks.")
                return@async
            }
            val byDay = TreeMap<String, MutableList<Pair<JSONObject, Long>>>()
            for (e in eps) {
                val air = F.parseIso(str(e, "airDateUtc"))
                val day = if (air > 0) F.date(air) else str(e, "airDate").ifEmpty { "?" }
                byDay.getOrPut(day) { ArrayList() }.add(e to air)
            }
            val shell = UiKit.column(act)
            val today = F.date(System.currentTimeMillis())
            for ((day, list) in byDay) {
                val h = overline(dayLabel(day))
                if (day == today) h.setTextColor(AppTheme.accent())
                h.setPadding(dp(4), dp(4), 0, dp(8))
                shell.addView(h)
                val card = listCard()
                list.sortedBy { it.second }.forEachIndexed { i, (e, air) ->
                    if (i > 0) card.addView(separator())
                    card.addView(calendarRow(e, air), LinearLayout.LayoutParams(-1, -2))
                }
                shell.addView(card)
            }
            showState(shell)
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

    private fun calendarRow(e: JSONObject, air: Long): View {
        val s = e.optJSONObject("series")
        val row = listRow()
        row.addView(poster(s, 32), posterLp(32))
        val tx = UiKit.column(act)
        tx.addView(rowTitle(s?.optString("title", "?") ?: "?"))
        val et = str(e, "title")
        tx.addView(rowMeta(F.joinDot(episodeCode(e), et.ifEmpty { F.tr("TBA") })))
        row.addView(tx, textLp())
        val has = e.optBoolean("hasFile")
        val aired = air > 0 && air <= System.currentTimeMillis()
        row.addView(when {
            has -> UiKit.badge(act, F.tr("Downloaded"), AppTheme.success())
            aired -> UiKit.badge(act, F.tr("Missing"), AppTheme.warning())
            else -> UiKit.badge(act, if (air > 0) F.time(air) else F.tr("Upcoming"), AppTheme.accent())
        })
        val sid = s?.optInt("id") ?: 0
        if (sid > 0) row.setOnClickListener { openItem(sid) } else row.isClickable = false
        return row
    }

    // ================================================================== queue / history hooks

    override fun fetchQueue(api: SonarrApi): JSONObject = api.queue(1, 100)
    override fun queueTitle(r: JSONObject) = r.optJSONObject("series")?.optString("title", "") ?: str(r, "title")
    override fun queueSubtitle(r: JSONObject) = r.optJSONObject("episode")?.let { episodeCode(it) + " · " + str(it, "title") } ?: ""

    override fun showRemoveQueue(id: Int, title: String) {
        val s = Sheet("Remove from queue", title)
        val client = switchRow(s.box, "Remove from the download client", "Also deletes the partial download.", true)
        val block = switchRow(s.box, "Add the release to the blocklist", "Sonarr will not grab this release again.", false)
        val replace = switchRow(s.box, "Search for a replacement", "Only applies when blocklisting.", true)
        var rm: Button? = null
        rm = s.buttons("Remove", destructive = true) {
            val rc = client.isChecked
            val bl = block.isChecked
            val skip = !replace.isChecked
            action(rm, "Removed from the queue.", {
                s.dismiss()
                loadQueue(true)
            }) { api -> api.removeQueueItem(id, rc, bl, skip) }
        }
        s.show()
    }

    override fun fetchHistory(api: SonarrApi, page: Int): JSONObject = api.history(page, PAGE_SIZE)
    override fun historyTitle(r: JSONObject) = r.optJSONObject("series")?.optString("title", "?") ?: "?"
    override fun historyMeta(r: JSONObject) = r.optJSONObject("episode")?.let { episodeCode(it) } ?: ""
    override fun historyItemId(r: JSONObject) = r.optJSONObject("series")?.optInt("id") ?: r.optInt("seriesId")
    override fun grab(api: SonarrApi, release: JSONObject) = api.grabRelease(release)

    // ================================================================== wanted

    private fun loadWanted() {
        val g = gen
        val pg = page
        showLoading("Loading missing episodes…")
        async({ api -> api.wantedMissing(pg, PAGE_SIZE) }, { t -> if (g == gen) showFailure(t, "Could not load missing episodes") }) { o ->
            if (g != gen) return@async
            val total = o.optInt("totalRecords")
            val recs = objects(o.optJSONArray("records"))
            if (recs.isEmpty()) {
                showEmpty("Nothing missing", "Every monitored episode that has aired is downloaded.")
                return@async
            }
            val shell = UiKit.column(act)
            val bar = UiKit.row(act)
            bar.setPadding(dp(4), 0, 0, dp(8))
            bar.addView(overline(if (total == 1) F.tr("1 missing episode") else F.tf("{0} missing episodes", total))
                .apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            val all = compact(UiKit.tonal(act, F.tr("Search all"), null))
            all.setOnClickListener {
                confirm("Search all missing?", "Ask Sonarr to search for every monitored missing episode? This can hit your indexers hard.",
                    "Search") { action(all, "Search started.") { api -> api.searchAllMissing() } }
            }
            bar.addView(all, LinearLayout.LayoutParams(-2, dp(34)))
            shell.addView(bar)
            val card = listCard()
            recs.forEachIndexed { i, r ->
                if (i > 0) card.addView(separator())
                card.addView(wantedRow(r), LinearLayout.LayoutParams(-1, -2))
            }
            shell.addView(card)
            pager(shell, pg, total, PAGE_SIZE) { goPage(it) }
            showState(shell)
        }
    }

    private fun wantedRow(e: JSONObject): View {
        val row = listRow()
        val s = e.optJSONObject("series")
        val tx = UiKit.column(act)
        tx.addView(rowTitle(s?.optString("title", "?") ?: "?"))
        val air = F.parseIso(str(e, "airDateUtc"))
        tx.addView(rowMeta(F.joinDot(episodeCode(e), str(e, "title").ifEmpty { F.tr("TBA") },
            if (air > 0) F.tf("Aired {0}", F.date(air)) else "")))
        row.addView(tx, textLp(0, 10))
        val epId = e.optInt("id")
        val title = (s?.optString("title", "") ?: "") + " · " + episodeCode(e)
        row.addView(compact(UiKit.outline(act, F.tr("Manual")) {
            if (!debounce()) showReleases(title) { api -> api.releasesForEpisode(epId) }
        }), LinearLayout.LayoutParams(-2, dp(32)).apply { marginEnd = dp(6) })
        val auto = compact(UiKit.tonal(act, F.tr("Automatic"), null))
        auto.setOnClickListener {
            action(auto, "Episode search started.", {
                auto.text = F.tr("Queued")
                setBusy(auto, true)
            }) { api -> api.searchEpisode(epId) }
        }
        row.addView(auto, LinearLayout.LayoutParams(-2, dp(32)))
        val sid = s?.optInt("id") ?: 0
        if (sid > 0) row.setOnClickListener { openItem(sid) }
        return row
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

    private fun renderAuto() {
        val shell = UiKit.column(act)
        val card = card()
        card.addView(overline("Missing episode search"))
        val sw = switchRow(card, "Search missing episodes automatically",
            "Ask Sonarr to search every monitored missing episode on a fixed interval.", AutomationPrefs.isSonarrMissingEnabled(act))
        sw.setOnCheckedChangeListener { _, checked ->
            AutomationPrefs.setSonarrMissingEnabled(act, checked)
            toast(if (checked) "Auto search on." else "Auto search off.")
        }
        card.addView(UiKit.caption(act, F.tr("Interval (minutes)")).apply { setPadding(0, dp(14), 0, dp(6)) })
        val period = UiKit.row(act)
        val input = UiKit.input(act, AutomationPrefs.DEFAULT_SONARR_MINUTES.toString())
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.setText(AutomationPrefs.getSonarrMissingMinutes(act).toString())
        period.addView(input, LinearLayout.LayoutParams(0, dp(44), 1f))
        val save = UiKit.tonal(act, F.tr("Save"), null)
        period.addView(save, LinearLayout.LayoutParams(-2, dp(44)).apply { marginStart = dp(8) })
        val dirty = UiStyle.bindDirty(save, input) { AutomationPrefs.getSonarrMissingMinutes(act).toString() }
        save.setOnClickListener {
            AutomationPrefs.setSonarrMissingMinutes(act, input.text.toString().trim().toIntOrNull() ?: AutomationPrefs.DEFAULT_SONARR_MINUTES)
            input.setText(AutomationPrefs.getSonarrMissingMinutes(act).toString())
            dirty.run()
            toast(F.tf("Saved: every {0} min", AutomationPrefs.getSonarrMissingMinutes(act)))
        }
        card.addView(period)
        card.addView(UiKit.caption(act, F.tf("Between {0} and {1} minutes.", AutomationPrefs.MIN_SONARR_MINUTES,
            AutomationPrefs.MAX_SONARR_MINUTES)).apply { setPadding(0, dp(6), 0, 0) })
        shell.addView(card)

        val statusCard = card()
        statusCard.addView(overline("Last run"))
        val status = UiKit.body(act, "")
        val last = AutomationPrefs.getSonarrMissingLastRun(act)
        status.text = if (last > 0) F.dateTime(last) + "\n" + F.tr(AutomationPrefs.getSonarrMissingLastSummary(act))
        else F.tr("Not run yet. Checked every 5 minutes while Sonarr is running.")
        statusCard.addView(status)
        val preview = UiKit.outline(act, F.tr("Preview"), null)
        val now = UiKit.primary(act, F.tr("Search now"), null)
        preview.setOnClickListener { runAuto(true, status, preview, now) }
        now.setOnClickListener { runAuto(false, status, preview, now) }
        statusCard.addView(UiKit.buttonRow(act, preview, now))
        shell.addView(statusCard)
        shell.addView(UiKit.caption(act, F.tr("Only monitored episodes are searched. Keep Prowlarr and Transmission running. Very short intervals can get you rate-limited by indexers."))
            .apply { setPadding(dp(4), 0, dp(4), 0) })
        showState(shell)
    }

    private fun runAuto(dryRun: Boolean, status: TextView, a: Button, b: Button) {
        status.text = F.tr(if (dryRun) "Checking…" else "Searching…")
        setBusy(a, true)
        setBusy(b, true)
        async({ _ -> SonarrMissingSearch.run(act, dryRun) }, { t ->
            setBusy(a, false)
            setBusy(b, false)
            status.text = F.tf("Failed: {0}", errorText(t))
        }, slow = true) { res ->
            setBusy(a, false)
            setBusy(b, false)
            status.text = F.tr(res ?: "Done")
        }
    }
}
