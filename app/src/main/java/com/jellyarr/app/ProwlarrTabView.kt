package com.jellyarr.app

import com.jellyarr.app.ui.shell.HeaderAction
import com.termux.R
import android.app.Activity
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.jellyarr.app.services.ProwlarrApi
import com.jellyarr.app.ui.F
import com.jellyarr.app.ui.ServiceScreen
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Prowlarr" tab: indexers (health, test, edit, enable / disable, delete, add from the catalogue, test all), search
 * across every indexer (categories, sort) with grab, synced apps, statistics, history and system status.
 */
class ProwlarrTabView(activity: Activity) : ServiceScreen<ProwlarrApi>(
    activity, "Prowlarr", "Indexers and search", arrayOf("Indexers", "Search", "Apps", "Stats", "History", "System"),
    primaryCount = 2,
) {

    private companion object {
        const val S_INDEXERS = 0
        const val S_SEARCH = 1
        const val S_APPS = 2
        const val S_STATS = 3
        const val S_HISTORY = 4
        const val S_SYSTEM = 5
        val IX_FILTERS = arrayOf("All", "Working", "Failing", "Disabled")
        val CAT_NAMES = arrayOf("All", "Movies", "TV", "Audio", "Books", "Other")
        val CAT_IDS = intArrayOf(0, 2000, 5000, 3000, 7000, 8000)
        val SEARCH_SORTS = listOf("Most seeders", "Newest", "Largest", "Smallest")
        const val PAGE_SIZE = 40

        fun s(o: JSONObject?, k: String): String = if (o == null || o.isNull(k)) "" else o.optString(k, "")
        fun str(v: Any?): String = if (v == null || v == JSONObject.NULL) "" else v.toString()
        fun objects(arr: JSONArray?): List<JSONObject> = (0 until (arr?.length() ?: 0)).mapNotNull { arr!!.optJSONObject(it) }

        @Suppress("DEPRECATION")
        fun stripHtml(v: String?): String {
            if (v.isNullOrEmpty()) return ""
            if (v.indexOf('<') < 0 && v.indexOf('&') < 0) return v.trim()
            return try {
                android.text.Html.fromHtml(v).toString().trim()
            } catch (t: Throwable) {
                v.replace(Regex("<[^>]+>"), "").trim()
            }
        }

        fun protocolLabel(p: String) = when (p.lowercase(Locale.ROOT)) {
            "torrent" -> F.tr("Torrent")
            "usenet" -> F.tr("Usenet")
            else -> F.capitalize(p)
        }

        fun privacyLabel(p: String) = when (p) {
            "public" -> F.tr("Public")
            "semiPrivate" -> F.tr("Semi-private")
            "private" -> F.tr("Private")
            else -> F.capitalize(p)
        }

        /** History "data" keys are camelCase on current builds; accept PascalCase too. */
        fun dataStr(data: JSONObject?, key: String): String =
            s(data, key).ifEmpty { s(data, key.substring(0, 1).uppercase(Locale.ROOT) + key.substring(1)) }
    }

    private var page = 1
    private var query = ""
    private var indexers: JSONArray? = null
    private var statuses: JSONArray? = null
    private var schema: JSONArray? = null
    private var schemaLoading = false
    private val names = HashMap<Int, String>()
    private var version: String? = null
    private var versionLoading = false

    private var searchCat = 0
    private var searchSort = 0
    private var searchQuery = ""
    private var searchResults: JSONArray? = null
    private var searchBox: LinearLayout? = null
    private var searchButton: Button? = null

    private var rowsBox: LinearLayout? = null
    private var countView: TextView? = null

    private var summaryBox: LinearLayout? = null
    private var ixFilter = 0

    override fun headerActions(): List<HeaderAction> {
        val all = super.headerActions()
        return listOf(all[0], HeaderAction(R.drawable.ic_add, "Add indexer", Runnable { showAddIndexer() })) + all.drop(1)
    }

    override fun sectionIcon(i: Int): Int = when (i) {
        S_APPS -> R.drawable.ic_sync
        S_STATS -> R.drawable.ic_chart
        S_HISTORY -> R.drawable.ic_history
        else -> R.drawable.ic_settings
    }

    override fun api(): ProwlarrApi = ProwlarrApi.get(act)

    override fun errorText(t: Throwable): String =
        if (ProwlarrApi.isOffline(t)) F.tr("Prowlarr is not running") else F.firstLine(t)

    override fun onLeaveSection() {
        page = 1
    }

    override fun clearRefs() {
        rowsBox = null
        countView = null
        summaryBox = null
        searchBox = null
        searchButton = null
    }

    override fun onBack(): Boolean {
        if (section == S_HISTORY && page > 1) {
            page--
            scroll.scrollTo(0, 0)
            refresh()
            return true
        }
        if (section != S_INDEXERS) {
            go(S_INDEXERS)
            return true
        }
        return false
    }

    override fun refresh() {
        gen++
        renderNav()
        loadVersionOnce()
        when (section) {
            S_SEARCH -> renderSearch()
            S_APPS -> loadApps()
            S_STATS -> loadStats()
            S_HISTORY -> loadHistory()
            S_SYSTEM -> loadSystem()
            else -> loadIndexers()
        }
    }

    private fun updateHeader() {
        val n = indexers?.length()
        setSubtitle(when {
            version != null && n != null -> F.tf("Prowlarr v{0} · {1} indexers", version, n)
            version != null -> F.tf("Prowlarr v{0}", version)
            else -> null
        })
    }

    private fun loadVersionOnce() {
        if (version != null || versionLoading) return
        versionLoading = true
        async({ api -> api.status() }, { versionLoading = false }) { st ->
            versionLoading = false
            s(st, "version").takeIf { it.isNotEmpty() }?.let {
                version = it
                updateHeader()
            }
        }
    }

    private fun showFailure(t: Throwable, what: String) {
        showState(if (ProwlarrApi.isOffline(t)) offlineCard("prowlarr", "Prowlarr", { ProwlarrApi.isPortOpen() })
        else errorCard(what, errorText(t)))
    }

    private fun inlineError(t: Throwable): View = UiKit.error(act, F.tr("Prowlarr reported an error"), errorText(t), null, null)

    private fun remember(arr: JSONArray?) = objects(arr).forEach { if (it.optInt("id") > 0) names[it.optInt("id")] = it.optString("name") }

    private fun put(o: JSONObject, k: String, v: Any?) {
        try { o.put(k, v ?: JSONObject.NULL) } catch (ignored: Exception) {}
    }

    // ================================================================== indexers

    private fun loadIndexers() {
        val g = gen
        if (indexers != null) renderIndexers() else showLoading("Loading indexers…")
        async({ api ->
            val o = JSONObject().put("indexers", api.indexers())
            try { o.put("status", api.indexerStatus()) } catch (ignored: Throwable) {}
            o
        }, { t ->
            if (g != gen) return@async
            if (indexers == null || ProwlarrApi.isOffline(t)) {
                indexers = null
                showFailure(t, "Could not load Prowlarr")
            } else toast(errorText(t))
        }) { o ->
            if (g != gen) return@async
            val fresh = rowsBox?.parent == null
            indexers = o.optJSONArray("indexers")
            statuses = o.optJSONArray("status")
            remember(indexers)
            updateHeader()
            if (fresh) renderIndexers() else fillIndexerRows()
        }
    }

    private fun renderIndexers() {
        val shell = UiKit.column(act)
        val summary = UiKit.column(act)
        shell.addView(summary, LinearLayout.LayoutParams(-1, -2))
        val info = UiKit.row(act)
        info.setPadding(dp(2), dp(4), 0, dp(8))
        val count = UiKit.caption(act, "")
        info.addView(count, LinearLayout.LayoutParams(0, -2, 1f))
        val testAll = compact(UiKit.outline(act, F.tr("Test all"), null))
        testAll.setOnClickListener { testAllIndexers(testAll) }
        info.addView(testAll, LinearLayout.LayoutParams(-2, dp(34)))
        shell.addView(info, LinearLayout.LayoutParams(-1, -2))
        val rows = UiKit.column(act)
        shell.addView(rows, LinearLayout.LayoutParams(-1, -2))
        showState(shell)
        val tb = listToolbar("Search your indexers", query, {
            query = it
            fillIndexerRows()
        }, null, false, null, IX_FILTERS, { ixFilter }) {
            ixFilter = it
            scroll.scrollTo(0, 0)
            fillIndexerRows()
        }
        setToolbar(tb.view)
        summaryBox = summary
        countView = count
        rowsBox = rows
        fillIndexerRows()
    }

    /** indexerId -> epoch ms until which Prowlarr keeps the indexer disabled (only future entries). */
    private fun failingUntil(): Map<Int, Long> {
        val now = System.currentTimeMillis()
        return objects(statuses).mapNotNull { st ->
            val till = F.parseIso(s(st, "disabledTill"))
            if (till > now) st.optInt("indexerId") to till else null
        }.toMap()
    }

    private fun fillIndexerRows() {
        val rows = rowsBox ?: return
        val all = objects(indexers ?: return)
        rows.removeAllViews()
        val failing = failingUntil()
        val f = query.trim().lowercase(Locale.ROOT)
        val off = all.count { !it.optBoolean("enable") }
        summaryBox?.let { box ->
            box.removeAllViews()
            if (all.isNotEmpty()) box.addView(summaryCard(R.drawable.ic_service_prowlarr, F.tf("{0} indexers", all.size),
                F.tf("{0} failing", failing.size), F.joinDot(F.tf("{0} working", all.size - failing.size - off),
                    if (off > 0) F.tf("{0} disabled", off) else "")))
        }
        val list = all.filter { ix ->
            val id = ix.optInt("id")
            val enabled = ix.optBoolean("enable")
            val okFilter = when (ixFilter) {
                1 -> enabled && !failing.containsKey(id)
                2 -> failing.containsKey(id)
                3 -> !enabled
                else -> true
            }
            okFilter && (f.isEmpty() || ix.optString("name", "").lowercase(Locale.ROOT).contains(f))
        }
            .sortedWith(compareBy<JSONObject> { if (failing.containsKey(it.optInt("id"))) 0 else 1 }
                .thenBy { it.optString("name").lowercase(Locale.ROOT) })
        val bad = failing.size
        setText(countView, (if (list.size == all.size) F.tf("{0} indexers", all.size) else F.tf("{0} of {1} indexers", list.size, all.size)) +
            if (bad > 0) " · " + F.tf("{0} failing", bad) else "")
        if (list.isEmpty()) {
            rows.addView(if (all.isEmpty())
                UiKit.empty(act, F.tr("No indexers yet"), F.tr("Tap Add indexer to pick one from Prowlarr's catalogue."))
            else UiKit.empty(act, F.tr("No matches"), F.tr("Try another search.")))
            return
        }
        val card = listCard()
        list.forEach { o ->
            if (card.childCount > 0) card.addView(separator())
            card.addView(indexerRow(o, failing[o.optInt("id")] ?: 0L))
        }
        rows.addView(card)
    }

    private fun fmtUntil(ms: Long): String {
        val pattern = if (ms - System.currentTimeMillis() < 20 * 3600000L) "HH:mm" else "d MMM, HH:mm"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ms))
    }

    private fun indexerRow(ix: JSONObject, failingTill: Long): View {
        val row = listRow()
        val enabled = ix.optBoolean("enable")
        val tx = UiKit.column(act)
        val name = rowTitle(ix.optString("name"))
        if (!enabled) name.setTextColor(AppTheme.textMuted())
        tx.addView(name)
        tx.addView(rowMeta(F.joinDot(protocolLabel(s(ix, "protocol")), privacyLabel(s(ix, "privacy")),
            F.tf("Priority {0}", ix.optInt("priority", 25)))))
        if (failingTill > 0) {
            tx.addView(UiKit.caption(act, F.tf("Paused after errors until {0}", fmtUntil(failingTill))).apply {
                setTextColor(AppTheme.danger())
                setPadding(0, dp(2), 0, 0)
            })
        }
        row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
        val badge = when {
            failingTill > 0 -> UiKit.badge(act, F.tr("Failing"), AppTheme.danger())
            enabled -> UiKit.badge(act, F.tr("Enabled"), AppTheme.success())
            else -> UiKit.badge(act, F.tr("Disabled"), AppTheme.textMuted())
        }
        row.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        row.setOnClickListener { if (!debounce()) showIndexerSheet(ix, failingTill) }
        return row
    }

    private fun showIndexerSheet(ix: JSONObject, failingTill: Long) {
        val enabled = ix.optBoolean("enable")
        val sheet = Sheet(ix.optString("name"),
            F.joinDot(s(ix, "implementationName"), if (s(ix, "definitionName") == s(ix, "name")) "" else s(ix, "definitionName")))
        sheet.add(kv("Status", if (failingTill > 0) F.tf("Failing until {0}", fmtUntil(failingTill)) else F.tr(if (enabled) "Enabled" else "Disabled")))
        sheet.add(kv("Protocol", protocolLabel(s(ix, "protocol"))))
        sheet.add(kv("Privacy", privacyLabel(s(ix, "privacy"))))
        sheet.add(kv("Priority", ix.optInt("priority", 25).toString()))
        if (s(ix, "language").isNotEmpty()) sheet.add(kv("Language", s(ix, "language")))
        F.dateTime(s(ix, "added")).takeIf { it.isNotEmpty() }?.let { sheet.add(kv("Added", it)) }
        val url = indexerUrl(ix)
        if (url.isNotEmpty()) sheet.add(kvMono("URL", url))
        val desc = stripHtml(s(ix, "description"))
        if (desc.isNotEmpty()) sheet.add(UiKit.body(act, desc).apply { setPadding(0, dp(10), 0, 0) })
        val test = UiKit.primary(act, F.tr("Test"), null)
        test.setOnClickListener { action(test, "Test passed", slow = true) { api -> api.testIndexer(ix) } }
        val edit = UiKit.outline(act, F.tr("Edit")) {
            sheet.dismiss()
            openIndexerForm(ix, false)
        }
        sheet.box.addView(UiKit.buttonRow(act, test, edit))
        val toggle = UiKit.outline(act, F.tr(if (enabled) "Disable" else "Enable"), null)
        toggle.setOnClickListener {
            val upd = JSONObject(ix.toString())
            put(upd, "enable", !enabled)
            // forceSave: switching an indexer on or off must not depend on it passing a test.
            action(toggle, if (enabled) "Indexer disabled" else "Indexer enabled", {
                sheet.dismiss()
                indexers = null
                refresh()
            }) { api -> api.updateIndexer(upd, true) }
        }
        val del = UiKit.danger(act, F.tr("Delete"), null)
        del.setOnClickListener {
            confirm("Delete indexer?", F.tf("{0} is removed from Prowlarr and from every synced app.", ix.optString("name")),
                "Delete", true) {
                action(del, "Indexer deleted", {
                    sheet.dismiss()
                    indexers = null
                    refresh()
                }) { api -> api.deleteIndexer(ix.optInt("id")) }
            }
        }
        sheet.box.addView(UiKit.buttonRow(act, toggle, del))
        sheet.box.addView(UiKit.buttonRow(act, UiKit.outline(act, F.tr("Close")) { sheet.dismiss() }))
        sheet.show()
    }

    private fun indexerUrl(ix: JSONObject): String {
        objects(ix.optJSONArray("fields")).firstOrNull { it.optString("name") == "baseUrl" && str(it.opt("value")).isNotEmpty() }
            ?.let { return str(it.opt("value")) }
        val urls = ix.optJSONArray("indexerUrls")
        return if (urls != null && urls.length() > 0) urls.optString(0, "") else ""
    }

    private fun testAllIndexers(b: Button) {
        if (!b.isEnabled) return
        setBusy(b, true)
        b.text = F.tr("Testing…")
        async({ api -> api.testAllIndexers() }, { t ->
            setBusy(b, false)
            b.text = F.tr("Test all")
            toast(errorText(t))
        }, slow = true) { res ->
            setBusy(b, false)
            b.text = F.tr("Test all")
            val failed = objects(res).filter { !it.optBoolean("isValid", true) }.map { r ->
                val f0 = r.optJSONArray("validationFailures")?.optJSONObject(0)
                (names[r.optInt("id")] ?: "#${r.optInt("id")}") + (f0?.let { ": " + it.optString("errorMessage", "") } ?: "")
            }
            if (failed.isEmpty()) toast(F.tf("All {0} passed the test", res.length()))
            else info(F.tf("{0} of {1} failed", failed.size, res.length()), failed.joinToString("\n\n"))
            indexers = null
            if (section == S_INDEXERS) loadIndexers()
        }
    }

    // ------------------------------------------------------------------ add indexer (definition picker)

    private fun showAddIndexer() {
        val sheet = Sheet("Add indexer", F.tr("Pick a definition from Prowlarr's catalogue"))
        val term = UiKit.input(act, F.tr("Search definitions"))
        sheet.add(term)
        val results = UiKit.column(act)
        sheet.add(results)
        sheet.box.addView(UiKit.buttonRow(act, UiKit.outline(act, F.tr("Close")) { sheet.dismiss() }))
        val fill = fill@{
            results.removeAllViews()
            val all = schema ?: return@fill
            val f = term.text.toString().trim().lowercase(Locale.ROOT)
            val list = objects(all).filter { sc ->
                f.isEmpty() || "${sc.optString("name", "")} ${s(sc, "implementationName")} ${s(sc, "language")}"
                    .lowercase(Locale.ROOT).contains(f)
            }.sortedBy { it.optString("name").lowercase(Locale.ROOT) }
            if (list.isEmpty()) {
                results.addView(UiKit.empty(act, F.tr("No matches"), F.tr("Try another name.")))
                return@fill
            }
            results.addView(UiKit.caption(act, if (list.size > 80) F.tf("{0} definitions · showing 80", list.size)
            else F.tf("{0} definitions", list.size)).apply { setPadding(dp(2), dp(8), 0, dp(4)) })
            list.take(80).forEach { sc ->
                val row = listRow()
                row.setPadding(dp(4), dp(10), dp(4), dp(10))
                val tx = UiKit.column(act)
                tx.addView(rowTitle(sc.optString("name", s(sc, "implementationName"))))
                tx.addView(rowMeta(F.joinDot(protocolLabel(s(sc, "protocol")), privacyLabel(s(sc, "privacy")), s(sc, "language"))))
                val desc = stripHtml(s(sc, "description"))
                if (desc.isNotEmpty()) tx.addView(UiKit.caption(act, desc).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, 0)
                })
                row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
                row.setOnClickListener {
                    if (debounce()) return@setOnClickListener
                    sheet.dismiss()
                    openIndexerForm(sc, true)
                }
                results.addView(row)
            }
        }
        var pending: Runnable? = null
        term.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(cs: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(cs: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                pending?.let { main.removeCallbacks(it) }
                pending = Runnable { fill() }.also { main.postDelayed(it, 200) }
            }
        })
        sheet.show()
        if (schema != null) {
            fill()
            return
        }
        results.addView(UiKit.loading(act, F.tr("Loading the indexer catalogue…")))
        if (schemaLoading) return
        schemaLoading = true
        async({ api -> api.indexerSchema() }, { t ->
            schemaLoading = false
            if (!sheet.isShowing) return@async
            results.removeAllViews()
            results.addView(inlineError(t))
        }) { arr ->
            schemaLoading = false
            schema = arr
            if (sheet.isShowing) fill()
        }
    }

    /** Loads the app (sync) profiles, then opens the add / edit form. */
    private fun openIndexerForm(src: JSONObject, isNew: Boolean) {
        async({ api -> api.appProfiles() }, { showIndexerForm(src, isNew, null) }) { arr -> showIndexerForm(src, isNew, arr) }
    }

    // ------------------------------------------------------------------ add / edit form

    private fun showIndexerForm(src: JSONObject, isNew: Boolean, profiles: JSONArray?) {
        val ix = JSONObject(src.toString())
        if (isNew) {
            ix.remove("id")
            put(ix, "enable", true)
            if (ix.optString("name", "").isEmpty()) put(ix, "name", ix.optString("implementationName"))
            if (ix.optInt("priority", 0) <= 0) put(ix, "priority", 25)
            if (ix.optJSONArray("tags") == null) put(ix, "tags", JSONArray())
        }
        val fields = ix.optJSONArray("fields") ?: JSONArray()
        val sheet = Sheet(if (isNew) "Add indexer" else "Edit indexer", ix.optString("implementationName", ix.optString("name")))
        val body = sheet.box
        val err = UiKit.caption(act, "")
        err.setTextColor(AppTheme.danger())
        err.visibility = View.GONE
        err.setPadding(0, dp(6), 0, 0)
        body.addView(err)

        body.addView(textField("Name", "", ix.optString("name"), InputType.TYPE_CLASS_TEXT, false) { put(ix, "name", it.trim()) })
        body.addView(switchField("Enable", "", ix.optBoolean("enable", true)) { put(ix, "enable", it) })
        body.addView(textField("Priority", F.tr("1 is used first, 50 last. Default 25."), ix.optInt("priority", 25).toString(),
            InputType.TYPE_CLASS_NUMBER, false) { v -> v.trim().toIntOrNull()?.let { put(ix, "priority", it) } })
        val profs = objects(profiles)
        if (profs.isNotEmpty()) {
            var cur = profs.indexOfFirst { it.optInt("id") == ix.optInt("appProfileId", -1) }
            if (cur < 0) {
                cur = 0
                put(ix, "appProfileId", profs[0].optInt("id"))
            }
            val sel = intArrayOf(cur)
            pickField(body, "Sync profile", profs.map { it.optString("name") }, sel) { put(ix, "appProfileId", profs[it].optInt("id")) }
        }

        val fieldsBox = UiKit.column(act)
        body.addView(fieldsBox, LinearLayout.LayoutParams(-1, -2))
        var adv = false
        val build = {
            fieldsBox.removeAllViews()
            val skipped = BooleanArray(1)
            for (f in objects(fields)) {
                if (f.optBoolean("advanced") && !adv) continue
                fieldView(f, skipped)?.let { fieldsBox.addView(it) }
            }
            if (skipped[0]) {
                fieldsBox.addView(UiKit.caption(act, F.tr("Some settings of this indexer can only be changed in Prowlarr's web interface."))
                    .apply { setPadding(0, dp(10), 0, 0) })
            }
        }
        build()
        if (objects(fields).any { it.optBoolean("advanced") }) {
            val advBtn = UiKit.outline(act, F.tr("Show advanced settings"), null)
            advBtn.setOnClickListener {
                adv = !adv
                advBtn.text = F.tr(if (adv) "Hide advanced settings" else "Show advanced settings")
                build()
            }
            body.addView(UiKit.buttonRow(act, advBtn))
        }

        val cancel = UiKit.outline(act, F.tr("Cancel")) { sheet.dismiss() }
        val test = UiKit.outline(act, F.tr("Test"), null)
        val save = UiKit.primary(act, F.tr("Save"), null)
        var force = false
        val showErr = { msg: String ->
            err.text = msg
            err.visibility = View.VISIBLE
            (body.parent as? ScrollView)?.let { sv -> sv.post { sv.smoothScrollTo(0, 0) } }
        }
        test.setOnClickListener {
            err.visibility = View.GONE
            setBusy(test, true)
            async({ api -> api.testIndexer(ix) }, { t ->
                setBusy(test, false)
                showErr(errorText(t))
            }, slow = true) {
                setBusy(test, false)
                toast("Test passed")
            }
        }
        save.setOnClickListener {
            val prio = ix.optInt("priority", 25)
            if (prio < 1 || prio > 50) {
                showErr(F.tr("Priority must be between 1 and 50."))
                return@setOnClickListener
            }
            if (ix.optString("name", "").isBlank()) {
                showErr(F.tr("Enter a name."))
                return@setOnClickListener
            }
            val forceSave = force
            err.visibility = View.GONE
            setBusy(save, true)
            setBusy(test, true)
            save.text = F.tr("Saving…")
            async({ api -> if (isNew) api.addIndexer(ix, forceSave) else api.updateIndexer(ix, forceSave) }, { t ->
                setBusy(save, false)
                setBusy(test, false)
                if (ProwlarrApi.isValidationError(t) && !forceSave) {
                    force = true
                    save.text = F.tr("Save anyway")
                    showErr(errorText(t) + "\n" + F.tr("Fix the settings, or tap Save anyway to keep them without a passing test."))
                } else {
                    save.text = F.tr(if (force) "Save anyway" else "Save")
                    showErr(errorText(t))
                }
            }, slow = true) {
                sheet.dismiss()
                toast(if (isNew) "Indexer added" else "Indexer saved")
                indexers = null
                section = S_INDEXERS
                refresh()
            }
        }
        body.addView(UiKit.buttonRow(act, cancel, test, save))
        sheet.show()
    }

    /** Editor for one schema field; null for field types that cannot be edited here. */
    private fun fieldView(f: JSONObject, skipped: BooleanArray): View? {
        val hidden = f.optString("hidden", "visible")
        val v = f.opt("value")
        if (hidden.equals("hidden", true)) return null
        if (hidden.equals("hiddenIfNotSet", true) && str(v).isEmpty()) return null
        val type = f.optString("type", "textbox")
        val label = str(f.opt("label")).ifEmpty { f.optString("name") }
        val help = stripHtml(str(f.opt("helpText")))
        if (type == "info") {
            val text = stripHtml(str(v)).ifEmpty { help }
            if (text.isEmpty()) return null
            return UiKit.caption(act, text).apply { setPadding(dp(2), dp(12), 0, 0) }
        }
        if (type in setOf("captcha", "oAuth", "cardigannCaptcha", "tag", "tagSelect", "keyValueList")) {
            skipped[0] = true
            return null
        }
        if (type == "checkbox") {
            val on = if (v is Boolean) v else str(v).equals("true", true)
            return switchField(label, help, on) { put(f, "value", it) }
        }
        val options = objects(f.optJSONArray("selectOptions"))
        if ((type == "select" || type == "multiSelect") && options.isNotEmpty()) {
            val labels = options.map { it.optString("name", str(it.opt("value"))) }
            val box = UiKit.column(act)
            if (v is JSONArray || type == "multiSelect") {
                // Multi-value field (categories...): keep it an array.
                val cur = (v as? JSONArray)?.let { a -> (0 until a.length()).map { str(a.opt(it)) } } ?: emptyList()
                val checked = BooleanArray(options.size) { str(options[it].opt("value")) in cur }
                val summary = { checked.indices.filter { checked[it] }.map { labels[it] }.let { on ->
                    when {
                        on.isEmpty() -> F.tr("None")
                        on.size > 3 -> F.tf("{0} selected", on.size)
                        else -> on.joinToString(", ")
                    }
                } }
                box.addView(fieldLabel(label))
                val value = valueBox(summary())
                value.setOnClickListener {
                    chooseMany(label, labels, checked) {
                        value.text = summary() + "  ▾"
                        val out = JSONArray()
                        options.forEachIndexed { i, o -> if (checked[i]) out.put(o.opt("value")) }
                        put(f, "value", out)
                    }
                }
                box.addView(value, LinearLayout.LayoutParams(-1, -2))
            } else {
                var idx = options.indexOfFirst { str(it.opt("value")) == str(v) }
                if (idx < 0) {
                    idx = 0
                    put(f, "value", options[0].opt("value"))
                }
                pickField(box, label, labels, intArrayOf(idx)) { put(f, "value", options[it].opt("value")) }
            }
            if (help.isNotEmpty()) box.addView(UiKit.caption(act, help).apply { setPadding(dp(2), dp(4), 0, 0) })
            return box
        }
        if (v is JSONArray || v is JSONObject) {
            skipped[0] = true
            return null
        }
        val numeric = type == "number" || v is Number
        val inputType = when {
            type == "password" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            numeric -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
            type == "url" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            else -> InputType.TYPE_CLASS_TEXT
        }
        val mono = type == "url" || type == "path" || type == "filePath"
        return textField(label, help, str(v), inputType, mono) { text ->
            if (numeric) {
                val t = text.trim()
                when {
                    t.isEmpty() -> put(f, "value", null)
                    t.toLongOrNull() != null -> put(f, "value", t.toLong())
                    t.toDoubleOrNull() != null -> put(f, "value", t.toDouble())
                }
            } else put(f, "value", text)
        }
    }

    private fun fieldLabel(label: String): TextView =
        UiKit.caption(act, F.tr(label)).apply { setPadding(dp(2), dp(12), 0, dp(6)) }

    private fun valueBox(text: String): TextView {
        val v = UiKit.text(act, "$text  ▾", 14f, AppTheme.text(), null)
        v.setPadding(dp(14), dp(11), dp(14), dp(11))
        v.background = UiKit.pressable(act, AppTheme.inner(), AppTheme.outline(), UiKit.R_INNER)
        v.isClickable = true
        v.maxLines = 2
        v.ellipsize = TextUtils.TruncateAt.END
        return v
    }

    private fun textField(label: String, help: String, value: String, inputType: Int, mono: Boolean, sink: (String) -> Unit): View {
        val box = UiKit.column(act)
        box.addView(fieldLabel(label))
        val e: EditText = UiKit.input(act, "")
        e.inputType = inputType
        e.isSingleLine = true
        e.setText(value)
        if (mono) e.typeface = Typeface.MONOSPACE
        else if (inputType and InputType.TYPE_TEXT_VARIATION_PASSWORD == 0) e.typeface = Typeface.DEFAULT
        e.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(cs: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(cs: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(ed: Editable?) = sink(ed?.toString() ?: "")
        })
        box.addView(e, LinearLayout.LayoutParams(-1, -2))
        if (help.isNotEmpty()) box.addView(UiKit.caption(act, help).apply { setPadding(dp(2), dp(4), 0, 0) })
        return box
    }

    private fun switchField(label: String, help: String, value: Boolean, sink: (Boolean) -> Unit): View {
        val holder = UiKit.column(act)
        val sw = switchRow(holder, label, help.ifEmpty { null }, value)
        sw.setOnCheckedChangeListener { _, checked -> sink(checked) }
        return holder
    }

    // ================================================================== search

    private fun renderSearch() {
        val shell = UiKit.column(act)
        val bar = UiKit.row(act)
        val q = UiKit.input(act, F.tr("Search every enabled indexer"))
        q.imeOptions = EditorInfo.IME_ACTION_SEARCH
        q.inputType = InputType.TYPE_CLASS_TEXT
        q.setText(searchQuery)
        q.setSelection(q.text.length)
        bar.addView(q, LinearLayout.LayoutParams(0, -2, 1f))
        val go = UiKit.primary(act, F.tr("Search"), null)
        bar.addView(go, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        shell.addView(bar, LinearLayout.LayoutParams(-1, -2))
        val run = {
            searchQuery = q.text.toString().trim()
            runSearch()
        }
        go.setOnClickListener { run() }
        q.setOnEditorActionListener { _, _, _ ->
            run()
            true
        }
        filterChips(shell, CAT_NAMES, { searchCat }) {
            searchCat = it
            searchQuery = q.text.toString().trim()
            if (searchQuery.isNotEmpty()) runSearch()
        }
        val box = UiKit.column(act)
        shell.addView(box, LinearLayout.LayoutParams(-1, -2))
        showState(shell)
        searchBox = box
        searchButton = go
        if (searchResults != null) fillSearchResults()
        else box.addView(UiKit.empty(act, F.tr("Search your indexers"),
            F.tr("Type a title and search every enabled indexer at once. Tap a result to send it to the download client.")))
    }

    private fun runSearch() {
        val q = searchQuery
        val box = searchBox ?: return
        if (q.isEmpty()) return
        val g = ++gen
        val go = searchButton
        box.removeAllViews()
        box.addView(UiKit.loading(act, F.tr("Searching your indexers… this can take a minute.")))
        setBusy(go, true)
        val cat = CAT_IDS[searchCat]
        async({ api -> api.search(q, "search", null, if (cat > 0) intArrayOf(cat) else null) }, { t ->
            setBusy(go, false)
            if (g != gen) return@async
            box.removeAllViews()
            box.addView(inlineError(t))
        }, slow = true) { arr ->
            setBusy(go, false)
            if (g != gen) return@async
            searchResults = arr
            fillSearchResults()
        }
    }

    private fun ageMinutes(r: JSONObject): Double =
        if (r.has("ageMinutes") && !r.isNull("ageMinutes")) r.optDouble("ageMinutes", 0.0) else r.optDouble("age", 0.0) * 1440.0

    private fun categoryName(r: JSONObject) = s(r.optJSONArray("categories")?.optJSONObject(0), "name")

    private fun fillSearchResults() {
        val box = searchBox ?: return
        box.removeAllViews()
        val all = objects(searchResults ?: return)
        if (all.isEmpty()) {
            box.addView(UiKit.empty(act, F.tr("No releases found"), F.tr("Try a shorter title or another category.")))
            return
        }
        val rel = when (searchSort) {
            1 -> all.sortedBy { ageMinutes(it) }
            2 -> all.sortedByDescending { it.optLong("size") }
            3 -> all.sortedBy { it.optLong("size") }
            else -> all.sortedWith(compareByDescending<JSONObject> { it.optInt("seeders") }.thenByDescending { it.optLong("size") })
        }
        val bar = UiKit.row(act)
        bar.setPadding(dp(2), dp(6), 0, dp(8))
        bar.addView(UiKit.caption(act, if (rel.size > 100) F.tf("{0} results · showing 100", rel.size) else F.tf("{0} results", rel.size)),
            LinearLayout.LayoutParams(0, -2, 1f))
        val sort = compact(UiKit.outline(act, "⇅  " + F.tr(SEARCH_SORTS[searchSort])) {
            choose("Sort by", SEARCH_SORTS, searchSort) {
                searchSort = it
                fillSearchResults()
            }
        })
        bar.addView(sort, LinearLayout.LayoutParams(-2, dp(32)))
        box.addView(bar, LinearLayout.LayoutParams(-1, -2))
        val card = listCard()
        rel.take(100).forEach { r ->
            if (card.childCount > 0) card.addView(separator())
            card.addView(releaseRow(r))
        }
        box.addView(card)
    }

    private fun releaseRow(r: JSONObject): View {
        val row = listRow()
        val tx = UiKit.column(act)
        tx.addView(UiKit.text(act, r.optString("title"), 13.5f, AppTheme.text(), UiKit.MEDIUM).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        tx.addView(rowMeta(F.joinDot(s(r, "indexer"), F.size(r.optLong("size")), F.ageMinutes(ageMinutes(r)), categoryName(r))))
        row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
        val badge = if (s(r, "protocol").equals("torrent", true)) {
            val se = r.optInt("seeders")
            UiKit.badge(act, F.tf("{0} seeders", se), if (se == 0) AppTheme.danger() else if (se < 5) AppTheme.warning() else AppTheme.success())
        } else UiKit.badge(act, protocolLabel(s(r, "protocol")), AppTheme.textMuted())
        row.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        row.setOnClickListener { if (!debounce()) showGrabSheet(r) }
        return row
    }

    private fun showGrabSheet(r: JSONObject) {
        val sheet = Sheet("Send to download client?")
        sheet.add(UiKit.text(act, r.optString("title"), 13.5f, AppTheme.text(), UiKit.MEDIUM).apply {
            setPadding(0, 0, 0, dp(6))
            setTextIsSelectable(true)
        })
        sheet.add(kv("Indexer", s(r, "indexer")))
        sheet.add(kv("Size", F.size(r.optLong("size"))))
        F.ageMinutes(ageMinutes(r)).takeIf { it.isNotEmpty() }?.let { sheet.add(kv("Age", it)) }
        if (s(r, "protocol").equals("torrent", true)) {
            sheet.add(kv("Seeders", r.optInt("seeders").toString()))
            sheet.add(kv("Peers", r.optInt("leechers").toString()))
        } else sheet.add(kv("Protocol", protocolLabel(s(r, "protocol"))))
        if (r.has("grabs") && !r.isNull("grabs")) sheet.add(kv("Grabs", r.optInt("grabs").toString()))
        categoryName(r).takeIf { it.isNotEmpty() }?.let { sheet.add(kv("Category", it)) }
        F.dateTime(s(r, "publishDate")).takeIf { it.isNotEmpty() }?.let { sheet.add(kv("Published", it)) }
        var grab: Button? = null
        grab = sheet.buttons("Send") {
            action(grab, "Sent to the download client", { sheet.dismiss() }, slow = true) { api -> api.grab(r) }
        }
        sheet.show()
    }

    // ================================================================== apps

    private fun loadApps() {
        val g = gen
        showLoading("Loading apps…")
        async({ api -> api.applications() }, { t -> if (g == gen) showFailure(t, "Could not load apps") }) { arr ->
            if (g != gen) return@async
            val shell = UiKit.column(act)
            val bar = UiKit.row(act)
            bar.setPadding(dp(2), 0, 0, dp(10))
            bar.addView(UiKit.caption(act, F.tf("{0} apps", arr.length())), LinearLayout.LayoutParams(0, -2, 1f))
            val sync = compact(UiKit.tonal(act, F.tr("Sync now"), null))
            sync.setOnClickListener { action(sync, "Indexer sync started") { api -> api.simpleCommand("ApplicationIndexerSync") } }
            bar.addView(sync, LinearLayout.LayoutParams(-2, dp(34)))
            shell.addView(bar, LinearLayout.LayoutParams(-1, -2))
            val apps = objects(arr)
            if (apps.isEmpty()) {
                shell.addView(UiKit.empty(act, F.tr("No apps connected"),
                    F.tr("Connect Radarr or Sonarr in Prowlarr's web interface (Settings, Apps) so they receive your indexers.")))
            } else {
                val card = listCard()
                apps.forEach { a ->
                    if (card.childCount > 0) card.addView(separator())
                    card.addView(appRow(a))
                }
                shell.addView(card)
            }
            showState(shell)
        }
    }

    private fun appRow(app: JSONObject): View {
        val box = UiKit.column(act)
        box.setPadding(dp(12), dp(12), dp(12), dp(12))
        val top = UiKit.row(act)
        val tx = UiKit.column(act)
        tx.addView(rowTitle(app.optString("name")))
        tx.addView(rowMeta(F.joinDot(app.optString("implementationName", app.optString("implementation")), syncLabel(s(app, "syncLevel")))))
        top.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
        val on = s(app, "syncLevel") != "disabled"
        top.addView(UiKit.badge(act, F.tr(if (on) "Syncing" else "Paused"), if (on) AppTheme.success() else AppTheme.textMuted()))
        box.addView(top)
        objects(app.optJSONArray("fields")).firstOrNull { it.optString("name") == "baseUrl" && str(it.opt("value")).isNotEmpty() }?.let {
            box.addView(UiKit.mono(act, str(it.opt("value"))).apply {
                setTextColor(AppTheme.textSecondary())
                setTextIsSelectable(false)
                setPadding(0, dp(4), 0, 0)
            })
        }
        val test = compact(UiKit.tonal(act, F.tr("Test"), null))
        test.setOnClickListener { action(test, "Test passed", slow = true) { api -> api.testApplication(app) } }
        val del = compact(UiKit.danger(act, F.tr("Delete"), null))
        del.setOnClickListener {
            confirm("Remove app?", F.tf("{0} stops receiving indexers from Prowlarr. Indexers already in it are not deleted by this.",
                app.optString("name")), "Remove", true) {
                action(del, "App removed", { refresh() }) { api -> api.deleteApplication(app.optInt("id")) }
            }
        }
        val actions = UiKit.row(act)
        actions.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        actions.setPadding(0, dp(8), 0, 0)
        actions.addView(test, LinearLayout.LayoutParams(-2, dp(34)))
        actions.addView(del, LinearLayout.LayoutParams(-2, dp(34)).apply { marginStart = dp(8) })
        box.addView(actions, LinearLayout.LayoutParams(-1, -2))
        return box
    }

    private fun syncLabel(level: String) = when (level) {
        "fullSync" -> F.tr("Full sync")
        "addOnly" -> F.tr("Add and remove only")
        "disabled" -> F.tr("Sync off")
        else -> level
    }

    // ================================================================== stats

    private fun failures(st: JSONObject) = st.optInt("numberOfFailedQueries") + st.optInt("numberOfFailedRssQueries") +
        st.optInt("numberOfFailedAuthQueries") + st.optInt("numberOfFailedGrabs")

    private fun queries(st: JSONObject) = st.optInt("numberOfQueries") + st.optInt("numberOfRssQueries")

    private fun loadStats() {
        val g = gen
        showLoading("Loading statistics…")
        async({ api ->
            val o = api.indexerStats()
            if (names.isEmpty()) try { remember(api.indexers()) } catch (ignored: Throwable) {}
            o
        }, { t -> if (g == gen) showFailure(t, "Could not load statistics") }) { o ->
            if (g == gen) renderStats(o)
        }
    }

    private fun renderStats(o: JSONObject) {
        val list = objects(o.optJSONArray("indexers")).sortedByDescending { queries(it) }
        if (list.isEmpty()) {
            showEmpty("No statistics yet", "Statistics appear after your indexers have been searched.")
            return
        }
        val shell = UiKit.column(act)
        val tq = list.sumOf { queries(it).toLong() }
        val tg = list.sumOf { it.optInt("numberOfGrabs").toLong() }
        val tfail = list.sumOf { failures(it).toLong() }
        val avgs = list.map { it.optInt("averageResponseTime") }.filter { it > 0 }
        val sum = card()
        sum.addView(overline("Totals"))
        sum.addView(tileRow(tile(tq.toString(), "Queries"), tile(tg.toString(), "Grabs")))
        sum.addView(tileRow(tile(tfail.toString(), "Failures"), tile(if (avgs.isNotEmpty()) "${avgs.sum() / avgs.size} ms" else "—", "Avg. response"))
            .apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8) })
        shell.addView(sum)
        shell.addView(overline("Per indexer").apply { setPadding(dp(4), dp(6), 0, dp(8)) })
        val card = listCard()
        list.forEach { st ->
            if (card.childCount > 0) card.addView(separator())
            val id = st.optInt("indexerId")
            val name = s(st, "indexerName").ifEmpty { names[id] ?: "#$id" }
            val row = UiKit.row(act)
            row.setPadding(dp(12), dp(12), dp(12), dp(12))
            val tx = UiKit.column(act)
            tx.addView(rowTitle(name))
            tx.addView(rowMeta(F.tf("{0} queries · {1} RSS · {2} grabs", st.optInt("numberOfQueries"),
                st.optInt("numberOfRssQueries"), st.optInt("numberOfGrabs"))))
            row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
            val fl = failures(st)
            val avg = st.optInt("averageResponseTime")
            row.addView(if (fl > 0) UiKit.badge(act, F.tf("{0} failed", fl), AppTheme.danger())
            else UiKit.badge(act, if (avg > 0) "$avg ms" else F.tr("OK"), AppTheme.textMuted()),
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            card.addView(row)
        }
        shell.addView(card)
        showState(shell)
    }

    private fun tileRow(a: View, b: View): LinearLayout {
        val row = UiKit.row(act)
        row.gravity = Gravity.TOP
        row.addView(a, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        row.layoutParams = LinearLayout.LayoutParams(-1, -2)
        return row
    }

    private fun tile(value: String, label: String): View {
        val t = UiKit.inset(act)
        t.addView(UiKit.display(act, value))
        t.addView(UiKit.caption(act, F.tr(label)).apply { setPadding(0, dp(2), 0, 0) })
        return t
    }

    // ================================================================== history

    private fun loadHistory() {
        val g = gen
        val pg = page
        showLoading("Loading history…")
        async({ api ->
            val o = api.history(pg, PAGE_SIZE)
            if (names.isEmpty()) try { remember(api.indexers()) } catch (ignored: Throwable) {}
            o
        }, { t -> if (g == gen) showFailure(t, "Could not load history") }) { o ->
            if (g != gen) return@async
            val recs = objects(o.optJSONArray("records"))
            val total = o.optInt("totalRecords", recs.size)
            if (recs.isEmpty()) {
                showEmpty("No history yet", "Searches, RSS checks and grabs appear here.")
                return@async
            }
            val shell = UiKit.column(act)
            shell.addView(overline(F.tf("{0} events", total)).apply { setPadding(dp(4), dp(4), 0, dp(8)) })
            val card = listCard()
            recs.forEach { r ->
                if (card.childCount > 0) card.addView(separator())
                card.addView(historyRow(r))
            }
            shell.addView(card)
            pager(shell, pg, total, PAGE_SIZE) { p ->
                page = maxOf(1, p)
                scroll.scrollTo(0, 0)
                refresh()
            }
            showState(shell)
        }
    }

    private fun historyRow(r: JSONObject): View {
        val row = UiKit.row(act)
        row.setPadding(dp(12), dp(12), dp(12), dp(12))
        val id = r.optInt("indexerId")
        val tx = UiKit.column(act)
        tx.addView(rowTitle(names[id] ?: if (id > 0) "#$id" else F.tr("All indexers")))
        val data = r.optJSONObject("data")
        val ev = s(r, "eventType")
        val ok = r.optBoolean("successful", true)
        var detail = dataStr(data, "query").ifEmpty { dataStr(data, "grabTitle") }.ifEmpty { dataStr(data, "title") }
        if (detail.isNotEmpty() && ev == "indexerQuery") detail = "“$detail”"
        val results = dataStr(data, "queryResults")
        tx.addView(rowMeta(F.joinDot(detail, if (results.isEmpty()) "" else F.tf("{0} results", results), dataStr(data, "source"),
            F.relTime(s(r, "date")))))
        row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
        var (label, color) = when (ev) {
            "releaseGrabbed" -> "Grabbed" to AppTheme.success()
            "indexerQuery" -> "Search" to AppTheme.accent()
            "indexerRss" -> "RSS" to AppTheme.textMuted()
            "indexerAuth" -> "Login" to AppTheme.textMuted()
            "indexerInfo" -> "Info" to AppTheme.textMuted()
            "" -> "Event" to AppTheme.textMuted()
            else -> F.capitalize(ev) to AppTheme.textMuted()
        }
        if (!ok) color = AppTheme.danger()
        row.addView(UiKit.badge(act, if (ok) F.tr(label) else F.tf("{0} failed", F.tr(label)), color),
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        return row
    }

    // ================================================================== system

    private fun loadSystem() {
        val g = gen
        showLoading("Loading system status…")
        async({ api ->
            val o = JSONObject().put("status", api.status())
            try { o.put("health", api.health()) } catch (ignored: Throwable) {}
            try { o.put("tasks", api.tasks()) } catch (ignored: Throwable) {}
            try { o.put("clients", api.downloadClients()) } catch (ignored: Throwable) {}
            try { o.put("tags", api.tags()) } catch (ignored: Throwable) {}
            o
        }, { t -> if (g == gen) showFailure(t, "Could not load system status") }) { o ->
            if (g == gen) renderSystem(o)
        }
    }

    private fun renderSystem(o: JSONObject) {
        val shell = UiKit.column(act)
        val st = o.optJSONObject("status")
        var c = card()
        c.addView(overline("Status"))
        if (st != null) {
            val v = s(st, "version")
            if (v.isNotEmpty() && v != version) {
                version = v
                updateHeader()
            }
            c.addView(kv("Version", v))
            c.addView(kv("System", "${s(st, "osName")} ${s(st, "osVersion")}".trim()))
            val rt = "${s(st, "runtimeName")} ${s(st, "runtimeVersion")}".trim()
            if (rt.isNotEmpty()) c.addView(kv("Runtime", rt))
            F.dateTime(s(st, "startTime")).takeIf { it.isNotEmpty() }?.let { c.addView(kv("Started", it)) }
            if (s(st, "appData").isNotEmpty()) c.addView(kvMono("App data", s(st, "appData")))
        }
        shell.addView(c)
        shell.addView(healthCard(objects(o.optJSONArray("health"))))

        c = card()
        c.addView(overline("Download clients"))
        val clients = objects(o.optJSONArray("clients"))
        if (clients.isEmpty()) c.addView(UiKit.body(act, F.tr("None configured. Releases you grab here need a download client in Prowlarr.")))
        clients.forEach { cl ->
            val on = cl.optBoolean("enable", true)
            val row = UiKit.row(act)
            row.setPadding(0, dp(6), 0, dp(6))
            val tx = UiKit.column(act)
            tx.addView(rowTitle(cl.optString("name")))
            tx.addView(rowMeta(F.joinDot(cl.optString("implementationName", cl.optString("implementation")), protocolLabel(s(cl, "protocol")))))
            row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(UiKit.badge(act, F.tr(if (on) "Enabled" else "Disabled"), if (on) AppTheme.success() else AppTheme.textMuted()))
            c.addView(row)
        }
        shell.addView(c)

        val tags = objects(o.optJSONArray("tags"))
        if (tags.isNotEmpty()) {
            c = card()
            c.addView(overline("Tags"))
            c.addView(UiKit.body(act, tags.joinToString(" · ") { it.optString("label") }))
            shell.addView(c)
        }

        val tasks = objects(o.optJSONArray("tasks"))
        if (tasks.isNotEmpty()) {
            c = card()
            c.addView(overline("Scheduled tasks"))
            tasks.forEach { tk ->
                val row = UiKit.column(act)
                row.setPadding(0, dp(6), 0, dp(6))
                row.addView(rowTitle(tk.optString("name", s(tk, "taskName"))))
                val last = F.relTime(s(tk, "lastExecution"))
                val next = F.dateTime(s(tk, "nextExecution"))
                row.addView(rowMeta(F.joinDot(if (last.isEmpty()) "" else F.tf("Last run {0}", last),
                    if (next.isEmpty()) "" else F.tf("Next {0}", next))))
                c.addView(row)
            }
            shell.addView(c)
        }

        c = card()
        c.addView(overline("Commands"))
        listOf(
            Triple("Sync apps", "ApplicationIndexerSync", "Indexer sync started"),
            Triple("Check health", "CheckHealth", "Health check started"),
            Triple("Backup", "Backup", "Backup started"),
            Triple("Housekeeping", "Housekeeping", "Housekeeping started"),
        ).chunked(2).forEach { pair ->
            c.addView(UiKit.buttonRow(act, *pair.map { (label, cmd, msg) ->
                val b = UiKit.outline(act, F.tr(label), null)
                b.setOnClickListener { action(b, msg) { api -> api.simpleCommand(cmd) } }
                b
            }.toTypedArray()))
        }
        shell.addView(c)
        shell.addView(UiKit.caption(act, F.tr("Advanced settings are in Prowlarr's own web interface.")).apply { setPadding(dp(4), 0, dp(4), 0) })
        showState(shell)
    }
}
