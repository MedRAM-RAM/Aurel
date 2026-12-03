package com.jellyarr.app.ui

import android.app.Activity
import android.graphics.Bitmap
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.jellyarr.app.AppTheme
import com.jellyarr.app.UiKit
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * What Sonarr and Radarr screens share (they used to be two 2,300-line copies that had drifted apart): live queue
 * updated row by row, history, interactive release search, add dialog scaffolding, and the System section (status,
 * health, disk, root folders, profiles, indexers / clients with "Test all", task buttons).
 */
abstract class ArrScreen<A : Any>(
    act: Activity,
    title: String,
    subtitle: String,
    sections: Array<String>,
    /** Display name ("Sonarr"). */
    protected val serviceName: String,
    /** MediaServiceManager id ("sonarr"). */
    private val serviceId: String,
    /** Index of the Queue section (polled while visible). */
    private val queueSection: Int,
) : ServiceScreen<A>(act, title, subtitle, sections) {

    protected companion object {
        const val PAGE_SIZE = 40
        const val LIST_CHUNK = 60

        fun str(o: JSONObject?, k: String): String = if (o == null || o.isNull(k)) "" else o.optString(k, "")

        fun qualityName(withQuality: JSONObject?): String =
            str(withQuality?.optJSONObject("quality")?.optJSONObject("quality"), "name")

        fun isRejected(r: JSONObject): Boolean {
            if (r.optBoolean("rejected", false)) return true
            if (r.has("approved") && !r.optBoolean("approved", true)) return true
            val rej = r.optJSONArray("rejections")
            return rej != null && rej.length() > 0
        }

        fun posterUrl(o: JSONObject): String? {
            val imgs = o.optJSONArray("images")
            for (i in 0 until (imgs?.length() ?: 0)) {
                val im = imgs!!.optJSONObject(i) ?: continue
                if (im.optString("coverType") != "poster") continue
                val local = str(im, "url")
                val remote = str(im, "remoteUrl")
                // Library items have cached local covers; lookup results only have the remote URL.
                if (o.optInt("id") > 0 && local.isNotEmpty()) return local
                if (remote.isNotEmpty()) return remote
                if (local.isNotEmpty()) return local
            }
            return str(o, "remotePoster").ifEmpty { null }
        }

        fun objects(arr: JSONArray?): List<JSONObject> =
            (0 until (arr?.length() ?: 0)).mapNotNull { arr!!.optJSONObject(it) }
    }

    protected var page = 1
    private var queueRows: LinearLayout? = null
    private var queueCount: TextView? = null
    private val queueHolders = HashMap<Int, QueueHolder>()
    private val queueOrder = ArrayList<Int>()
    private var pollPending = false
    private var queueFailureShown = false

    // ================================================================== hooks

    protected abstract fun isOffline(t: Throwable): Boolean
    protected abstract fun isPortOpen(): Boolean
    protected abstract fun loadImage(api: A, url: String, px: Int): Bitmap?
    protected abstract fun command(api: A, name: String)

    protected abstract fun fetchQueue(api: A): JSONObject
    protected abstract fun queueTitle(r: JSONObject): String
    protected abstract fun queueSubtitle(r: JSONObject): String
    protected abstract fun showRemoveQueue(id: Int, title: String)
    protected abstract fun openItem(id: Int)

    protected abstract fun fetchHistory(api: A, page: Int): JSONObject
    protected abstract fun historyTitle(r: JSONObject): String
    protected abstract fun historyMeta(r: JSONObject): String
    protected abstract fun historyItemId(r: JSONObject): Int

    protected abstract fun grab(api: A, release: JSONObject)
    protected abstract fun addRootFolder(api: A, path: String)
    protected abstract fun deleteRootFolder(api: A, id: Int)
    protected abstract fun testAll(api: A, kind: String): JSONArray

    // ================================================================== base overrides

    override fun clearRefs() {
        queueRows = null
        queueCount = null
        queueHolders.clear()
        queueOrder.clear()
        queueFailureShown = false
    }

    override fun errorText(t: Throwable): String =
        if (isOffline(t)) F.tf("{0} is not running", serviceName) else F.firstLine(t)

    override val tickMs: Long = 5000L
    override fun wantsTick(): Boolean = section == queueSection && !inDetail()
    override fun onTick() = loadQueue(true)

    /** Full-screen failure: "not running" with a Start button, or the error with Retry. */
    protected open fun failureView(t: Throwable, what: String): View =
        if (isOffline(t)) offlineCard(serviceId, serviceName, { isPortOpen() })
        else errorCard(what, errorText(t))

    protected fun showFailure(t: Throwable, what: String) {
        showState(failureView(t, what))
        if (isOffline(t)) setSubtitle(F.tr("Not running"))
    }

    /** Small inline error inside a dialog. */
    protected fun inlineError(t: Throwable): View {
        val box = UiKit.column(act)
        box.setPadding(dp(12), dp(10), dp(12), dp(10))
        box.background = UiKit.shape(act, AppTheme.dangerContainer(), 0, UiKit.R_INNER)
        box.addView(UiKit.body(act, errorText(t)).apply { setTextColor(AppTheme.text()) })
        return box
    }

    protected fun poster(o: JSONObject?, wDp: Int) =
        poster(o?.let { posterUrl(it) }?.let { "$serviceId:$it" }, wDp) { px -> loadImage(api(), posterUrl(o!!)!!, px) }

    // ================================================================== queue (live, rows updated in place)

    protected fun loadQueue(silent: Boolean) {
        val g = gen
        val hasShell = queueRows?.parent != null
        if (silent) {
            if (pollPending) return
            pollPending = true
        } else if (!hasShell) {
            showLoading("Loading queue…")
        }
        async({ api -> fetchQueue(api) }, { t ->
            if (silent) pollPending = false
            if (g != gen || section != queueSection || inDetail()) return@async
            if (queueRows?.parent != null) {
                if (!silent) toast(errorText(t))
            } else if (!silent || !queueFailureShown) {
                showFailure(t, "Could not load the queue")
                queueFailureShown = true
            }
        }) { o ->
            if (silent) pollPending = false
            if (g != gen || section != queueSection || inDetail()) return@async
            fillQueue(o)
        }
        syncTicker()
    }

    private fun fillQueue(o: JSONObject) {
        val list = objects(o.optJSONArray("records"))
        val total = o.optInt("totalRecords", list.size)
        if (list.isEmpty()) {
            if (queueRows == null && content.childCount == 1 && content.getChildAt(0).tag == "queue-empty") return
            val empty = UiKit.empty(act, F.tr("The queue is empty"), F.tr("Grabbed releases appear here while they download."))
            empty.tag = "queue-empty"
            showState(empty)
            return
        }
        if (queueRows?.parent == null) {
            val shell = UiKit.column(act)
            val count = overline("")
            count.setPadding(dp(4), dp(4), 0, dp(8))
            shell.addView(count)
            val rows = listCard()
            shell.addView(rows)
            showState(shell)
            queueCount = count
            queueRows = rows
        }
        setText(queueCount, if (total > list.size) F.tf("Showing {0} of {1} items", list.size, total)
        else if (list.size == 1) F.tr("1 item") else F.tf("{0} items", list.size))

        val ids = list.map { it.optInt("id") }
        if (ids == queueOrder) {
            list.forEach { r -> queueHolders[r.optInt("id")]?.bind(r) }
            return
        }
        val rows = queueRows ?: return
        val y = scroll.scrollY
        val old = HashMap(queueHolders)
        rows.removeAllViews()
        queueHolders.clear()
        queueOrder.clear()
        list.forEachIndexed { i, r ->
            val id = r.optInt("id")
            val h = old[id] ?: QueueHolder()
            if (i > 0) rows.addView(separator())
            h.bind(r)
            (h.view.parent as? LinearLayout)?.removeView(h.view)
            rows.addView(h.view, LinearLayout.LayoutParams(-1, -2))
            queueHolders[id] = h
            queueOrder.add(id)
        }
        scroll.post { scroll.scrollTo(0, y) }
    }

    /** Badge label and colour for a queue record. */
    protected fun queueState(r: JSONObject): Pair<String, Int> {
        val status = str(r, "status").lowercase(Locale.ROOT)
        val tds = str(r, "trackedDownloadStatus").lowercase(Locale.ROOT)
        val ts = str(r, "trackedDownloadState").lowercase(Locale.ROOT)
        return when {
            tds == "error" || status == "failed" || ts == "failed" || ts == "failedpending" -> "Failed" to AppTheme.danger()
            status == "downloadclientunavailable" -> "Client offline" to AppTheme.danger()
            ts == "importblocked" -> "Import blocked" to AppTheme.warning()
            ts == "importpending" -> "Import pending" to AppTheme.warning()
            ts == "importing" -> "Importing" to AppTheme.success()
            ts == "imported" -> "Imported" to AppTheme.success()
            tds == "warning" || status == "warning" -> "Warning" to AppTheme.warning()
            status == "downloading" -> "Downloading" to AppTheme.accent()
            status == "paused" -> "Paused" to AppTheme.textMuted()
            status == "queued" -> "Queued" to AppTheme.textMuted()
            status == "delay" -> "Delayed" to AppTheme.textMuted()
            status == "completed" -> "Completed" to AppTheme.success()
            status.isEmpty() -> "Unknown" to AppTheme.textMuted()
            else -> F.capitalize(status) to AppTheme.textMuted()
        }
    }

    private fun firstStatusMessage(r: JSONObject): String {
        str(r, "errorMessage").takeIf { it.isNotEmpty() }?.let { return it }
        for (m0 in objects(r.optJSONArray("statusMessages"))) {
            val mm = m0.optJSONArray("messages")
            if (mm != null && mm.length() > 0 && mm.optString(0, "").isNotEmpty()) return mm.optString(0, "")
            if (str(m0, "title").isNotEmpty()) return str(m0, "title")
        }
        return ""
    }

    /** One queue row, updated in place by the ticker (no flicker, scroll position kept). */
    private inner class QueueHolder {
        var id = 0
        var itemId = 0
        var title = ""
        val view: LinearLayout = UiKit.column(act)
        private val name: TextView
        private val metaRow: LinearLayout
        private var badgeKey = ""
        private val sub: TextView
        private val release: TextView
        private val progress: View
        private var progressColor = AppTheme.accent()
        private val meta: TextView
        private val warn: TextView

        init {
            view.setPadding(dp(12), dp(12), dp(12), dp(12))
            view.background = UiKit.rowRipple(act)
            val top = UiKit.row(act)
            name = rowTitle("")
            top.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            val remove = compact(UiKit.danger(act, F.tr("Remove")) { if (!debounce()) showRemoveQueue(id, title) })
            top.addView(remove, LinearLayout.LayoutParams(-2, dp(32)).apply { marginStart = dp(10) })
            view.addView(top)

            metaRow = UiKit.row(act)
            metaRow.setPadding(0, dp(6), 0, 0)
            metaRow.addView(UiKit.badge(act, "", AppTheme.textMuted()))
            sub = UiKit.singleLine(UiKit.caption(act, ""))
            metaRow.addView(sub, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
            view.addView(metaRow)

            release = UiKit.singleLine(UiKit.caption(act, ""))
            release.ellipsize = TextUtils.TruncateAt.MIDDLE
            release.setPadding(0, dp(4), 0, 0)
            view.addView(release)

            progress = UiKit.progress(act, 0, progressColor)
            view.addView(progress)

            meta = UiKit.singleLine(UiKit.caption(act, ""))
            meta.setPadding(0, dp(6), 0, 0)
            view.addView(meta)

            warn = UiKit.caption(act, "")
            warn.setTextColor(AppTheme.warning())
            warn.maxLines = 3
            warn.ellipsize = TextUtils.TruncateAt.END
            warn.setPadding(0, dp(4), 0, 0)
            warn.visibility = View.GONE
            view.addView(warn)
            view.setOnClickListener { if (itemId > 0) openItem(itemId) }
        }

        fun bind(r: JSONObject) {
            id = r.optInt("id")
            itemId = r.optInt("seriesId", r.optInt("movieId"))
            title = queueTitle(r)
            setText(name, title.ifEmpty { str(r, "title") })
            val (label, color) = queueState(r)
            val key = "$label|$color"
            if (key != badgeKey) {
                badgeKey = key
                metaRow.removeViewAt(0)
                metaRow.addView(UiKit.badge(act, F.tr(label), color), 0)
            }
            setText(sub, queueSubtitle(r))
            setText(release, str(r, "title"))
            val size = r.optDouble("size", 0.0)
            val left = if (r.has("sizeleft")) r.optDouble("sizeleft", 0.0) else r.optDouble("sizeLeft", 0.0)
            val pct = if (size > 0) ((size - left) * 100.0 / size).coerceIn(0.0, 100.0) else 0.0
            progressColor = updateProgress(progress, pct, color, progressColor)
            val eta = F.timeSpan(str(r, "timeleft").ifEmpty { str(r, "timeLeft") })
            setText(meta, F.joinDot(String.format(Locale.US, "%.0f%%", pct),
                if (size > 0) F.tf("{0} of {1}", F.size((size - left).toLong()), F.size(size.toLong())) else "",
                if (eta.isNotEmpty() && str(r, "status").equals("downloading", true)) F.tf("{0} left", eta) else "",
                str(r, "downloadClient"), F.capitalize(str(r, "protocol"))))
            val w = firstStatusMessage(r)
            if (w.isNotEmpty()) {
                setText(warn, w)
                warn.visibility = View.VISIBLE
            } else if (warn.visibility != View.GONE) {
                warn.visibility = View.GONE
            }
        }
    }

    /** Updates a [UiKit.progress] bar in place; returns the colour now applied. */
    protected fun updateProgress(track: View, percent: Double, color: Int, current: Int): Int {
        val l = track as? LinearLayout ?: return current
        if (l.childCount < 2) return current
        val fill = l.getChildAt(0)
        val rest = l.getChildAt(1)
        val a = fill.layoutParams as? LinearLayout.LayoutParams ?: return current
        val b = rest.layoutParams as? LinearLayout.LayoutParams ?: return current
        val p = percent.coerceIn(0.0, 100.0).toFloat()
        val wa = maxOf(p, 0.001f)
        val wb = maxOf(100f - p, 0.001f)
        if (Math.abs(a.weight - wa) > 0.01f || Math.abs(b.weight - wb) > 0.01f) {
            a.weight = wa
            b.weight = wb
            fill.layoutParams = a
            rest.layoutParams = b
        }
        if (color != current) fill.background = UiKit.shape(act, color, 0, UiKit.R_PILL)
        return color
    }

    // ================================================================== history

    protected fun loadHistory() {
        val g = gen
        val pg = page
        showLoading("Loading history…")
        async({ api -> fetchHistory(api, pg) }, { t -> if (g == gen) showFailure(t, "Could not load history") }) { o ->
            if (g != gen) return@async
            val recs = objects(o.optJSONArray("records"))
            val total = o.optInt("totalRecords", recs.size)
            if (recs.isEmpty()) {
                showEmpty("No history yet", "Grabs, imports and failures show up here.")
                return@async
            }
            val shell = UiKit.column(act)
            shell.addView(overline(F.tf("{0} events", total)).apply { setPadding(dp(4), dp(4), 0, dp(8)) })
            val card = listCard()
            recs.forEach { r ->
                if (card.childCount > 0) card.addView(separator())
                card.addView(historyRow(r), LinearLayout.LayoutParams(-1, -2))
            }
            shell.addView(card)
            pager(shell, pg, total, PAGE_SIZE) { p -> goPage(p) }
            showState(shell)
        }
    }

    protected fun goPage(p: Int) {
        page = maxOf(1, p)
        scroll.scrollTo(0, 0)
        refresh()
    }

    private fun historyRow(r: JSONObject): View {
        val row = listRow()
        row.orientation = LinearLayout.VERTICAL
        val top = UiKit.row(act)
        top.addView(rowTitle(historyTitle(r)), LinearLayout.LayoutParams(0, -2, 1f))
        val (label, color) = when (str(r, "eventType")) {
            "grabbed" -> "Grabbed" to AppTheme.accent()
            "downloadFolderImported", "movieFolderImported", "seriesFolderImported" -> "Imported" to AppTheme.success()
            "downloadFailed" -> "Download failed" to AppTheme.danger()
            "movieFileDeleted", "episodeFileDeleted" -> "File deleted" to AppTheme.warning()
            "movieFileRenamed", "episodeFileRenamed" -> "Renamed" to AppTheme.textMuted()
            "downloadIgnored" -> "Ignored" to AppTheme.textMuted()
            "" -> "Event" to AppTheme.textMuted()
            else -> F.capitalize(str(r, "eventType")) to AppTheme.textMuted()
        }
        top.addView(UiKit.badge(act, F.tr(label), color), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        row.addView(top, LinearLayout.LayoutParams(-1, -2))
        val data = r.optJSONObject("data")
        row.addView(rowMeta(F.joinDot(historyMeta(r), F.relTime(str(r, "date")), qualityName(r), str(data, "reason"))),
            LinearLayout.LayoutParams(-1, -2))
        val src = str(r, "sourceTitle")
        if (src.isNotEmpty()) {
            val st = UiKit.singleLine(UiKit.caption(act, src))
            st.ellipsize = TextUtils.TruncateAt.MIDDLE
            st.setPadding(0, dp(2), 0, 0)
            row.addView(st, LinearLayout.LayoutParams(-1, -2))
        }
        val id = historyItemId(r)
        if (id > 0) row.setOnClickListener { openItem(id) } else row.isClickable = false
        return row
    }

    // ================================================================== interactive release search

    /** Opens a sheet, runs [search] (slow) and lists the releases, accepted first, with Grab buttons. */
    protected fun showReleases(subtitle: String, search: (A) -> JSONArray) {
        val s = Sheet("Interactive search", subtitle)
        val list = UiKit.column(act)
        list.addView(UiKit.loading(act, F.tr("Searching your indexers… this can take a minute.")))
        s.add(list)
        s.box.addView(UiKit.buttonRow(act, UiKit.outline(act, F.tr("Close")) { s.dismiss() }))
        s.show()
        async(search, { t ->
            if (!s.isShowing) return@async
            list.removeAllViews()
            list.addView(inlineError(t))
        }, slow = true) { arr ->
            if (!s.isShowing) return@async
            list.removeAllViews()
            val rel = objects(arr).sortedWith(Comparator { a, b ->
                val ra = isRejected(a)
                val rb = isRejected(b)
                if (ra != rb) return@Comparator if (ra) 1 else -1
                val wa = a.optInt("releaseWeight", Int.MAX_VALUE)
                val wb = b.optInt("releaseWeight", Int.MAX_VALUE)
                if (wa != wb) return@Comparator wa.compareTo(wb)
                b.optInt("seeders").compareTo(a.optInt("seeders"))
            })
            if (rel.isEmpty()) {
                list.addView(UiKit.empty(act, F.tr("No releases found"), F.tr("Check that Prowlarr has working indexers.")))
                return@async
            }
            val accepted = rel.count { !isRejected(it) }
            list.addView(overline(F.tf("{0} releases · {1} accepted", rel.size, accepted)))
            rel.take(80).forEachIndexed { i, r ->
                if (i > 0) list.addView(separator(0))
                list.addView(releaseRow(r, s), LinearLayout.LayoutParams(-1, -2))
            }
        }
    }

    private fun releaseRow(r: JSONObject, sheet: Sheet): View {
        val box = UiKit.column(act)
        box.setPadding(dp(2), dp(10), dp(2), dp(10))
        val t = UiKit.text(act, r.optString("title", "?"), 13.5f, AppTheme.text(), UiKit.MEDIUM)
        t.maxLines = 3
        t.ellipsize = TextUtils.TruncateAt.END
        box.addView(t)
        val torrent = str(r, "protocol").equals("torrent", true)
        val meta = UiKit.caption(act, F.joinDot(qualityName(r), F.size(r.optLong("size")), str(r, "indexer"),
            F.ageMinutes(r.optDouble("ageMinutes", r.optInt("age") * 1440.0))))
        meta.setPadding(0, dp(4), 0, 0)
        box.addView(meta)
        if (torrent) {
            val peers = UiKit.caption(act, F.tf("{0} seeders · {1} peers", r.optInt("seeders"), r.optInt("leechers")))
            if (r.optInt("seeders") == 0) peers.setTextColor(AppTheme.danger())
            box.addView(peers)
        }
        val rejected = isRejected(r)
        val rej = r.optJSONArray("rejections")
        for (i in 0 until minOf(2, rej?.length() ?: 0)) {
            val o = rej!!.opt(i)
            val reason = if (o is JSONObject) o.optString("reason", "") else o.toString()
            if (reason.isEmpty() || reason == "null") continue
            box.addView(UiKit.caption(act, "• $reason").apply {
                setTextColor(AppTheme.warning())
                setPadding(0, dp(2), 0, 0)
            })
        }
        val grab = compact(if (rejected) UiKit.outline(act, F.tr("Grab anyway"), null) else UiKit.primary(act, F.tr("Grab"), null))
        grab.setOnClickListener {
            val go = {
                action(grab, "Sent to the download client", {
                    grab.text = F.tr("Sent")
                    setBusy(grab, true)
                }, slow = true) { api -> grab(api, r) }
            }
            if (rejected) {
                confirm("Grab a rejected release?",
                    F.tf("{0} rejected this release for the reasons shown. Download it anyway?", serviceName), "Grab anyway") { go() }
            } else go()
        }
        val actions = UiKit.row(act)
        actions.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        actions.setPadding(0, dp(8), 0, 0)
        actions.addView(grab, LinearLayout.LayoutParams(-2, dp(36)))
        box.addView(actions, LinearLayout.LayoutParams(-1, -2))
        return box
    }

    // ================================================================== add dialog scaffold

    /** Search sheet for adding a series / movie: [lookup] runs on submit, [row] renders each result. */
    protected fun showLookupSheet(title: String, hint: String, tip: String?, lookup: (A, String) -> JSONArray,
                                  row: (JSONObject, Sheet) -> View) {
        val s = Sheet(title)
        val bar = UiKit.row(act)
        val term = UiKit.input(act, F.tr(hint))
        term.imeOptions = EditorInfo.IME_ACTION_SEARCH
        term.inputType = InputType.TYPE_CLASS_TEXT
        bar.addView(term, LinearLayout.LayoutParams(0, -2, 1f))
        val go = UiKit.primary(act, F.tr("Search"), null)
        bar.addView(go, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        s.add(bar)
        val results = UiKit.column(act)
        if (tip != null) results.addView(UiKit.caption(act, F.tr(tip)).apply { setPadding(dp(2), dp(10), 0, 0) })
        s.add(results, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        s.box.addView(UiKit.buttonRow(act, UiKit.outline(act, F.tr("Close")) { s.dismiss() }))
        var seq = 0
        val run = run@{
            val q = term.text.toString().trim()
            if (q.isEmpty() || !go.isEnabled) return@run
            val my = ++seq
            results.removeAllViews()
            results.addView(UiKit.loading(act, F.tr("Searching…")))
            setBusy(go, true)
            async({ api -> lookup(api, q) }, { t ->
                if (my != seq) return@async
                setBusy(go, false)
                results.removeAllViews()
                results.addView(inlineError(t))
            }, slow = true) { arr ->
                if (my != seq || !s.isShowing) return@async
                setBusy(go, false)
                results.removeAllViews()
                if (arr.length() == 0) {
                    results.addView(UiKit.empty(act, F.tr("No results"), F.tr("Check the spelling or try the original title.")))
                    return@async
                }
                objects(arr).take(30).forEachIndexed { i, r ->
                    if (i > 0) results.addView(separator(0))
                    results.addView(row(r, s), LinearLayout.LayoutParams(-1, -2))
                }
            }
        }
        go.setOnClickListener { run() }
        term.setOnEditorActionListener { _, _, _ ->
            run()
            true
        }
        s.show()
        term.requestFocus()
    }

    // ================================================================== system section

    protected fun loadSystem() {
        val g = gen
        showLoading("Loading system status…")
        async({ api ->
            val o = JSONObject()
            o.put("status", fetchStatus(api))
            for ((k, f) in systemExtras()) try { o.put(k, f(api)) } catch (ignored: Throwable) {}
            o
        }, { t -> if (g == gen) showFailure(t, "Could not load system status") }) { o ->
            if (g == gen) renderSystem(o)
        }
    }

    protected abstract fun fetchStatus(api: A): JSONObject
    protected abstract fun systemExtras(): List<Pair<String, (A) -> Any>>

    /** Task buttons: label, command name, toast. */
    protected abstract fun tasks(): List<Triple<String, String, String>>
    protected open fun onVersion(v: String) {}

    private fun sysCard(shell: LinearLayout, title: String): LinearLayout =
        card().also {
            it.addView(overline(title))
            shell.addView(it)
        }

    private fun renderSystem(o: JSONObject) {
        val shell = UiKit.column(act)
        val st = o.optJSONObject("status")
        var c = sysCard(shell, "Status")
        if (st != null) {
            val v = str(st, "version")
            if (v.isNotEmpty()) onVersion(v)
            c.addView(kv("Version", v))
            c.addView(kv("System", "${str(st, "osName")} ${str(st, "osVersion")}".trim()))
            val rt = "${str(st, "runtimeName")} ${str(st, "runtimeVersion")}".trim()
            if (rt.isNotEmpty()) c.addView(kv("Runtime", rt))
            val started = F.dateTime(str(st, "startTime"))
            if (started.isNotEmpty()) c.addView(kv("Started", started))
            if (str(st, "appData").isNotEmpty()) c.addView(kvMono("App data", str(st, "appData")))
        }

        c = sysCard(shell, "Health")
        val health = objects(o.optJSONArray("health"))
        if (health.isEmpty()) {
            c.addView(UiKit.badge(act, F.tr("No problems detected"), AppTheme.success()), LinearLayout.LayoutParams(-2, -2))
        }
        health.forEachIndexed { i, h ->
            val type = str(h, "type").lowercase(Locale.ROOT)
            val (label, color) = when (type) {
                "error" -> "Error" to AppTheme.danger()
                "warning" -> "Warning" to AppTheme.warning()
                else -> "Notice" to AppTheme.accent()
            }
            val row = UiKit.column(act)
            row.setPadding(0, if (i == 0) 0 else dp(10), 0, 0)
            row.addView(UiKit.badge(act, F.tr(label), color), LinearLayout.LayoutParams(-2, -2))
            row.addView(UiKit.body(act, str(h, "message")).apply { setPadding(0, dp(4), 0, 0) })
            c.addView(row)
        }

        val disk = objects(o.optJSONArray("disk"))
        if (disk.isNotEmpty()) {
            c = sysCard(shell, "Disk space")
            disk.forEachIndexed { i, d ->
                val total = d.optLong("totalSpace")
                val free = d.optLong("freeSpace")
                val label = str(d, "label")
                val p = UiKit.mono(act, str(d, "path") + if (label.isEmpty()) "" else "  ($label)")
                p.setTextIsSelectable(false)
                p.setPadding(0, if (i > 0) dp(12) else 0, 0, 0)
                c.addView(p)
                val used = if (total > 0) ((total - free) * 100 / total).toInt() else 0
                c.addView(UiKit.progress(act, used, if (used >= 95) AppTheme.danger() else if (used >= 85) AppTheme.warning() else AppTheme.accent()))
                c.addView(UiKit.caption(act, F.tf("{0} free of {1}", F.size(free), F.size(total))).apply { setPadding(0, dp(4), 0, 0) })
            }
        }

        c = sysCard(shell, "Root folders")
        val roots = objects(o.optJSONArray("roots"))
        if (roots.isEmpty()) c.addView(UiKit.caption(act, F.tr("No root folder yet. Nothing can be added until you add one.")))
        roots.forEach { rf ->
            val row = UiKit.row(act)
            row.setPadding(0, dp(6), 0, dp(6))
            val tx = UiKit.column(act)
            tx.addView(UiKit.mono(act, str(rf, "path")).apply { setTextIsSelectable(false) })
            val ok = rf.optBoolean("accessible", true)
            val fs = UiKit.caption(act, if (ok) F.tf("{0} free", F.size(rf.optLong("freeSpace"))) else F.tr("Not accessible"))
            if (!ok) fs.setTextColor(AppTheme.danger())
            tx.addView(fs)
            row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
            val rid = rf.optInt("id")
            val rm = compact(UiKit.danger(act, F.tr("Remove"), null))
            rm.setOnClickListener {
                confirm("Remove root folder?", F.tf("{0} stops using this folder. Files on disk are not deleted.", serviceName),
                    "Remove", true) { action(rm, "Root folder removed", { refresh() }) { api -> deleteRootFolder(api, rid) } }
            }
            row.addView(rm, LinearLayout.LayoutParams(-2, dp(32)))
            c.addView(row)
        }
        c.addView(UiKit.buttonRow(act, UiKit.outline(act, F.tr("Add root folder")) { if (!debounce()) showAddRoot() }))

        val profs = objects(o.optJSONArray("profiles"))
        c = sysCard(shell, "Quality profiles")
        if (profs.isEmpty()) c.addView(UiKit.caption(act, F.tr("None configured.")))
        profs.forEach { p ->
            c.addView(kv(p.optString("name", "?"), F.tr(if (p.optBoolean("upgradeAllowed")) "Upgrades allowed" else "No upgrades")))
        }

        providerCard(shell, "Indexers", o.optJSONArray("indexers"), "indexer", "Indexers are synced from Prowlarr.")
        providerCard(shell, "Download clients", o.optJSONArray("clients"), "downloadclient", null)

        c = sysCard(shell, "Tasks")
        tasks().chunked(2).forEach { pair ->
            c.addView(UiKit.buttonRow(act, *pair.map { (label, cmd, msg) ->
                val b = UiKit.outline(act, F.tr(label), null)
                b.setOnClickListener { action(b, msg) { api -> command(api, cmd) } }
                b
            }.toTypedArray()))
        }
        shell.addView(UiKit.caption(act, F.tf("Advanced settings are in {0}'s own web interface.", serviceName))
            .apply { setPadding(dp(4), 0, dp(4), 0) })
        showState(shell)
    }

    private fun providerCard(shell: LinearLayout, title: String, arr: JSONArray?, kind: String, note: String?) {
        val c = sysCard(shell, title)
        val list = objects(arr)
        if (list.isEmpty()) c.addView(UiKit.caption(act, F.tr("None configured.")))
        list.forEach { o ->
            val on = if (kind == "indexer")
                o.optBoolean("enableRss") || o.optBoolean("enableAutomaticSearch") || o.optBoolean("enableInteractiveSearch")
            else o.optBoolean("enable", true)
            val row = UiKit.row(act)
            row.setPadding(0, dp(6), 0, dp(6))
            val tx = UiKit.column(act)
            tx.addView(rowTitle(o.optString("name", "?")))
            tx.addView(rowMeta(F.joinDot(o.optString("implementationName", o.optString("implementation", "")),
                F.capitalize(str(o, "protocol")))))
            row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(UiKit.badge(act, F.tr(if (on) "Enabled" else "Disabled"), if (on) AppTheme.success() else AppTheme.textMuted()))
            c.addView(row)
        }
        if (list.isNotEmpty()) {
            val test = UiKit.outline(act, F.tr("Test all"), null)
            test.setOnClickListener { runTestAll(test, kind, list) }
            c.addView(UiKit.buttonRow(act, test))
        }
        if (note != null) c.addView(UiKit.caption(act, F.tr(note)).apply { setPadding(0, dp(8), 0, 0) })
    }

    private fun runTestAll(b: Button, kind: String, providers: List<JSONObject>) {
        if (!b.isEnabled) return
        setBusy(b, true)
        b.text = F.tr("Testing…")
        async({ api -> testAll(api, kind) }, { t ->
            setBusy(b, false)
            b.text = F.tr("Test all")
            toast(errorText(t))
        }, slow = true) { res ->
            setBusy(b, false)
            b.text = F.tr("Test all")
            val failed = objects(res).filter { !it.optBoolean("isValid", true) }.map { r ->
                val name = providers.firstOrNull { it.optInt("id") == r.optInt("id") }?.optString("name") ?: "#${r.optInt("id")}"
                val f0 = r.optJSONArray("validationFailures")?.optJSONObject(0)
                name + (f0?.let { ": " + it.optString("errorMessage", "") } ?: "")
            }
            if (failed.isEmpty()) toast(F.tf("All {0} passed the test", maxOf(res.length(), providers.size)))
            else info(F.tf("{0} of {1} failed", failed.size, res.length()), failed.joinToString("\n\n"))
        }
    }

    private fun showAddRoot() {
        val s = Sheet("Add root folder", F.tf("Folder where {0} keeps your media", serviceName))
        val path = field(s.box, "Folder path", "", true, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        path.hint = "/storage/emulated/0/JellyarrMedia"
        val err = UiKit.caption(act, "")
        err.setTextColor(AppTheme.danger())
        err.visibility = View.GONE
        err.setPadding(0, dp(8), 0, 0)
        s.add(err)
        var add: Button? = null
        add = s.buttons("Add") {
            val p = path.text.toString().trim()
            if (p.isEmpty()) {
                err.text = F.tr("Enter a folder path.")
                err.visibility = View.VISIBLE
                return@buttons
            }
            setBusy(add, true)
            err.visibility = View.GONE
            async({ api -> addRootFolder(api, p) }, { t ->
                setBusy(add, false)
                err.text = errorText(t)
                err.visibility = View.VISIBLE
            }) {
                s.dismiss()
                toast("Root folder added")
                refresh()
            }
        }
        s.show()
    }

    /** "1 / 2 · …" style monitored switch that rolls back when the server refuses. */
    protected fun bindMonitorSwitch(sw: android.widget.Switch, apply: (A, Boolean) -> Unit, done: (Boolean) -> Unit) {
        var binding = false
        sw.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            sw.isEnabled = false
            async({ api -> apply(api, checked) }, { t ->
                sw.isEnabled = true
                binding = true
                sw.isChecked = !checked
                binding = false
                toast(errorText(t))
            }) {
                sw.isEnabled = true
                done(checked)
            }
        }
    }

    protected fun copyWith(o: JSONObject, key: String, value: Any): JSONObject =
        JSONObject(o.toString()).apply { put(key, value) }
}
