package com.jellyarr.app

import android.app.Activity
import android.graphics.Typeface
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.jellyarr.app.services.TransmissionApi
import com.jellyarr.app.services.TransmissionApi.Companion.ST_CHECKING
import com.jellyarr.app.services.TransmissionApi.Companion.ST_CHECK_WAIT
import com.jellyarr.app.services.TransmissionApi.Companion.ST_DOWNLOADING
import com.jellyarr.app.services.TransmissionApi.Companion.ST_DOWNLOAD_WAIT
import com.jellyarr.app.services.TransmissionApi.Companion.ST_SEEDING
import com.jellyarr.app.services.TransmissionApi.Companion.ST_SEED_WAIT
import com.jellyarr.app.services.TransmissionApi.Companion.ST_STOPPED
import com.jellyarr.app.ui.F
import com.jellyarr.app.ui.ServiceScreen
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * "Transmission" tab: a native client for the local Transmission daemon.
 *
 * - Torrents: the live list (polled every 3 s only while on screen; rows are updated in place so the scroll position
 *   stays put), filters with counts, debounced search, sort, a long-press action menu and a detail page with files
 *   (wanted / priority), peers, trackers, info and actions.
 * - Add: magnet links / URLs / info hashes with an optional folder and start-paused.
 * - Speed: live rates, alternative (turtle) limits, global limits and statistics.
 * - Settings: folders, seeding, peers and queues, DHT/PEX/LPD, encryption, blocklist, port test.
 * - History & cleanup: hosts the app's Download Center, injected through [setCenterView].
 */
class TransmissionTabView(activity: Activity) :
    ServiceScreen<TransmissionApi>(activity, "Transmission", "Connecting…", SECTIONS) {

    private var detailId = 0
    private var detailTab = D_FILES
    private var pollPending = false
    private var pollAgain = false
    private var versionRequested = false
    private var version = ""

    // torrents list
    private var torrents: JSONArray? = null
    private var filter = F_ALL
    private val prefs = act.getSharedPreferences("transmission_tab", Activity.MODE_PRIVATE)
    private var sortKey = prefs.getInt("sort", 1)
    private var sortDesc = prefs.getBoolean("sort_desc", true)
    private var query = ""
    private var listShell: LinearLayout? = null
    private var rowsCard: LinearLayout? = null
    private var filterChipViews: List<TextView>? = null
    private var styledFilter = -1
    private var countView: TextView? = null
    private var banner: LinearLayout? = null
    private var bannerText: TextView? = null
    private var sortButton: Button? = null
    private var emptyKey: String? = null
    private val rowHolders = HashMap<Int, RowHolder>()
    private val rowOrder = ArrayList<Int>()
    private val busyIds = HashSet<Int>()
    private var failureShown = false

    private var detail: DetailHolder? = null

    // speed
    private var liveDown: TextView? = null
    private var liveUp: TextView? = null
    private var liveCounts: TextView? = null

    // History & cleanup (Download Center)
    private var centerView: View? = null
    private var centerRefresh: Runnable? = null

    init {
        addHeaderAction("Add Torrent") { go(S_ADD) }
    }

    // ================================================================== contract

    override fun api(): TransmissionApi = TransmissionApi.get(act)

    override val tickMs: Long = 3000L
    override fun wantsTick() = detailId > 0 || section == S_TORRENTS || section == S_SPEED
    override fun onTick() = requestSilent()
    override fun inDetail() = detailId > 0

    override fun onLeaveSection() {
        detailId = 0
        detail = null
    }

    override fun onBack(): Boolean {
        if (detailId > 0) {
            detailId = 0
            detail = null
            refresh()
            return true
        }
        if (section != S_TORRENTS) {
            go(S_TORRENTS)
            return true
        }
        return false
    }

    override fun refresh() {
        gen++
        renderNav()
        liveDown = null
        liveUp = null
        liveCounts = null
        val id = detailId
        if (id > 0) {
            val d = detail
            loadDetail(d != null && d.id == id && d.root.parent === content)
        } else {
            detail = null
            when (section) {
                S_TORRENTS -> loadTorrents(false)
                S_ADD -> renderAdd()
                S_SPEED -> loadSpeed()
                S_CENTER -> renderCenter()
                else -> loadSettings()
            }
        }
        syncTicker()
    }

    /** Hosts the app's Download Center (history / clear / cleanup) as the "History & cleanup" section. */
    fun setCenterView(v: View?, refreshAction: Runnable?) {
        centerView = v
        centerRefresh = refreshAction
    }

    override fun clearRefs() {
        listShell = null
        rowsCard = null
        filterChipViews = null
        styledFilter = -1
        countView = null
        banner = null
        bannerText = null
        sortButton = null
        emptyKey = null
        rowHolders.clear()
        rowOrder.clear()
        failureShown = false
    }

    override fun errorText(t: Throwable): String = when {
        TransmissionApi.isNotRunning(t) -> F.tr("Transmission is not running")
        TransmissionApi.isAuthError(t) -> F.tr(TransmissionApi.AUTH_FAILED)
        else -> F.firstLine(t)
    }

    // ================================================================== polling

    /** Refreshes the current live screen without a loading state; never stacks requests. */
    private fun requestSilent() {
        when {
            detailId > 0 -> loadDetail(true)
            section == S_TORRENTS -> loadTorrents(true)
            section == S_SPEED -> tickSpeed()
        }
    }

    private fun beginPoll(): Boolean {
        if (pollPending) {
            pollAgain = true
            return false
        }
        pollPending = true
        return true
    }

    private fun pollDone() {
        pollPending = false
        if (pollAgain) {
            pollAgain = false
            main.postDelayed({ if (wantsTick() && isLive()) requestSilent() }, 150)
        }
    }

    private fun showFailure(t: Throwable, what: String) {
        val v: View = when {
            TransmissionApi.isNotRunning(t) -> {
                setText(headerSub, F.tr("Not running"))
                offlineCard("transmission", "Transmission", {
                    try {
                        api().sessionGet(); true
                    } catch (e: Throwable) {
                        TransmissionApi.isAuthError(e)
                    }
                })
            }
            TransmissionApi.isAuthError(t) -> {
                setText(headerSub, F.tr("Login failed"))
                errorCard("Transmission login failed", "Check the account in Settings > Security & Identity, then retry.")
            }
            else -> {
                setText(headerSub, F.tr("Offline"))
                errorCard(what, F.firstLine(t))
            }
        }
        showState(v)
        failureShown = true
    }

    private fun allAction(start: Boolean) {
        action(null, if (start) "All torrents resumed." else "All torrents paused.", { requestSilent() }) { api ->
            if (start) api.torrentStart(null) else api.torrentStop(null)
        }
    }

    // ================================================================== header

    private fun updateHeader(arr: JSONArray?) {
        var down = 0L
        var up = 0L
        for (t in objects(arr)) {
            down += t.optLong("rateDownload")
            up += t.optLong("rateUpload")
        }
        setHeaderSpeeds(down, up, arr?.length() ?: -1)
        if (!versionRequested) {
            versionRequested = true
            async({ api -> api.sessionGet().optString("version", "") }, { versionRequested = false }) { v ->
                val s = v.trim()
                val sp = s.indexOf(' ')
                version = if (sp > 0) s.substring(0, sp) else s
            }
        }
    }

    private fun setHeaderSpeeds(down: Long, up: Long, count: Int) {
        val sb = StringBuilder()
        if (version.isNotEmpty()) sb.append('v').append(version).append(" · ")
        sb.append("↓ ").append(F.speed(down)).append(" · ↑ ").append(F.speed(up))
        if (count >= 0) sb.append(" · ").append(if (count == 1) F.tr("1 torrent") else F.tf("{0} torrents", count))
        setText(headerSub, sb.toString())
    }

    // ================================================================== TORRENTS list

    private fun shellShown() = listShell?.parent === content

    private fun loadTorrents(silent: Boolean) {
        val g = gen
        if (silent) {
            if (!beginPoll()) return
        } else if (!shellShown()) {
            if (torrents != null) {
                buildListShell()
                fillRows()
            } else {
                showLoading("Loading torrents…")
            }
        }
        async({ api -> api.torrentList() }, { t ->
            if (silent) pollDone()
            if (g != gen || detailId > 0 || section != S_TORRENTS) return@async
            if (shellShown() && torrents != null) {
                setBanner(t)
                setText(headerSub, F.tr(if (TransmissionApi.isNotRunning(t)) "Not running" else "Offline"))
            } else if (!silent || !failureShown) {
                showFailure(t, "Could not load torrents")
            }
        }) { arr ->
            if (silent) pollDone()
            if (g != gen || detailId > 0 || section != S_TORRENTS) return@async
            torrents = arr
            if (!shellShown()) buildListShell()
            setBanner(null)
            fillRows()
            updateHeader(arr)
        }
    }

    private fun setBanner(t: Throwable?) {
        val b = banner ?: return
        if (t == null) {
            b.visibility = View.GONE
            return
        }
        setText(bannerText, if (TransmissionApi.isNotRunning(t)) F.tr("Transmission stopped responding. Showing the last known list.")
        else errorText(t))
        b.visibility = View.VISIBLE
    }

    private fun buildListShell() {
        content.removeAllViews()
        clearRefs()
        val shell = UiKit.column(act)
        listShell = shell

        val bn = UiKit.column(act)
        bn.setPadding(dp(12), dp(10), dp(12), dp(10))
        bn.background = UiKit.shape(act, AppTheme.dangerContainer(), 0, UiKit.R_INNER)
        bannerText = UiKit.body(act, "").apply { setTextColor(AppTheme.text()) }
        bn.addView(bannerText)
        bn.visibility = View.GONE
        banner = bn
        shell.addView(bn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // search + sort + bulk menu
        val bar = UiKit.row(act)
        val search = searchField("Search torrents", query) { q ->
            query = q
            fillRows()
        }
        bar.addView(search, LinearLayout.LayoutParams(0, dp(44), 1f))
        val sb = UiKit.outline(act, sortLabel()) { showSortDialog() }
        sortButton = sb
        bar.addView(sb, LinearLayout.LayoutParams(-2, dp(44)).apply { marginStart = dp(8) })
        val more = iconButton("⋮", F.tr("More")) {
            actions("All torrents", null, listOf(
                Triple("Resume All", false) { allAction(true) },
                Triple("Pause All", false) { allAction(false) },
            ))
        }
        bar.addView(more, LinearLayout.LayoutParams(dp(40), dp(44)).apply { marginStart = dp(4) })
        shell.addView(bar, LinearLayout.LayoutParams(-1, -2))

        // filter chips (counts updated in place)
        filterChipViews = filterChips(shell, FILTERS, { filter }) { f ->
            filter = f
            scroll.scrollTo(0, 0)
            fillRows()
        }
        styledFilter = filter

        countView = UiKit.overline(act, "").apply { setPadding(0, dp(12), 0, dp(8)) }
        shell.addView(countView)

        rowsCard = listCard().also { shell.addView(it) }
        content.addView(shell, LinearLayout.LayoutParams(-1, -2))
    }

    private fun sortLabel() = F.tr(SORTS[sortKey]) + if (sortDesc) " ↓" else " ↑"

    private fun showSortDialog() {
        choose("Sort by", SORTS.toList(), sortKey) { idx ->
            if (idx == sortKey) sortDesc = !sortDesc
            else {
                sortKey = idx
                sortDesc = idx != 0 && idx != 7
            }
            prefs.edit().putInt("sort", sortKey).putBoolean("sort_desc", sortDesc).apply()
            sortButton?.text = sortLabel()
            fillRows()
        }
    }

    private fun fillRows() {
        val card = rowsCard ?: return
        val all = torrents ?: return
        val counts = IntArray(FILTERS.size)
        val q = query.trim().lowercase(Locale.ROOT)
        val list = ArrayList<JSONObject>()
        for (t in objects(all)) {
            for (f in counts.indices) if (matches(t, f)) counts[f]++
            if (!matches(t, filter)) continue
            if (q.isNotEmpty() && !t.optString("name", "").lowercase(Locale.ROOT).contains(q)) continue
            list.add(t)
        }

        filterChipViews?.let { chips ->
            chips.forEachIndexed { f, c -> setText(c, F.tr(FILTERS[f]) + "  " + counts[f]) }
            if (styledFilter != filter) {
                chips.forEachIndexed { f, c -> UiKit.styleChip(act, c, f == filter) }
                styledFilter = filter
            }
        }

        val key = sortKey
        val dir = if (sortDesc) -1 else 1
        list.sortWith { a, b ->
            val c = dir * compare(a, b, key)
            if (c != 0) c else a.optInt("id").compareTo(b.optInt("id"))
        }

        setText(countView, F.tf("{0} of {1} torrents", list.size, all.length()))

        if (list.isEmpty()) {
            val k = if (all.length() == 0) "none" else "nomatch"
            if (k == emptyKey && rowOrder.isEmpty()) return
            card.removeAllViews()
            rowHolders.clear()
            rowOrder.clear()
            emptyKey = k
            if (all.length() == 0) {
                val box = UiKit.column(act)
                box.addView(UiKit.empty(act, F.tr("No torrents yet"), F.tr("Add a magnet link, a .torrent URL or an info hash.")))
                val add = UiKit.tonal(act, F.tr("Add Torrent")) { go(S_ADD) }
                box.addView(add, LinearLayout.LayoutParams(-2, dp(42)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(20)
                })
                card.addView(box, LinearLayout.LayoutParams(-1, -2))
            } else {
                card.addView(UiKit.empty(act, F.tr("No matches"), F.tr("Try another filter or search term.")),
                    LinearLayout.LayoutParams(-1, -2))
            }
            return
        }
        emptyKey = null

        val ids = list.map { it.optInt("id") }
        if (ids == rowOrder) {
            for (t in list) rowHolders[t.optInt("id")]?.bind(t)
            return
        }

        // Order or membership changed: re-attach (reusing existing rows) and keep the scroll position.
        val y = scroll.scrollY
        val old = HashMap(rowHolders)
        card.removeAllViews()
        rowHolders.clear()
        rowOrder.clear()
        list.forEachIndexed { i, t ->
            val id = t.optInt("id")
            val h = old[id] ?: RowHolder()
            if (i > 0) card.addView(separator())
            h.bind(t)
            (h.view.parent as? ViewGroup)?.removeView(h.view)
            card.addView(h.view, LinearLayout.LayoutParams(-1, -2))
            rowHolders[id] = h
            rowOrder.add(id)
        }
        scroll.post { scroll.scrollTo(0, y) }
    }

    /** One torrent row, updated in place on every poll. */
    private inner class RowHolder {
        var id = 0
        var stopped = false
        var name0 = ""
        val view: LinearLayout = UiKit.column(act)
        val name: TextView
        val quick: Button
        val metaRow: LinearLayout
        var badgeKey = ""
        val meta: TextView
        val progress: View
        var progressColor = AppTheme.accent()
        val rates: TextView
        val error: TextView

        init {
            view.setPadding(dp(12), dp(12), dp(12), dp(12))
            view.background = UiKit.rowRipple(act)
            view.isClickable = true
            view.isFocusable = true
            view.setOnClickListener { openDetail(id) }
            view.setOnLongClickListener {
                rowMenu(id, name0, stopped)
                true
            }

            val top = UiKit.row(act)
            name = rowTitle("")
            top.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            quick = compact(UiKit.outline(act, "", null))
            quick.setOnClickListener { v -> toggleTorrent(id, stopped, v) }
            top.addView(quick, LinearLayout.LayoutParams(-2, dp(32)).apply { marginStart = dp(10) })
            view.addView(top)

            metaRow = UiKit.row(act)
            metaRow.setPadding(0, dp(6), 0, 0)
            metaRow.addView(UiKit.badge(act, "", AppTheme.textMuted()))
            meta = UiKit.singleLine(UiKit.caption(act, ""))
            metaRow.addView(meta, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
            view.addView(metaRow)

            progress = UiKit.progress(act, 0, progressColor)
            view.addView(progress)

            rates = UiKit.singleLine(UiKit.caption(act, ""))
            rates.setPadding(0, dp(6), 0, 0)
            view.addView(rates)

            error = UiKit.caption(act, "")
            error.maxLines = 2
            error.ellipsize = TextUtils.TruncateAt.END
            error.setPadding(0, dp(4), 0, 0)
            error.visibility = View.GONE
            view.addView(error)
        }

        fun bind(t: JSONObject) {
            id = t.optInt("id")
            stopped = t.optInt("status") == ST_STOPPED
            name0 = t.optString("name", "?")
            setText(name, name0)
            setText(quick, F.tr(if (stopped) "Resume" else "Pause"))
            val busy = id in busyIds
            if (quick.isEnabled == busy) setBusy(quick, busy)

            val label = statusLabel(t)
            val color = stateColor(t)
            val key = "$label|$color"
            if (key != badgeKey) {
                badgeKey = key
                metaRow.removeViewAt(0)
                metaRow.addView(UiKit.badge(act, F.tr(label), color), 0)
            }
            val pct = progressOf(t)
            setText(meta, sizeLine(t, pct))
            progressColor = updateProgress(progress, pct * 100.0, color, progressColor)
            setText(rates, rateLine(t))
            bindError(error, t)
        }
    }

    /** Long-press menu on a row: the common actions without opening the detail page. */
    private fun rowMenu(id: Int, name: String, stopped: Boolean) {
        if (id <= 0 || debounce()) return
        val ids = intArrayOf(id)
        actions(name, null, listOf(
            Triple(if (stopped) "Resume" else "Pause", false) {
                action(null, if (stopped) "Resumed." else "Paused.", { requestSilent() }) { api ->
                    if (stopped) api.torrentStart(ids) else api.torrentStop(ids)
                }
            },
            Triple("Start now (skip the queue)", false) {
                action(null, "Started.", { requestSilent() }) { api -> api.torrentStartNow(ids) }
            },
            Triple("Verify", false) {
                action(null, "Verifying local data…", { requestSilent() }) { api -> api.torrentVerify(ids) }
            },
            Triple("Reannounce", false) {
                action(null, "Reannounce requested.", { requestSilent() }) { api -> api.torrentReannounce(ids) }
            },
            Triple("Details", false) { openDetail(id) },
            Triple("Remove…", true) { showRemoveDialog(id, name) },
        ))
    }

    private fun bindError(error: TextView, t: JSONObject) {
        val e = t.optInt("error")
        val es = t.optString("errorString", "")
        if (e != TransmissionApi.ERR_NONE && es.isNotEmpty()) {
            val warn = e == TransmissionApi.ERR_TRACKER_WARNING
            setText(error, (if (warn) F.tr("Tracker warning") + ": " else "") + es)
            error.setTextColor(if (warn) AppTheme.warning() else AppTheme.danger())
            error.visibility = View.VISIBLE
        } else if (error.visibility != View.GONE) {
            error.visibility = View.GONE
        }
    }

    private fun toggleTorrent(id: Int, wasStopped: Boolean, button: View) {
        val ids = intArrayOf(id)
        busyIds.add(id)
        setBusy(button, true)
        async({ api -> if (wasStopped) api.torrentStart(ids) else api.torrentStop(ids) }, { t ->
            busyIds.remove(id)
            setBusy(button, false)
            toast(errorText(t))
        }) {
            busyIds.remove(id)
            setBusy(button, false)
            requestSilent()
        }
    }

    /** Entry points for the Downloads screen: open one of this screen's sections, or one torrent's page. */
    fun showAdd() { onLeaveSection(); go(S_ADD) }
    fun showSettings() { onLeaveSection(); go(S_SETTINGS) }
    fun showHistory() { onLeaveSection(); go(S_CENTER) }
    fun showTorrent(id: Int) { onLeaveSection(); section = S_TORRENTS; openDetail(id) }

    private fun openDetail(id: Int) {
        if (id <= 0) return
        detailId = id
        detailTab = D_FILES
        detail = null
        scroll.scrollTo(0, 0)
        refresh()
    }

    // ================================================================== torrent DETAIL

    private fun detailShown(id: Int): Boolean {
        val d = detail
        return d != null && d.id == id && d.root.parent === content
    }

    private fun loadDetail(silent: Boolean) {
        val g = gen
        val id = detailId
        if (silent) {
            if (!beginPoll()) return
        } else {
            showLoading("Loading torrent…")
        }
        async({ api -> api.torrentDetails(id) }, { e ->
            if (silent) pollDone()
            if (g != gen || id != detailId) return@async
            if ((e.message ?: "").startsWith("Torrent not found")) {
                toast("This torrent was removed.")
                detailId = 0
                detail = null
                refresh()
            } else if (detailShown(id)) {
                setText(headerSub, F.tr(if (TransmissionApi.isNotRunning(e)) "Not running" else "Offline"))
            } else if (!silent || !failureShown) {
                showFailure(e, "Could not load the torrent")
            }
        }) { t ->
            if (silent) pollDone()
            if (g != gen || id != detailId) return@async
            if (detailShown(id)) detail?.update(t)
            else {
                content.removeAllViews()
                clearRefs()
                val d = DetailHolder(t)
                detail = d
                content.addView(d.root, LinearLayout.LayoutParams(-1, -2))
            }
        }
    }

    /** Runs a torrent command with [trigger] disabled, then refreshes the live screen. */
    private fun run(trigger: View?, okMsg: String?, job: (TransmissionApi) -> Unit) =
        action(trigger, okMsg, { requestSilent() }, false, job)

    /** The detail page; refreshed in place by the ticker. */
    private inner class DetailHolder(t: JSONObject) {
        val id = t.optInt("id")
        val root: LinearLayout = UiKit.column(act)
        val name: TextView
        val metaRow: LinearLayout
        var badgeKey = ""
        val meta: TextView
        val progress: View
        var progressColor = AppTheme.accent()
        val rates: TextView
        val error: TextView
        val toggle: Button
        var stopped = false
        val tabChips = ArrayList<TextView>()
        val body: LinearLayout
        var last: JSONObject = t
        var bodySignature = ""
        val files = ArrayList<FileHolder>()

        init {
            root.addView(backChip())

            val card = card()
            name = UiKit.title(act, t.optString("name", "?"))
            name.maxLines = 3
            name.ellipsize = TextUtils.TruncateAt.END
            name.setTextIsSelectable(true)
            card.addView(name)
            metaRow = UiKit.row(act)
            metaRow.setPadding(0, dp(8), 0, 0)
            metaRow.addView(UiKit.badge(act, "", AppTheme.textMuted()))
            meta = UiKit.singleLine(UiKit.caption(act, ""))
            metaRow.addView(meta, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
            card.addView(metaRow)
            progress = UiKit.progress(act, 0, progressColor)
            card.addView(progress)
            rates = UiKit.caption(act, "")
            rates.setPadding(0, dp(8), 0, 0)
            card.addView(rates)
            error = UiKit.caption(act, "")
            error.setPadding(0, dp(4), 0, 0)
            error.visibility = View.GONE
            card.addView(error)

            val ids = intArrayOf(id)
            toggle = UiKit.primary(act, "", null)
            toggle.setOnClickListener { v ->
                val wasStopped = stopped
                run(v, if (wasStopped) "Resumed." else "Paused.") { api ->
                    if (wasStopped) api.torrentStart(ids) else api.torrentStop(ids)
                }
            }
            val verify = UiKit.outline(act, F.tr("Verify")) { v -> run(v, "Verifying local data…") { it.torrentVerify(ids) } }
            val announce = UiKit.outline(act, F.tr("Reannounce")) { v -> run(v, "Reannounce requested.") { it.torrentReannounce(ids) } }
            card.addView(UiKit.buttonRow(act, toggle, verify, announce))

            val move = UiKit.outline(act, F.tr("Move")) { showMoveDialog(id, last.optString("downloadDir", "")) }
            val queue = UiKit.outline(act, F.tr("Queue")) { showQueueDialog(id) }
            val remove = UiKit.danger(act, F.tr("Remove")) { showRemoveDialog(id, last.optString("name", "")) }
            card.addView(UiKit.buttonRow(act, move, queue, remove))
            root.addView(card)

            val chips = UiKit.row(act)
            chips.setPadding(0, dp(4), 0, dp(12))
            DETAIL_TABS.forEachIndexed { i, label ->
                val c = UiKit.chip(act, F.tr(label), i == detailTab)
                c.setOnClickListener { selectTab(i) }
                tabChips.add(c)
                chips.addView(c, UiKit.chipLp(act))
            }
            root.addView(UiKit.chipScroller(act, chips), LinearLayout.LayoutParams(-1, -2))

            body = UiKit.column(act)
            root.addView(body, LinearLayout.LayoutParams(-1, -2))

            bindSummary(t)
            renderBody(t, true)
        }

        fun selectTab(ti: Int) {
            if (ti == detailTab) return
            detailTab = ti
            tabChips.forEachIndexed { i, c -> UiKit.styleChip(act, c, i == detailTab) }
            renderBody(last, true)
            requestSilent()
        }

        fun update(t: JSONObject) {
            last = t
            bindSummary(t)
            renderBody(t, false)
        }

        fun bindSummary(t: JSONObject) {
            stopped = t.optInt("status") == ST_STOPPED
            setText(name, t.optString("name", "?"))
            val label = statusLabel(t)
            val color = stateColor(t)
            val key = "$label|$color"
            if (key != badgeKey) {
                badgeKey = key
                metaRow.removeViewAt(0)
                metaRow.addView(UiKit.badge(act, F.tr(label), color), 0)
            }
            val pct = progressOf(t)
            setText(meta, sizeLine(t, pct))
            progressColor = updateProgress(progress, pct * 100.0, color, progressColor)
            setText(rates, F.joinDot(
                "↓ " + F.speed(t.optLong("rateDownload")), "↑ " + F.speed(t.optLong("rateUpload")),
                F.tr("ETA") + " " + eta(t.optLong("eta", -1)),
                F.tf("Ratio {0}", ratio(t.optDouble("uploadRatio", -1.0))),
                F.tf("Peers {0}/{1}", t.optInt("peersSendingToUs") + t.optInt("peersGettingFromUs"), t.optInt("peersConnected"))))
            bindError(error, t)
            setText(toggle, F.tr(if (stopped) "Resume" else "Pause"))
        }

        fun renderBody(t: JSONObject, force: Boolean) {
            if (detailTab == D_FILES) {
                val fl = t.optJSONArray("files")
                val st = t.optJSONArray("fileStats")
                val n = minOf(fl?.length() ?: 0, MAX_FILE_ROWS)
                if (!force && n > 0 && n == files.size && body.childCount > 0) {
                    for (i in 0 until n) fl?.optJSONObject(i)?.let { files[i].bind(it, st?.optJSONObject(i)) }
                    return
                }
                body.removeAllViews()
                files.clear()
                bodySignature = ""
                renderFiles(this, t)
                return
            }
            val sig = when (detailTab) {
                D_PEERS -> t.optJSONArray("peers").toString()
                D_TRACKERS -> t.optJSONArray("trackerStats").toString()
                else -> infoSignature(t)
            }
            if (!force && sig == bodySignature) return
            bodySignature = sig
            files.clear()
            val y = scroll.scrollY
            body.removeAllViews()
            when (detailTab) {
                D_PEERS -> renderPeers(body, t)
                D_TRACKERS -> renderTrackers(body, t)
                else -> renderInfo(body, t)
            }
            if (!force) scroll.post { scroll.scrollTo(0, y) }
        }
    }

    private fun renderFiles(dh: DetailHolder, t: JSONObject) {
        val id = t.optInt("id")
        val files = t.optJSONArray("files")
        val stats = t.optJSONArray("fileStats")
        if (files == null || files.length() == 0) {
            dh.body.addView(UiKit.empty(act, F.tr("No file list yet"), F.tr("Transmission is still fetching the torrent's metadata.")))
            return
        }
        val n = files.length()
        val all = UiKit.outline(act, F.tr("Select All"), null)
        val none = UiKit.outline(act, F.tr("Select None"), null)
        all.setOnClickListener { v -> bulkWanted(v, id, n, true) }
        none.setOnClickListener { v -> bulkWanted(v, id, n, false) }
        val bulk = UiKit.buttonRow(act, all, none)
        (bulk.layoutParams as LinearLayout.LayoutParams).apply {
            topMargin = 0
            bottomMargin = dp(12)
        }
        dh.body.addView(bulk)

        val card = listCard()
        val shown = minOf(n, MAX_FILE_ROWS)
        for (i in 0 until shown) {
            val f = files.optJSONObject(i) ?: continue
            val h = FileHolder(id, i)
            h.bind(f, stats?.optJSONObject(i))
            if (card.childCount > 0) card.addView(separator())
            card.addView(h.view, LinearLayout.LayoutParams(-1, -2))
            dh.files.add(h)
        }
        dh.body.addView(card)
        if (n > shown) {
            dh.body.addView(UiKit.caption(act, F.tf("Showing the first {0} of {1} files.", shown, n)).apply {
                setPadding(0, 0, 0, dp(8))
            })
        }
    }

    /** One file row: wanted switch, name, progress and priority. */
    private inner class FileHolder(torrentId: Int, val index: Int) {
        val view: LinearLayout = UiKit.row(act)
        val sw: Switch = UiStyle.newSwitch(act)
        val name: TextView
        val info: TextView
        val prio: Button
        var priority = 0
        var binding = false

        init {
            view.setPadding(dp(8), dp(10), dp(8), dp(10))
            UiStyle.styleSwitch(act, sw)
            view.addView(sw)

            val tx = UiKit.column(act)
            name = UiKit.text(act, "", 13.5f, AppTheme.text(), null)
            name.maxLines = 2
            name.ellipsize = TextUtils.TruncateAt.MIDDLE
            tx.addView(name)
            info = UiKit.singleLine(UiKit.caption(act, ""))
            info.setPadding(0, dp(2), 0, 0)
            tx.addView(info)
            view.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(10)
                marginEnd = dp(8)
            })

            prio = compact(UiKit.outline(act, "", null))
            prio.setOnClickListener { v ->
                choose("File priority", PRIORITIES.toList(), priority + 1) { sel ->
                    run(v, null) { api -> api.setFilePriority(torrentId, intArrayOf(index), sel - 1) }
                }
            }
            view.addView(prio, LinearLayout.LayoutParams(-2, dp(32)))

            sw.setOnCheckedChangeListener { _, checked ->
                if (binding) return@setOnCheckedChangeListener
                sw.isEnabled = false
                async({ api -> api.setFilesWanted(torrentId, intArrayOf(index), checked) }, { e ->
                    sw.isEnabled = true
                    binding = true
                    sw.isChecked = !checked
                    binding = false
                    toast(errorText(e))
                }) {
                    sw.isEnabled = true
                    name.setTextColor(if (checked) AppTheme.text() else AppTheme.textMuted())
                    requestSilent()
                }
            }
        }

        fun bind(f: JSONObject, fs: JSONObject?) {
            val len = f.optLong("length")
            val done = fs?.optLong("bytesCompleted") ?: f.optLong("bytesCompleted")
            val wanted = fs == null || fs.optBoolean("wanted", true)
            priority = (fs?.optInt("priority", 0) ?: 0).coerceIn(-1, 1)
            setText(name, f.optString("name", "?"))
            name.setTextColor(if (wanted) AppTheme.text() else AppTheme.textMuted())
            val fp = if (len > 0) done.toDouble() / len.toDouble() else 0.0
            setText(info, pct(fp) + " · " + F.size(done) + " / " + F.size(len))
            if (sw.isEnabled && sw.isChecked != wanted) {
                binding = true
                sw.isChecked = wanted
                binding = false
            }
            setText(prio, F.tr(PRIORITIES[priority + 1]))
            prio.setTextColor(if (priority > 0) AppTheme.warning() else AppTheme.text())
        }
    }

    private fun bulkWanted(button: View, id: Int, n: Int, wanted: Boolean) {
        val all = IntArray(n) { it }
        run(button, if (wanted) "All files selected." else "All files deselected.") { api -> api.setFilesWanted(id, all, wanted) }
    }

    private fun infoRow(title: String): LinearLayout = UiKit.column(act).apply {
        setPadding(dp(12), dp(12), dp(12), dp(12))
        addView(rowTitle(title))
    }

    private fun caption(parent: LinearLayout, s: String, single: Boolean = false): TextView {
        val c = UiKit.caption(act, s)
        if (single) UiKit.singleLine(c)
        c.setPadding(0, dp(2), 0, 0)
        parent.addView(c)
        return c
    }

    private fun renderPeers(body: LinearLayout, t: JSONObject) {
        val peers = objects(t.optJSONArray("peers"))
        if (peers.isEmpty()) {
            body.addView(UiKit.empty(act, F.tr("No connected peers"), null))
            return
        }
        val card = listCard()
        for (p in peers) {
            if (card.childCount > 0) card.addView(separator())
            val row = infoRow(p.optString("address", "?") + ":" + p.optInt("port"))
            val client = p.optString("clientName", "")
            caption(row, F.joinDot(client.ifEmpty { F.tr("Unknown client") }, pct(p.optDouble("progress", 0.0)),
                p.optString("flagStr", "")), true)
            caption(row, "↓ " + F.speed(p.optLong("rateToClient")) + " · ↑ " + F.speed(p.optLong("rateToPeer")))
            card.addView(row)
        }
        body.addView(card)
    }

    private fun renderTrackers(body: LinearLayout, t: JSONObject) {
        val ts = objects(t.optJSONArray("trackerStats"))
        if (ts.isEmpty()) {
            body.addView(UiKit.empty(act, F.tr("No trackers"), F.tr("This torrent relies on DHT and peer exchange.")))
            return
        }
        val card = listCard()
        for (k in ts) {
            if (card.childCount > 0) card.addView(separator())
            val host = k.optString("host", "")
            val row = infoRow(host.ifEmpty { k.optString("announce", "?") })
            val res = k.optString("lastAnnounceResult", "")
            val ok = k.optBoolean("lastAnnounceSucceeded", false)
            val announced = k.optBoolean("hasAnnounced", res.isNotEmpty())
            val l1 = caption(row, if (res.isEmpty() || !announced) F.tr("No announce yet") else res)
            if (announced && !ok && res.isNotEmpty()) l1.setTextColor(AppTheme.danger())
            val lastT = k.optLong("lastAnnounceTime")
            val nextT = k.optLong("nextAnnounceTime")
            caption(row, F.joinDot(
                F.tf("Seeds {0}", maxOf(0, k.optInt("seederCount"))),
                F.tf("Leechers {0}", maxOf(0, k.optInt("leecherCount"))),
                if (lastT > 0) F.tf("Last {0}", F.relTime(lastT * 1000L)) else null,
                if (nextT > 0) F.tf("Next {0}", F.relTime(nextT * 1000L)) else null))
            card.addView(row)
        }
        body.addView(card)
    }

    private fun renderInfo(body: LinearLayout, t: JSONObject) {
        val id = t.optInt("id")
        val c = card()
        c.addView(kvMono("Location", t.optString("downloadDir", "")))
        c.addView(kvMono("Hash", t.optString("hashString", "")))
        c.addView(kv("Added", date(t.optLong("addedDate"))))
        c.addView(kv("Completed", date(t.optLong("doneDate"))))
        c.addView(kv("Total size", F.size(t.optLong("totalSize"))))
        c.addView(kv("Downloaded", F.size(t.optLong("downloadedEver"))))
        c.addView(kv("Uploaded", F.size(t.optLong("uploadedEver"))))
        c.addView(kv("Corrupt", F.size(t.optLong("corruptEver"))))
        c.addView(kv("Pieces", t.optInt("pieceCount").toString() + " × " + F.size(t.optLong("pieceSize"))))
        c.addView(kv("Private", F.tr(if (t.optBoolean("isPrivate")) "Yes" else "No")))
        t.optString("creator", "").takeIf { it.isNotEmpty() }?.let { c.addView(kv("Created by", it)) }
        t.optString("comment", "").takeIf { it.isNotEmpty() }?.let { c.addView(kv("Comment", it)) }
        val labels = (0 until (t.optJSONArray("labels")?.length() ?: 0))
            .mapNotNull { t.optJSONArray("labels")?.optString(it, "")?.takeIf { s -> s.isNotEmpty() } }
        val labelText = labels.joinToString(", ")
        c.addView(kv("Labels", labelText))
        val unl = F.tr("Unlimited")
        c.addView(kv("Speed limits",
            (if (t.optBoolean("downloadLimited")) "↓ " + t.optInt("downloadLimit") + " kB/s" else "↓ $unl") + " · " +
                (if (t.optBoolean("uploadLimited")) "↑ " + t.optInt("uploadLimit") + " kB/s" else "↑ $unl")))

        val magnet = t.optString("magnetLink", "")
        val labelsBtn = UiKit.outline(act, F.tr("Labels")) { showLabelsDialog(id, labelText) }
        val limitsBtn = UiKit.outline(act, F.tr("Limits")) { showLimitsDialog(t) }
        val magnetBtn = UiKit.outline(act, F.tr("Copy Magnet")) {
            if (magnet.isEmpty()) toast("No magnet link available.")
            else {
                copy("magnet", magnet)
                toast("Magnet link copied.")
            }
        }
        c.addView(UiKit.buttonRow(act, labelsBtn, limitsBtn, magnetBtn))
        body.addView(c)

        val pc = card()
        pc.addView(overline("Bandwidth priority"))
        val bp = t.optInt("bandwidthPriority").coerceIn(-1, 1)
        val chips = UiKit.row(act)
        val ids = intArrayOf(id)
        PRIORITIES.forEachIndexed { i, label ->
            val value = i - 1
            val chip = UiKit.chip(act, F.tr(label), value == bp)
            chip.setOnClickListener { v ->
                if (value != bp) run(v, "Priority updated.") { api -> api.setBandwidthPriority(ids, value) }
            }
            chips.addView(chip, UiKit.chipLp(act))
        }
        pc.addView(chips)
        body.addView(pc)
    }

    private fun showMoveDialog(id: Int, currentDir: String) {
        if (debounce()) return
        val s = Sheet("Move torrent")
        val dir = field(s.box, "New location", currentDir, true, PATH_INPUT)
        val move = switchRow(s.box, "Move existing data", "Off: only point Transmission at data that is already there.", true)
        lateinit var ok: Button
        ok = s.buttons("Move") {
            val loc = dir.text.toString().trim()
            if (loc.isEmpty()) {
                toast("Enter a folder path.")
                return@buttons
            }
            val mv = move.isChecked
            setBusy(ok, true)
            async({ api -> api.torrentSetLocation(intArrayOf(id), loc, mv) }, { e ->
                setBusy(ok, false)
                toast(errorText(e))
            }, slow = true) {
                s.dismiss()
                toast("Location updated.")
                requestSilent()
            }
        }
        s.show()
    }

    private fun showQueueDialog(id: Int) {
        val ids = intArrayOf(id)
        choose("Queue", listOf("Start now (skip the queue)", "Move to top", "Move up", "Move down", "Move to bottom"), -1) { sel ->
            run(null, if (sel == 0) "Started." else "Queue updated.") { api ->
                when (sel) {
                    0 -> api.torrentStartNow(ids)
                    1 -> api.queueMoveTop(ids)
                    2 -> api.queueMoveUp(ids)
                    3 -> api.queueMoveDown(ids)
                    else -> api.queueMoveBottom(ids)
                }
            }
        }
    }

    private fun showRemoveDialog(id: Int, name: String) {
        if (debounce()) return
        val s = Sheet("Remove torrent", name)
        s.add(UiKit.body(act, F.tr("Remove only the torrent and keep its files, or delete the downloaded files too.")))
        val keep = UiKit.outline(act, F.tr("Keep Files")) {
            s.dismiss()
            doRemove(id, false)
        }
        val wipe = UiKit.danger(act, F.tr("Delete Files")) {
            s.dismiss()
            confirm("Delete files?", "Permanently delete the downloaded files from disk? This cannot be undone.", "Delete", true) {
                doRemove(id, true)
            }
        }
        s.add(UiKit.buttonRow(act, keep, wipe))
        s.add(UiKit.buttonRow(act, UiKit.outline(act, F.tr("Cancel")) { s.dismiss() }))
        s.show()
    }

    private fun doRemove(id: Int, deleteData: Boolean) {
        action(null, if (deleteData) "Torrent and files removed." else "Torrent removed.", {
            if (detailId == id) {
                detailId = 0
                detail = null
            }
            refresh()
        }) { api -> api.torrentRemove(intArrayOf(id), deleteData) }
    }

    private fun showLabelsDialog(id: Int, current: String) {
        if (debounce()) return
        val s = Sheet("Labels")
        val input = field(s.box, "Comma-separated labels", current, false, InputType.TYPE_CLASS_TEXT)
        s.buttons("Save") {
            val out = input.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            s.dismiss()
            run(null, "Labels saved.") { api -> api.setLabels(intArrayOf(id), out.toTypedArray()) }
        }
        s.show()
    }

    private fun showLimitsDialog(t: JSONObject) {
        if (debounce()) return
        val id = t.optInt("id")
        val s = Sheet("Speed limits")
        val dl = switchRow(s.box, "Limit download", null, t.optBoolean("downloadLimited"))
        val dlv = numberField(s.box, "Download limit (kB/s)", t.optInt("downloadLimit").toString())
        val ul = switchRow(s.box, "Limit upload", null, t.optBoolean("uploadLimited"))
        val ulv = numberField(s.box, "Upload limit (kB/s)", t.optInt("uploadLimit").toString())
        s.buttons("Save") {
            val dlOn = dl.isChecked
            val ulOn = ul.isChecked
            val dlK = parseInt(dlv, 0)
            val ulK = parseInt(ulv, 0)
            s.dismiss()
            run(null, "Limits saved.") { api -> api.setTorrentSpeedLimits(id, dlOn, dlK, ulOn, ulK) }
        }
        s.show()
    }

    // ================================================================== ADD

    private fun renderAdd() {
        content.removeAllViews()
        clearRefs()
        val c = card()
        c.addView(overline("Add torrent"))
        c.addView(UiKit.body(act, F.tr("Paste magnet links, .torrent URLs or info hashes, one per line.")).apply {
            setPadding(0, 0, 0, dp(10))
        })

        val links = UiKit.input(act, "magnet:?xt=urn:btih:…")
        links.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        links.isSingleLine = false
        links.setHorizontallyScrolling(false)
        links.minLines = 3
        links.maxLines = 8
        links.gravity = Gravity.TOP or Gravity.START
        links.typeface = Typeface.MONOSPACE
        links.textSize = 13f
        c.addView(links, LinearLayout.LayoutParams(-1, -2))

        val dir = field(c, "Download folder (optional)", "", true, PATH_INPUT)
        // Folders Radarr / Sonarr watch (their Transmission category): a torrent saved there is picked up, renamed
        // and moved into their library by Radarr / Sonarr themselves, when the movie / series is in their library.
        try {
            val msm = MediaStorageManager.getInstance(act)
            val radarrDir = msm.radarrDownloadsDir.absolutePath
            val sonarrDir = msm.sonarrDownloadsDir.absolutePath
            c.addView(UiKit.buttonRow(act,
                UiKit.outline(act, F.tr("Movie → Radarr")) { dir.setText(radarrDir) },
                UiKit.outline(act, F.tr("Series → Sonarr")) { dir.setText(sonarrDir) }))
        } catch (ignored: Throwable) {
        }
        val paused = switchRow(c, "Start paused", null, false)

        val paste = UiKit.outline(act, F.tr("Paste")) {
            val clip = readClipboard()
            if (clip.isEmpty()) {
                toast("Clipboard is empty.")
                return@outline
            }
            val cur = links.text.toString().trim()
            links.setText(if (cur.isEmpty()) clip else cur + "\n" + clip)
            links.setSelection(links.text.length)
        }
        val add = UiKit.primary(act, F.tr("Add"), null)
        add.setOnClickListener { doAdd(add, links, dir, paused) }
        c.addView(UiKit.buttonRow(act, paste, add))
        content.addView(c)

        content.addView(UiKit.caption(act,
            F.tr("Saved in the Radarr / Sonarr folder, a finished torrent is imported by Radarr / Sonarr (renamed and moved into the library Jellyfin reads) when the movie or series is in their library. Other folders are not imported.")).apply {
            setPadding(dp(4), 0, dp(4), 0)
        })

        // Pre-fill from the clipboard when it holds a magnet link, and show the default folder as the hint.
        val clip = readClipboard()
        if (clip.startsWith("magnet:", ignoreCase = true)) links.setText(clip)
        val g = gen
        async({ api -> api.sessionGet().optString("download-dir", "") }, { }) { s ->
            if (g == gen && s.isNotEmpty() && dir.parent != null) dir.hint = F.tf("Default: {0}", s)
        }
    }

    private fun doAdd(add: Button, links: EditText, dir: EditText, paused: Switch) {
        val items = LinkedHashSet<String>()
        for (line in links.text.toString().split(Regex("[\\r\\n]+"))) {
            var s = line.trim()
            if (s.isEmpty()) continue
            if (s.matches(Regex("(?i)[0-9a-f]{40}")) || s.matches(Regex("(?i)[a-z2-7]{32}"))) s = "magnet:?xt=urn:btih:$s"
            items.add(s)
        }
        if (items.isEmpty()) {
            toast("Paste a magnet link or URL first.")
            return
        }
        val dd = dir.text.toString().trim()
        val pz = paused.isChecked
        setBusy(add, true)
        async({ api ->
            var added = 0
            var dup = 0
            var failed = 0
            var lastError: String? = null
            for (s in items) {
                try {
                    val r = api.torrentAdd(s, null, dd, pz)
                    if (r.has("torrent-duplicate")) dup++ else added++
                } catch (e: Exception) {
                    if (TransmissionApi.isNotRunning(e) || TransmissionApi.isAuthError(e)) throw e
                    failed++
                    lastError = F.firstLine(e)
                }
            }
            AddResult(added, dup, failed, lastError)
        }, { e ->
            setBusy(add, false)
            toast(errorText(e))
        }, slow = true) { r ->
            setBusy(add, false)
            val sb = StringBuilder(F.tf("{0} added", r.added))
            if (r.dup > 0) sb.append(", ").append(F.tf("{0} already present", r.dup))
            if (r.failed > 0) sb.append(", ").append(F.tf("{0} failed", r.failed)).append(": ").append(F.tr(r.lastError))
            toast(sb.toString())
            if (r.failed == 0) links.setText("")
            if (r.added > 0 && r.failed == 0) go(S_TORRENTS)
        }
    }

    private class AddResult(val added: Int, val dup: Int, val failed: Int, val lastError: String?)

    // ================================================================== SPEED

    private fun loadSpeed() {
        val g = gen
        showLoading("Loading speed settings…")
        async({ api -> Pair(api.sessionGet(), api.sessionStats()) }, { e ->
            if (g == gen) showFailure(e, "Could not load speed settings")
        }) { (s, st) ->
            if (g == gen && section == S_SPEED && detailId == 0) renderSpeed(s, st)
        }
    }

    private fun tickSpeed() {
        if (liveDown == null || !beginPoll()) return
        val g = gen
        async({ api -> api.sessionStats() }, { pollDone() }) { st ->
            pollDone()
            if (g == gen && section == S_SPEED && liveDown != null) bindLive(st)
        }
    }

    private fun bindLive(st: JSONObject) {
        val d = st.optLong("downloadSpeed")
        val u = st.optLong("uploadSpeed")
        setText(liveDown, F.speed(d))
        setText(liveUp, F.speed(u))
        setText(liveCounts, F.tf("{0} active · {1} paused · {2} total", st.optInt("activeTorrentCount"),
            st.optInt("pausedTorrentCount"), st.optInt("torrentCount")))
        setHeaderSpeeds(d, u, st.optInt("torrentCount", -1))
    }

    private fun renderSpeed(s: JSONObject, stats: JSONObject) {
        content.removeAllViews()
        clearRefs()
        val cols = ArrayList<(JSONObject) -> Unit>()

        val live = card()
        live.addView(overline("Live"))
        val lrow = UiKit.row(act)
        val c1 = UiKit.column(act)
        c1.addView(UiKit.caption(act, "↓ " + F.tr("Download")))
        liveDown = UiKit.display(act, "").apply { setTextColor(AppTheme.accent()) }
        c1.addView(liveDown)
        val c2 = UiKit.column(act)
        c2.addView(UiKit.caption(act, "↑ " + F.tr("Upload")))
        liveUp = UiKit.display(act, "").apply { setTextColor(AppTheme.success()) }
        c2.addView(liveUp)
        lrow.addView(c1, LinearLayout.LayoutParams(0, -2, 1f))
        lrow.addView(c2, LinearLayout.LayoutParams(0, -2, 1f))
        live.addView(lrow)
        liveCounts = UiKit.caption(act, "").apply { setPadding(0, dp(8), 0, 0) }
        live.addView(liveCounts)
        content.addView(live)
        bindLive(stats)

        // alternative (turtle) limits: the switch applies immediately
        val turtle = card()
        turtle.addView(overline("Alternative speed limits"))
        val alt = switchRow(turtle, "Turtle mode", "Switch to the alternative limits below right now.", s.optBoolean("alt-speed-enabled"))
        var altBinding = false
        alt.setOnCheckedChangeListener { _, checked ->
            if (altBinding) return@setOnCheckedChangeListener
            alt.isEnabled = false
            async({ api -> api.sessionSet(JSONObject().put("alt-speed-enabled", checked)) }, { e ->
                alt.isEnabled = true
                altBinding = true
                alt.isChecked = !checked
                altBinding = false
                toast(errorText(e))
            }) {
                alt.isEnabled = true
                toast(if (checked) "Turtle mode on." else "Turtle mode off.")
            }
        }
        val altDown = numberField(turtle, "Alternative download limit (kB/s)", s.optInt("alt-speed-down", 50).toString())
        val altUp = numberField(turtle, "Alternative upload limit (kB/s)", s.optInt("alt-speed-up", 50).toString())
        cols.add { o ->
            o.put("alt-speed-down", parseInt(altDown, 50))
            o.put("alt-speed-up", parseInt(altUp, 50))
        }
        content.addView(turtle)

        val lim = card()
        lim.addView(overline("Global speed limits"))
        val dOn = switchRow(lim, "Limit download speed", null, s.optBoolean("speed-limit-down-enabled"))
        val dv = numberField(lim, "Download limit (kB/s)", s.optInt("speed-limit-down", 100).toString())
        val uOn = switchRow(lim, "Limit upload speed", null, s.optBoolean("speed-limit-up-enabled"))
        val uv = numberField(lim, "Upload limit (kB/s)", s.optInt("speed-limit-up", 100).toString())
        cols.add { o ->
            o.put("speed-limit-down-enabled", dOn.isChecked)
            o.put("speed-limit-down", parseInt(dv, 100))
            o.put("speed-limit-up-enabled", uOn.isChecked)
            o.put("speed-limit-up", parseInt(uv, 100))
        }
        content.addView(lim)

        val save = UiKit.primary(act, F.tr("Save Limits"), null)
        save.setOnClickListener { saveSession(save, cols, "Speed limits saved.") }
        content.addView(save, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(12) })

        content.addView(statsCard("This session", stats.optJSONObject("current-stats")))
        content.addView(statsCard("All time", stats.optJSONObject("cumulative-stats")))
    }

    private fun statsCard(title: String, cs: JSONObject?): View {
        val c = card()
        c.addView(overline(title))
        if (cs == null) {
            c.addView(UiKit.caption(act, F.tr("No statistics yet.")))
            return c
        }
        val dl = cs.optLong("downloadedBytes")
        val ul = cs.optLong("uploadedBytes")
        c.addView(kv("Downloaded", F.size(dl)))
        c.addView(kv("Uploaded", F.size(ul)))
        c.addView(kv("Ratio", if (dl > 0) ratio(ul.toDouble() / dl.toDouble()) else "—"))
        c.addView(kv("Files added", cs.optLong("filesAdded").toString()))
        c.addView(kv("Active time", F.duration(cs.optLong("secondsActive"))))
        if (cs.has("sessionCount")) c.addView(kv("Sessions", cs.optLong("sessionCount").toString()))
        return c
    }

    private fun saveSession(save: Button, cols: List<(JSONObject) -> Unit>, okMsg: String) {
        val args = JSONObject()
        try {
            cols.forEach { it(args) }
        } catch (e: Exception) {
            toast(F.firstLine(e))
            return
        }
        action(save, okMsg) { api -> api.sessionSet(args) }
    }

    // ================================================================== SETTINGS

    private fun loadSettings() {
        val g = gen
        showLoading("Loading settings…")
        async({ api ->
            val s = api.sessionGet()
            try {
                s.put("_free", api.freeSpace(s.optString("download-dir", "")))
            } catch (ignored: Throwable) {
                // free-space is optional
            }
            s
        }, { e -> if (g == gen) showFailure(e, "Could not load settings") }) { s ->
            if (g == gen && section == S_SETTINGS && detailId == 0) renderSettings(s)
        }
    }

    private fun renderSettings(s: JSONObject) {
        content.removeAllViews()
        clearRefs()
        val cols = ArrayList<(JSONObject) -> Unit>()

        val info = card()
        info.addView(overline("Daemon"))
        info.addView(kv("Version", s.optString("version", "")))
        info.addView(kv("RPC version", s.optInt("rpc-version").toString()))
        val free = s.optLong("_free", -1)
        if (free >= 0) info.addView(kv("Free space", F.size(free)))
        content.addView(info)

        val dirs = card()
        dirs.addView(overline("Folders"))
        val dd = field(dirs, "Download folder", s.optString("download-dir", ""), true, PATH_INPUT)
        val idOn = switchRow(dirs, "Use a separate folder for incomplete files", null, s.optBoolean("incomplete-dir-enabled"))
        val id = field(dirs, "Incomplete folder", s.optString("incomplete-dir", ""), true, PATH_INPUT)
        val startAdded = switchRow(dirs, "Start added torrents", null, s.optBoolean("start-added-torrents", true))
        cols.add { o ->
            dd.text.toString().trim().takeIf { it.isNotEmpty() }?.let { o.put("download-dir", it) }
            o.put("incomplete-dir-enabled", idOn.isChecked)
            id.text.toString().trim().takeIf { it.isNotEmpty() }?.let { o.put("incomplete-dir", it) }
            o.put("start-added-torrents", startAdded.isChecked)
        }
        content.addView(dirs)

        val seed = card()
        seed.addView(overline("Seeding"))
        val ratioOn = switchRow(seed, "Stop seeding at ratio", null, s.optBoolean("seedRatioLimited"))
        val ratioIn = numberField(seed, "Ratio limit", String.format(Locale.US, "%.2f", s.optDouble("seedRatioLimit", 2.0)), true)
        val idleOn = switchRow(seed, "Stop seeding when inactive", null, s.optBoolean("idle-seeding-limit-enabled"))
        val idleIn = numberField(seed, "Inactive for (minutes)", s.optInt("idle-seeding-limit", 30).toString())
        cols.add { o ->
            o.put("seedRatioLimited", ratioOn.isChecked)
            o.put("seedRatioLimit", maxOf(0.0, parseDouble(ratioIn, 2.0)))
            o.put("idle-seeding-limit-enabled", idleOn.isChecked)
            o.put("idle-seeding-limit", maxOf(1, parseInt(idleIn, 30)))
        }
        content.addView(seed)

        val peers = card()
        peers.addView(overline("Peers and queues"))
        val pg = numberField(peers, "Global peer limit", s.optInt("peer-limit-global", 200).toString())
        val pt = numberField(peers, "Peer limit per torrent", s.optInt("peer-limit-per-torrent", 50).toString())
        val dqOn = switchRow(peers, "Limit active downloads", null, s.optBoolean("download-queue-enabled", true))
        val dq = numberField(peers, "Max active downloads", s.optInt("download-queue-size", 5).toString())
        val sqOn = switchRow(peers, "Limit active seeds", null, s.optBoolean("seed-queue-enabled"))
        val sq = numberField(peers, "Max active seeds", s.optInt("seed-queue-size", 10).toString())
        cols.add { o ->
            o.put("peer-limit-global", maxOf(1, parseInt(pg, 200)))
            o.put("peer-limit-per-torrent", maxOf(1, parseInt(pt, 50)))
            o.put("download-queue-enabled", dqOn.isChecked)
            o.put("download-queue-size", maxOf(1, parseInt(dq, 5)))
            o.put("seed-queue-enabled", sqOn.isChecked)
            o.put("seed-queue-size", maxOf(1, parseInt(sq, 10)))
        }
        content.addView(peers)

        val net = card()
        net.addView(overline("Network"))
        val dht = switchRow(net, "DHT", "Distributed hash table peer discovery.", s.optBoolean("dht-enabled", true))
        val pex = switchRow(net, "PEX", "Peer exchange.", s.optBoolean("pex-enabled", true))
        val lpd = switchRow(net, "LPD", "Local peer discovery.", s.optBoolean("lpd-enabled"))
        cols.add { o ->
            o.put("dht-enabled", dht.isChecked)
            o.put("pex-enabled", pex.isChecked)
            o.put("lpd-enabled", lpd.isChecked)
        }
        net.addView(UiKit.caption(act, F.tr("Encryption")).apply { setPadding(0, dp(14), 0, 0) })
        val encValues = listOf("required", "preferred", "tolerated")
        var enc = s.optString("encryption", "preferred")
        filterChips(net, arrayOf("Required", "Preferred", "Allowed"), { encValues.indexOf(enc) }) { i -> enc = encValues[i] }
        cols.add { o -> o.put("encryption", enc) }
        content.addView(net)

        val bl = card()
        bl.addView(overline("Blocklist"))
        val blOn = switchRow(bl, "Enable blocklist", null, s.optBoolean("blocklist-enabled"))
        val blUrl = field(bl, "Blocklist URL", s.optString("blocklist-url", ""), true,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        cols.add { o ->
            o.put("blocklist-enabled", blOn.isChecked)
            blUrl.text.toString().trim().takeIf { it.isNotEmpty() }?.let { o.put("blocklist-url", it) }
        }
        val bs = UiKit.caption(act, F.tf("Rules loaded: {0}", s.optInt("blocklist-size"))).apply { setPadding(0, dp(8), 0, 0) }
        bl.addView(bs)
        val upd = UiKit.outline(act, F.tr("Update Blocklist"), null)
        upd.setOnClickListener {
            setBusy(upd, true)
            async({ api -> api.blocklistUpdate() }, { e ->
                setBusy(upd, false)
                toast(errorText(e))
            }, slow = true) { n ->
                setBusy(upd, false)
                setText(bs, F.tf("Rules loaded: {0}", n))
                toast(F.tf("Blocklist updated: {0} rules", n))
            }
        }
        val port = UiKit.outline(act, F.tr("Test Port"), null)
        port.setOnClickListener {
            setBusy(port, true)
            async({ api -> api.portTest() }, { e ->
                setBusy(port, false)
                toast(errorText(e))
            }, slow = true) { open ->
                setBusy(port, false)
                toast(if (open) "The peer port is open." else "The peer port is closed.")
            }
        }
        bl.addView(UiKit.buttonRow(act, upd, port))
        content.addView(bl)

        val save = UiKit.primary(act, F.tr("Save Settings"), null)
        save.setOnClickListener { saveSession(save, cols, "Settings saved.") }
        content.addView(save, LinearLayout.LayoutParams(-1, dp(44)))

        content.addView(UiKit.caption(act,
            F.tr("Jellyarr re-applies some of these (for example the seeding ratio and folders) when Transmission restarts.")).apply {
            setPadding(dp(4), dp(12), dp(4), 0)
        })
    }

    // ================================================================== History & cleanup

    private fun renderCenter() {
        content.removeAllViews()
        clearRefs()
        content.addView(UiKit.caption(act,
            F.tr("Finished downloads, history and cleanup tools. Live torrents are in the Torrents section.")).apply {
            setPadding(dp(4), 0, dp(4), 0)
        })
        val v = centerView
        if (v == null) {
            content.addView(UiKit.empty(act, F.tr("Nothing here yet"), null))
            return
        }
        (v.parent as? ViewGroup)?.removeView(v)
        content.addView(v)
        centerRefresh?.run()
    }

    // ================================================================== helpers

    private fun numberField(parent: LinearLayout, label: String, value: String, decimal: Boolean = false): EditText =
        field(parent, label, value, false,
            if (decimal) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else InputType.TYPE_CLASS_NUMBER)

    companion object {
        private const val S_TORRENTS = 0
        private const val S_ADD = 1
        private const val S_SPEED = 2
        private const val S_SETTINGS = 3
        private const val S_CENTER = 4
        private val SECTIONS = arrayOf("Torrents", "Add", "Speed", "Settings", "History & cleanup")

        private const val F_ALL = 0
        private const val F_DOWNLOADING = 1
        private const val F_SEEDING = 2
        private const val F_PAUSED = 3
        private const val F_COMPLETED = 4
        private const val F_ERROR = 5
        private val FILTERS = arrayOf("All", "Downloading", "Seeding", "Paused", "Completed", "Error")

        private val SORTS = arrayOf("Name", "Date added", "Progress", "Size", "Download speed", "Upload speed", "Ratio", "Queue")
        private val PRIORITIES = arrayOf("Low", "Normal", "High")

        private const val D_FILES = 0
        private const val D_PEERS = 1
        private const val D_TRACKERS = 2
        private val DETAIL_TABS = arrayOf("Files", "Peers", "Trackers", "Info")

        private const val MAX_FILE_ROWS = 400
        private const val PATH_INPUT = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

        private val INFO_KEYS = arrayOf("downloadDir", "labels", "bandwidthPriority", "downloadLimited", "downloadLimit",
            "uploadLimited", "uploadLimit", "doneDate", "corruptEver", "isPrivate", "magnetLink")

        private fun infoSignature(t: JSONObject): String =
            INFO_KEYS.joinToString(";") { k -> k + "=" + t.opt(k) } +
                ";" + t.optLong("downloadedEver") / (1024 * 1024) + ";" + t.optLong("uploadedEver") / (1024 * 1024)

        private fun objects(a: JSONArray?): List<JSONObject> =
            if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

        private fun compare(a: JSONObject, b: JSONObject, key: Int): Int = when (key) {
            0 -> a.optString("name", "").compareTo(b.optString("name", ""), ignoreCase = true)
            1 -> a.optLong("addedDate").compareTo(b.optLong("addedDate"))
            2 -> progressOf(a).compareTo(progressOf(b))
            3 -> a.optLong("sizeWhenDone").compareTo(b.optLong("sizeWhenDone"))
            4 -> a.optLong("rateDownload").compareTo(b.optLong("rateDownload"))
            5 -> a.optLong("rateUpload").compareTo(b.optLong("rateUpload"))
            6 -> a.optDouble("uploadRatio", 0.0).compareTo(b.optDouble("uploadRatio", 0.0))
            else -> a.optInt("queuePosition").compareTo(b.optInt("queuePosition"))
        }

        private fun isDone(t: JSONObject) = t.optDouble("percentDone", 0.0) >= 1.0 ||
            (t.optLong("sizeWhenDone") > 0 && t.optLong("leftUntilDone", 1) == 0L)

        private fun hasError(t: JSONObject): Boolean {
            val e = t.optInt("error")
            return e == TransmissionApi.ERR_TRACKER_ERROR || e == TransmissionApi.ERR_LOCAL
        }

        private fun matches(t: JSONObject, f: Int): Boolean {
            val st = t.optInt("status")
            return when (f) {
                F_DOWNLOADING -> st == ST_DOWNLOADING || st == ST_DOWNLOAD_WAIT
                F_SEEDING -> st == ST_SEEDING || st == ST_SEED_WAIT
                F_PAUSED -> st == ST_STOPPED && !isDone(t)
                F_COMPLETED -> isDone(t)
                F_ERROR -> hasError(t)
                else -> true
            }
        }

        /** 0..1: verification progress while checking, metadata progress for fresh magnets, else percentDone. */
        private fun progressOf(t: JSONObject): Double {
            if (t.optInt("status") == ST_CHECKING) return t.optDouble("recheckProgress", 0.0)
            if (t.optDouble("metadataPercentComplete", 1.0) < 1.0) return t.optDouble("metadataPercentComplete", 0.0)
            return t.optDouble("percentDone", 0.0)
        }

        private fun statusLabel(t: JSONObject): String {
            if (hasError(t)) return "Error"
            return when (t.optInt("status")) {
                ST_STOPPED -> if (isDone(t)) "Completed" else "Paused"
                ST_CHECK_WAIT -> "Queued to verify"
                ST_CHECKING -> "Verifying"
                ST_DOWNLOAD_WAIT -> "Queued"
                ST_DOWNLOADING -> if (t.optDouble("metadataPercentComplete", 1.0) < 1.0) "Fetching metadata" else "Downloading"
                ST_SEED_WAIT -> "Queued to seed"
                ST_SEEDING -> "Seeding"
                else -> "Unknown"
            }
        }

        /** Downloading = accent, seeding / completed = success, paused = muted, error = danger, waiting = warning. */
        private fun stateColor(t: JSONObject): Int {
            if (hasError(t)) return AppTheme.danger()
            return when (t.optInt("status")) {
                ST_STOPPED -> if (isDone(t)) AppTheme.success() else AppTheme.textMuted()
                ST_DOWNLOADING -> AppTheme.accent()
                ST_SEEDING, ST_SEED_WAIT -> AppTheme.success()
                else -> AppTheme.warning()
            }
        }

        private fun sizeLine(t: JSONObject, p: Double): String {
            val want = t.optLong("sizeWhenDone")
            val have = maxOf(0L, want - t.optLong("leftUntilDone"))
            return when {
                want > 0 && !isDone(t) -> pct(p) + " · " + F.size(have) + " / " + F.size(want)
                want > 0 -> pct(p) + " · " + F.size(want)
                else -> pct(p)
            }
        }

        private fun rateLine(t: JSONObject): String {
            val st = t.optInt("status")
            val active = st == ST_DOWNLOADING || st == ST_SEEDING
            return F.joinDot(
                "↓ " + F.speed(t.optLong("rateDownload")), "↑ " + F.speed(t.optLong("rateUpload")),
                if (st == ST_DOWNLOADING) F.tr("ETA") + " " + eta(t.optLong("eta", -1)) else null,
                if (active) F.tf("Peers {0}/{1}", t.optInt("peersSendingToUs") + t.optInt("peersGettingFromUs"), t.optInt("peersConnected")) else null,
                F.tf("Ratio {0}", ratio(t.optDouble("uploadRatio", -1.0))))
        }

        private fun pct(frac: Double): String {
            val f = if (frac.isNaN() || frac < 0) 0.0 else minOf(frac, 1.0)
            return String.format(Locale.US, "%.1f%%", f * 100.0)
        }

        private fun ratio(r: Double): String = if (r < 0 || r.isNaN()) "—" else String.format(Locale.US, "%.2f", r)

        /** Transmission uses -1 for "not available" and -2 for "unknown". */
        private fun eta(secs: Long): String = if (secs < 0) "—" else F.duration(secs)

        private fun date(epochSec: Long): String = if (epochSec <= 0) "" else F.dateTime(epochSec * 1000L)

        private fun parseInt(e: EditText, def: Int): Int = e.text.toString().trim().toIntOrNull() ?: def

        private fun parseDouble(e: EditText, def: Double): Double =
            e.text.toString().trim().replace(',', '.').toDoubleOrNull() ?: def
    }
}
