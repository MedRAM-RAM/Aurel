package com.medram.aurelserver

import android.app.Activity
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.medram.aurelserver.services.ProwlarrApi
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.SearchField
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.page.Act
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.page.IconAct
import com.medram.aurelserver.ui.page.MultiChoiceView
import com.medram.aurelserver.ui.page.PageScreen
import com.medram.aurelserver.ui.page.Tag
import com.medram.aurelserver.ui.page.Toolbar
import com.medram.aurelserver.ui.shell.HeaderAction
import com.termux.R
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Prowlarr" tab: indexers (health, test, edit, enable / disable, delete, add from the catalogue, test all), search
 * across every indexer (categories, sort) with grab, synced apps, statistics, history and system status.
 */
class ProwlarrTabView(activity: Activity) : PageScreen<ProwlarrApi>(
    activity, arrayOf("Indexers", "Search", "Apps", "Stats", "History", "System"), primaryCount = 2,
) {

    private companion object {
        const val S_INDEXERS = 0
        const val S_SEARCH = 1
        const val S_APPS = 2
        const val S_STATS = 3
        const val S_HISTORY = 4
        const val S_SYSTEM = 5
        val IX_FILTERS = listOf("All", "Working", "Failing", "Disabled")
        val CAT_NAMES = listOf("All", "Movies", "TV", "Audio", "Books", "Other")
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

        fun num(v: Any): String = ltr(v.toString())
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
    private var ixFilter = 0

    private var searchCat = 0
    private var searchSort = 0
    private var searchQuery = ""
    private var searchResults: JSONArray? = null
    private var searchError: String? = null
    private var searching = false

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
        if (ProwlarrApi.isOffline(t)) F.tf("{0} is off", ServiceLooks.fullName("prowlarr")) else F.firstLine(t)

    override fun onLeaveSection() {
        page = 1
    }

    override fun onBack(): Boolean {
        if (section == S_HISTORY && page > 1) {
            page--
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

    private fun loadVersionOnce() {
        if (version != null || versionLoading) return
        versionLoading = true
        async({ api -> api.status() }, { versionLoading = false }) { st ->
            versionLoading = false
            s(st, "version").takeIf { it.isNotEmpty() }?.let {
                version = it
                if (section == S_INDEXERS && indexers != null) renderIndexers()
            }
        }
    }

    private fun showFailure(t: Throwable, what: String) {
        show(listOf(if (ProwlarrApi.isOffline(t)) offlineBlock("prowlarr", { ProwlarrApi.isPortOpen() })
        else errorBlock(what, errorText(t))))
    }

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
            indexers = o.optJSONArray("indexers")
            statuses = o.optJSONArray("status")
            remember(indexers)
            renderIndexers()
        }
    }

    /** indexerId -> epoch ms until which Prowlarr keeps the indexer disabled (only future entries). */
    private fun failingUntil(): Map<Int, Long> {
        val now = System.currentTimeMillis()
        return objects(statuses).mapNotNull { st ->
            val till = F.parseIso(s(st, "disabledTill"))
            if (till > now) st.optInt("indexerId") to till else null
        }.toMap()
    }

    private fun renderIndexers() {
        if (section != S_INDEXERS) return
        val all = objects(indexers ?: return)
        val failing = failingUntil()
        val f = query.trim().lowercase(Locale.ROOT)
        val off = all.count { !it.optBoolean("enable") }
        val summary = if (all.isEmpty()) null else Block.Summary(R.drawable.ic_service_prowlarr,
            num(all.size - failing.size - off) + " / " + num(all.size),
            if (failing.isNotEmpty()) F.tf("{0} failing", num(failing.size)) else null,
            F.joinDot(F.tf("{0} indexers", all.size), if (off > 0) F.tf("{0} disabled", off) else "", version?.let { "v$it" }))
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
        }.sortedWith(compareBy<JSONObject> { if (failing.containsKey(it.optInt("id"))) 0 else 1 }
            .thenBy { it.optString("name").lowercase(Locale.ROOT) })

        val toolbar = Toolbar("Search your indexers", query, { query = it; renderIndexers() },
            filters = IX_FILTERS, filter = ixFilter, onFilter = { ixFilter = it; renderIndexers() })

        val blocks = ArrayList<Block>()
        when {
            all.isEmpty() -> blocks.add(Block.Empty("No indexers yet", "Tap Add indexer to pick one from Prowlarr's catalogue.",
                R.drawable.ic_service_prowlarr, Act("Add indexer", PillStyle.PRIMARY, R.drawable.ic_add) { showAddIndexer() }))
            list.isEmpty() -> blocks.add(Block.Empty("No matches", "Try another search.", R.drawable.ic_search))
            else -> {
                blocks.add(Block.Label(if (list.size == all.size) F.tf("{0} indexers", all.size) else F.tf("{0} of {1} indexers", list.size, all.size),
                    action = Act("Test all", PillStyle.OUTLINE, key = "px-testall") { testAllIndexers() }))
                list.forEach { blocks.add(indexerItem(it, failing[it.optInt("id")] ?: 0L)) }
            }
        }
        show(blocks, summary, toolbar, key = "ix-$ixFilter")
    }

    private fun fmtUntil(ms: Long): String {
        val pattern = if (ms - System.currentTimeMillis() < 20 * 3600000L) "HH:mm" else "d MMM, HH:mm"
        return SimpleDateFormat(pattern, Locale.US).format(Date(ms))
    }

    private fun indexerItem(ix: JSONObject, failingTill: Long): Block.Item {
        val enabled = ix.optBoolean("enable")
        val tag = when {
            failingTill > 0 -> Tag("Failing", AppTheme.danger())
            enabled -> Tag("Enabled", AppTheme.success())
            else -> Tag("Disabled", AppTheme.textMuted())
        }
        return Block.Item(ix.optString("name"),
            meta = F.joinDot(protocolLabel(s(ix, "protocol")), privacyLabel(s(ix, "privacy")), F.tf("Priority {0}", num(ix.optInt("priority", 25)))),
            tag = tag,
            note = if (failingTill > 0) F.tf("Paused after errors until {0}", ltr(fmtUntil(failingTill))) else null,
            noteColor = AppTheme.danger(),
            onClick = { if (!debounce()) showIndexerSheet(ix, failingTill) }, key = "ix${ix.optInt("id")}")
    }

    private fun showIndexerSheet(ix: JSONObject, failingTill: Long) {
        val enabled = ix.optBoolean("enable")
        val id = ix.optInt("id")
        val sheet = Sheet(ix.optString("name"),
            F.joinDot(s(ix, "implementationName"), if (s(ix, "definitionName") == s(ix, "name")) "" else s(ix, "definitionName")))
        val rows = ArrayList<Block>()
        rows.add(Block.KV("Status", if (failingTill > 0) F.tf("Failing until {0}", ltr(fmtUntil(failingTill))) else F.tr(if (enabled) "Enabled" else "Disabled")))
        rows.add(Block.KV("Protocol", protocolLabel(s(ix, "protocol"))))
        rows.add(Block.KV("Privacy", privacyLabel(s(ix, "privacy"))))
        rows.add(Block.KV("Priority", num(ix.optInt("priority", 25))))
        if (s(ix, "language").isNotEmpty()) rows.add(Block.KV("Language", s(ix, "language")))
        F.dateTime(s(ix, "added")).takeIf { it.isNotEmpty() }?.let { rows.add(Block.KV("Added", ltr(it))) }
        val url = indexerUrl(ix)
        if (url.isNotEmpty()) rows.add(Block.KV("URL", url, mono = true))
        val desc = stripHtml(s(ix, "description"))
        if (desc.isNotEmpty()) rows.add(Block.Body(desc, small = true))
        rows.add(Block.Buttons(listOf(
            Act("Test", PillStyle.PRIMARY, key = "px-test-$id") { action("px-test-$id", "Test passed", slow = true) { api -> api.testIndexer(ix) } },
            Act("Edit", PillStyle.OUTLINE) {
                sheet.dismiss()
                openIndexerForm(ix, false)
            },
        )))
        rows.add(Block.Buttons(listOf(
            Act(if (enabled) "Disable" else "Enable", PillStyle.OUTLINE, key = "px-toggle-$id") {
                val upd = JSONObject(ix.toString())
                put(upd, "enable", !enabled)
                // forceSave: switching an indexer on or off must not depend on it passing a test.
                action("px-toggle-$id", if (enabled) "Indexer disabled" else "Indexer enabled", {
                    sheet.dismiss()
                    indexers = null
                    refresh()
                }) { api -> api.updateIndexer(upd, true) }
            },
            Act("Delete", PillStyle.DANGER, key = "px-del-$id") {
                confirm("Delete indexer?", F.tf("{0} is removed from Prowlarr and from every synced app.", ix.optString("name")),
                    "Delete", true) {
                    action("px-del-$id", "Indexer deleted", {
                        sheet.dismiss()
                        indexers = null
                        refresh()
                    }) { api -> api.deleteIndexer(id) }
                }
            },
        )))
        sheet.blocks = rows
        sheet.show()
    }

    private fun indexerUrl(ix: JSONObject): String {
        objects(ix.optJSONArray("fields")).firstOrNull { it.optString("name") == "baseUrl" && str(it.opt("value")).isNotEmpty() }
            ?.let { return str(it.opt("value")) }
        val urls = ix.optJSONArray("indexerUrls")
        return if (urls != null && urls.length() > 0) urls.optString(0, "") else ""
    }

    private fun testAllIndexers() {
        if (isBusy("px-testall")) return
        setBusy("px-testall", true)
        async({ api -> api.testAllIndexers() }, { t ->
            setBusy("px-testall", false)
            toast(errorText(t))
        }, slow = true) { res ->
            setBusy("px-testall", false)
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
        if (debounce()) return
        val sheet = Sheet("Add indexer", F.tr("Pick a definition from Prowlarr's catalogue"))
        val term = mutableStateOf("")
        var error: String? = null
        var pending: Runnable? = null
        lateinit var fill: () -> Unit
        val field = Block.Custom {
            SearchField(term.value, { v ->
                term.value = v
                pending?.let { main.removeCallbacks(it) }
                pending = Runnable { fill() }.also { main.postDelayed(it, 200) }
            }, F.tr("Search definitions"))
        }
        fill = fill@{
            val all = schema
            if (all == null) {
                sheet.blocks = listOf(field, if (error != null) Block.Failure("Prowlarr reported an error", error, emptyList())
                else Block.Loading("Loading the indexer catalogue…"))
                return@fill
            }
            val f = term.value.trim().lowercase(Locale.ROOT)
            val list = objects(all).filter { sc ->
                f.isEmpty() || "${sc.optString("name", "")} ${s(sc, "implementationName")} ${s(sc, "language")}"
                    .lowercase(Locale.ROOT).contains(f)
            }.sortedBy { it.optString("name").lowercase(Locale.ROOT) }
            val out = arrayListOf<Block>(field)
            if (list.isEmpty()) out.add(Block.Empty("No matches", "Try another name.", R.drawable.ic_search))
            else {
                out.add(Block.Label(if (list.size > 80) F.tf("{0} definitions · showing 80", list.size) else F.tf("{0} definitions", list.size)))
                list.take(80).forEach { sc ->
                    out.add(Block.Item(sc.optString("name", s(sc, "implementationName")),
                        meta = F.joinDot(protocolLabel(s(sc, "protocol")), privacyLabel(s(sc, "privacy")), s(sc, "language")),
                        note = stripHtml(s(sc, "description")).takeIf { it.isNotEmpty() }?.let { if (it.length > 140) it.take(140) + "…" else it },
                        onClick = {
                            if (!debounce()) {
                                sheet.dismiss()
                                openIndexerForm(sc, true)
                            }
                        }))
                }
            }
            sheet.blocks = out
        }
        sheet.buttons = listOf(Act("Close", PillStyle.OUTLINE) { sheet.dismiss() })
        fill()
        sheet.show()
        if (schema != null || schemaLoading) return
        schemaLoading = true
        async({ api -> api.indexerSchema() }, { t ->
            schemaLoading = false
            error = errorText(t)
            if (sheet.isShowing) fill()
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

    /** One editor in the form: what it shows and how it writes its value back into the indexer JSON. */
    private class FormField(val blocks: List<Block>, val commit: () -> Unit) {
        constructor(block: Block, commit: () -> Unit) : this(listOf(block), commit)
    }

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

        val name = mutableStateOf(ix.optString("name"))
        val enable = mutableStateOf(ix.optBoolean("enable", true))
        val priority = mutableStateOf(ix.optInt("priority", 25).toString())
        val profs = objects(profiles)
        val profile = mutableIntStateOf(maxOf(0, profs.indexOfFirst { it.optInt("id") == ix.optInt("appProfileId", -1) }))
        val base = ArrayList<FormField>()
        base.add(FormField(Block.Field("Name", name)) { put(ix, "name", name.value.trim()) })
        base.add(FormField(Block.Toggle("Enable", null, enable)) { put(ix, "enable", enable.value) })
        base.add(FormField(Block.Field("Priority", priority, "25", number = true)) {
            priority.value.trim().toIntOrNull()?.let { put(ix, "priority", it) }
        })
        base.add(FormField(Block.Body("1 is used first, 50 last. Default 25.", small = true, translate = true)) {})
        if (profs.isNotEmpty()) {
            base.add(FormField(Block.Choice("Sync profile", profs.map { it.optString("name") }, profile)) {
                put(ix, "appProfileId", profs[profile.intValue].optInt("id"))
            })
        }
        val all = ArrayList<FormField>()
        val adv = ArrayList<FormField>()
        var skipped = false
        for (f in objects(fields)) {
            val r = fieldEditor(f) ?: continue
            if (r === SKIPPED) {
                skipped = true
                continue
            }
            if (f.optBoolean("advanced")) adv.add(r) else all.add(r)
        }
        var showAdv = false
        var force = false
        var error: String? = null

        lateinit var render: () -> Unit
        val commitAll = { (base + all + adv).forEach { it.commit() } }
        val test = {
            commitAll()
            error = null
            render()
            action("px-form-test", "Test passed", slow = true) { api -> api.testIndexer(ix) }
        }
        val save = save@{
            commitAll()
            val prio = ix.optInt("priority", 25)
            error = when {
                prio < 1 || prio > 50 -> F.tr("Priority must be between 1 and 50.")
                ix.optString("name", "").isBlank() -> F.tr("Enter a name.")
                else -> null
            }
            if (error != null) {
                render()
                return@save
            }
            if (isBusy("px-form-save")) return@save
            val forceSave = force
            setBusy("px-form-save", true)
            async({ api -> if (isNew) api.addIndexer(ix, forceSave) else api.updateIndexer(ix, forceSave) }, { t ->
                setBusy("px-form-save", false)
                if (ProwlarrApi.isValidationError(t) && !forceSave) {
                    force = true
                    error = errorText(t) + "\n" + F.tr("Fix the settings, or tap Save anyway to keep them without a passing test.")
                } else error = errorText(t)
                render()
            }, slow = true) {
                setBusy("px-form-save", false)
                sheet.dismiss()
                toast(if (isNew) "Indexer added" else "Indexer saved")
                indexers = null
                go(S_INDEXERS)
            }
        }
        render = {
            val out = ArrayList<Block>()
            error?.let { out.add(Block.Body(it, color = AppTheme.danger())) }
            base.forEach { out.addAll(it.blocks) }
            all.forEach { out.addAll(it.blocks) }
            if (showAdv) adv.forEach { out.addAll(it.blocks) }
            if (skipped) out.add(Block.Body("Some settings of this indexer can only be changed in Prowlarr's web interface.", small = true, translate = true))
            if (adv.isNotEmpty()) out.add(Block.Buttons(listOf(Act(if (showAdv) "Hide advanced settings" else "Show advanced settings", PillStyle.OUTLINE) {
                showAdv = !showAdv
                render()
            })))
            sheet.blocks = out
            sheet.buttons = listOf(
                Act("Cancel", PillStyle.OUTLINE) { sheet.dismiss() },
                Act("Test", PillStyle.OUTLINE, key = "px-form-test") { test() },
                Act(if (force) "Save anyway" else "Save", PillStyle.PRIMARY, key = "px-form-save") { save() },
            )
        }
        render()
        sheet.show()
    }

    private val SKIPPED = FormField(Block.Loading("")) {}

    /** Editor for one schema field; null when hidden, [SKIPPED] for types that cannot be edited here. */
    private fun fieldEditor(f: JSONObject): FormField? {
        val hidden = f.optString("hidden", "visible")
        val v = f.opt("value")
        if (hidden.equals("hidden", true)) return null
        if (hidden.equals("hiddenIfNotSet", true) && str(v).isEmpty()) return null
        val type = f.optString("type", "textbox")
        val label = str(f.opt("label")).ifEmpty { f.optString("name") }
        val help = stripHtml(str(f.opt("helpText")))
        if (type == "info") {
            val text = stripHtml(str(v)).ifEmpty { help }
            return if (text.isEmpty()) null else FormField(Block.Body(text, small = true)) {}
        }
        if (type in setOf("captcha", "oAuth", "cardigannCaptcha", "tag", "tagSelect", "keyValueList")) return SKIPPED
        if (type == "checkbox") {
            val st = mutableStateOf(if (v is Boolean) v else str(v).equals("true", true))
            return FormField(Block.Toggle(label, help.ifEmpty { null }, st)) { put(f, "value", st.value) }
        }
        val options = objects(f.optJSONArray("selectOptions"))
        if ((type == "select" || type == "multiSelect") && options.isNotEmpty()) {
            val labels = options.map { it.optString("name", str(it.opt("value"))) }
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
                val shown = mutableStateOf(summary())
                val block = Block.Custom {
                    MultiChoiceView(label, shown.value) { chooseMany(label, labels, checked) { shown.value = summary() } }
                }
                val blocks = if (help.isNotEmpty()) listOf(block, Block.Body(help, small = true)) else listOf(block)
                return FormField(blocks) {
                    val out = JSONArray()
                    options.forEachIndexed { i, o -> if (checked[i]) out.put(o.opt("value")) }
                    put(f, "value", out)
                }
            }
            val idx = mutableIntStateOf(maxOf(0, options.indexOfFirst { str(it.opt("value")) == str(v) }))
            return FormField(Block.Choice(label, labels, idx)) { put(f, "value", options[idx.intValue].opt("value")) }
        }
        if (v is JSONArray || v is JSONObject) return SKIPPED
        val numeric = type == "number" || v is Number
        val st: MutableState<String> = mutableStateOf(str(v))
        val mono = type == "url" || type == "path" || type == "filePath"
        val block = Block.Field(label, st, help.takeIf { it.length < 60 } ?: "", mono = mono, number = numeric, password = type == "password")
        val commit = {
            val text = st.value
            if (numeric) {
                val t = text.trim()
                when {
                    t.isEmpty() -> put(f, "value", null)
                    t.toLongOrNull() != null -> put(f, "value", t.toLong())
                    t.toDoubleOrNull() != null -> put(f, "value", t.toDouble())
                }
            } else put(f, "value", text)
        }
        return if (help.length >= 60) FormField(listOf(block, Block.Body(help, small = true)), commit) else FormField(block, commit)
    }

    // ================================================================== search

    private fun renderSearch() {
        if (section != S_SEARCH) return
        val toolbar = Toolbar("Search every enabled indexer", searchQuery, { searchQuery = it; renderSearch() },
            icons = listOf(IconAct(R.drawable.ic_search, "Search") { runSearch() },
                IconAct(R.drawable.ic_sort, "Sort by") {
                    choose("Sort by", SEARCH_SORTS, searchSort) {
                        searchSort = it
                        renderSearch()
                    }
                }),
            filters = CAT_NAMES, filter = searchCat, collapsible = false,
            onFilter = {
                searchCat = it
                if (searchQuery.isNotBlank()) runSearch() else renderSearch()
            },
            onSubmit = { runSearch() })
        val blocks = ArrayList<Block>()
        val all = objects(searchResults)
        when {
            searching -> blocks.add(Block.Loading("Searching your indexers… this can take a minute."))
            searchError != null -> blocks.add(Block.Failure("Prowlarr reported an error", searchError,
                listOf(Act("Retry", PillStyle.OUTLINE) { runSearch() })))
            searchResults == null -> blocks.add(Block.Empty("Search your indexers",
                "Type a title and search every enabled indexer at once. Tap a result to send it to the download client.", R.drawable.ic_search))
            all.isEmpty() -> blocks.add(Block.Empty("No releases found", "Try a shorter title or another category.", R.drawable.ic_search))
            else -> {
                val rel = when (searchSort) {
                    1 -> all.sortedBy { ageMinutes(it) }
                    2 -> all.sortedByDescending { it.optLong("size") }
                    3 -> all.sortedBy { it.optLong("size") }
                    else -> all.sortedWith(compareByDescending<JSONObject> { it.optInt("seeders") }.thenByDescending { it.optLong("size") })
                }
                blocks.add(Block.Label((if (rel.size > 100) F.tf("{0} results · showing 100", rel.size) else F.tf("{0} results", rel.size)) +
                    " · " + F.tr(SEARCH_SORTS[searchSort])))
                rel.take(100).forEachIndexed { i, r -> blocks.add(releaseItem(r, i)) }
            }
        }
        show(blocks, toolbar = toolbar, key = "search-${searchResults?.hashCode() ?: 0}-$searchSort")
    }

    private fun runSearch() {
        val q = searchQuery.trim()
        if (q.isEmpty() || searching) return
        val g = ++gen
        searching = true
        searchError = null
        renderSearch()
        val cat = CAT_IDS[searchCat]
        async({ api -> api.search(q, "search", null, if (cat > 0) intArrayOf(cat) else null) }, { t ->
            searching = false
            if (g != gen) return@async
            searchError = errorText(t)
            renderSearch()
        }, slow = true) { arr ->
            searching = false
            if (g != gen) return@async
            searchResults = arr
            renderSearch()
        }
    }

    private fun ageMinutes(r: JSONObject): Double =
        if (r.has("ageMinutes") && !r.isNull("ageMinutes")) r.optDouble("ageMinutes", 0.0) else r.optDouble("age", 0.0) * 1440.0

    private fun categoryName(r: JSONObject) = s(r.optJSONArray("categories")?.optJSONObject(0), "name")

    private fun releaseItem(r: JSONObject, i: Int): Block.Item {
        val tag = if (s(r, "protocol").equals("torrent", true)) {
            val se = r.optInt("seeders")
            Tag(F.tf("{0} seeders", num(se)), if (se == 0) AppTheme.danger() else if (se < 5) AppTheme.warning() else AppTheme.success())
        } else Tag(protocolLabel(s(r, "protocol")), AppTheme.textMuted())
        return Block.Item(r.optString("title"),
            meta = F.joinDot(s(r, "indexer"), ltr(F.size(r.optLong("size"))), F.ageMinutes(ageMinutes(r)), categoryName(r)),
            tag = tag, titleLines = 3, onClick = { if (!debounce()) showGrabSheet(r) }, key = "rel$i")
    }

    private fun showGrabSheet(r: JSONObject) {
        val sheet = Sheet("Send to download client?")
        val rows = ArrayList<Block>()
        rows.add(Block.Body(r.optString("title")))
        rows.add(Block.KV("Indexer", s(r, "indexer")))
        rows.add(Block.KV("Size", ltr(F.size(r.optLong("size")))))
        F.ageMinutes(ageMinutes(r)).takeIf { it.isNotEmpty() }?.let { rows.add(Block.KV("Age", it)) }
        if (s(r, "protocol").equals("torrent", true)) {
            rows.add(Block.KV("Seeders", num(r.optInt("seeders"))))
            rows.add(Block.KV("Peers", num(r.optInt("leechers"))))
        } else rows.add(Block.KV("Protocol", protocolLabel(s(r, "protocol"))))
        if (r.has("grabs") && !r.isNull("grabs")) rows.add(Block.KV("Grabs", num(r.optInt("grabs"))))
        categoryName(r).takeIf { it.isNotEmpty() }?.let { rows.add(Block.KV("Category", it)) }
        F.dateTime(s(r, "publishDate")).takeIf { it.isNotEmpty() }?.let { rows.add(Block.KV("Published", ltr(it))) }
        sheet.blocks = rows
        sheet.confirmButtons("Send", key = "px-grab") {
            // Prowlarr has no download client of its own here: the release goes straight to ours, in the Radarr or
            // Sonarr folder its category points to, where Media > Import finds it.
            val app = act.applicationContext
            action("px-grab", "Sent to the download client. When it is done, import it from Media > Import.", { sheet.dismiss() }, slow = true) { _ ->
                com.medram.aurelserver.services.ManualGrab.toClient(app, r, com.medram.aurelserver.services.ManualGrab.serviceForCategories(r))
            }
        }
        sheet.show()
    }

    // ================================================================== apps

    private fun loadApps() {
        val g = gen
        showLoading("Loading apps…")
        async({ api -> api.applications() }, { t -> if (g == gen) showFailure(t, "Could not load apps") }) { arr ->
            if (g != gen) return@async
            val apps = objects(arr)
            val blocks = ArrayList<Block>()
            blocks.add(Block.Label(F.tf("{0} apps", arr.length()), action = Act("Sync now", PillStyle.TONAL, key = "px-sync") {
                action("px-sync", "Indexer sync started") { api -> api.simpleCommand("ApplicationIndexerSync") }
            }))
            if (apps.isEmpty()) blocks.add(Block.Empty("No apps connected",
                "Connect Radarr or Sonarr in Prowlarr's web interface (Settings, Apps) so they receive your indexers.", R.drawable.ic_sync))
            apps.forEach { blocks.add(appItem(it)) }
            show(blocks)
        }
    }

    private fun appItem(app: JSONObject): Block.Item {
        val id = app.optInt("id")
        val on = s(app, "syncLevel") != "disabled"
        val url = objects(app.optJSONArray("fields")).firstOrNull { it.optString("name") == "baseUrl" && str(it.opt("value")).isNotEmpty() }
            ?.let { str(it.opt("value")) }
        val impl = app.optString("implementation", "").lowercase(Locale.ROOT)
        return Block.Item(app.optString("name"),
            meta = F.joinDot(app.optString("implementationName", app.optString("implementation")), syncLabel(s(app, "syncLevel"))),
            tag = Tag(if (on) "Syncing" else "Paused", if (on) AppTheme.success() else AppTheme.textMuted()),
            icon = when {
                impl.contains("radarr") -> R.drawable.ic_service_radarr
                impl.contains("sonarr") -> R.drawable.ic_service_sonarr
                else -> R.drawable.ic_sync
            },
            note = url,
            acts = listOf(
                Act("Test", PillStyle.TONAL, key = "px-app-test-$id") {
                    action("px-app-test-$id", "Test passed", slow = true) { api -> api.testApplication(app) }
                },
                Act("Delete", PillStyle.DANGER, key = "px-app-del-$id") {
                    confirm("Remove app?", F.tf("{0} stops receiving indexers from Prowlarr. Indexers already in it are not deleted by this.",
                        app.optString("name")), "Remove", true) {
                        action("px-app-del-$id", "App removed", { refresh() }) { api -> api.deleteApplication(id) }
                    }
                },
            ), key = "app$id")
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
            showEmpty("No statistics yet", "Statistics appear after your indexers have been searched.", R.drawable.ic_chart)
            return
        }
        val tq = list.sumOf { queries(it).toLong() }
        val tg = list.sumOf { it.optInt("numberOfGrabs").toLong() }
        val tfail = list.sumOf { failures(it).toLong() }
        val avgs = list.map { it.optInt("averageResponseTime") }.filter { it > 0 }
        val summary = Block.Summary(R.drawable.ic_chart, num(tq), F.tf("{0} grabs", num(tg)),
            F.joinDot(F.tf("{0} queries", tq), F.tf("{0} failed", tfail),
                if (avgs.isNotEmpty()) F.tf("Avg. response {0}", ltr("${avgs.sum() / avgs.size} ms")) else ""))
        val blocks = ArrayList<Block>()
        blocks.add(Block.Label("Per indexer"))
        list.forEach { st ->
            val id = st.optInt("indexerId")
            val fl = failures(st)
            val avg = st.optInt("averageResponseTime")
            blocks.add(Block.Item(s(st, "indexerName").ifEmpty { names[id] ?: "#$id" },
                meta = F.tf("{0} queries · {1} RSS · {2} grabs", num(st.optInt("numberOfQueries")),
                    num(st.optInt("numberOfRssQueries")), num(st.optInt("numberOfGrabs"))),
                tag = if (fl > 0) Tag(F.tf("{0} failed", num(fl)), AppTheme.danger())
                else Tag(if (avg > 0) ltr("$avg ms") else "OK", AppTheme.textMuted()),
                key = "st$id"))
        }
        show(blocks, summary)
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
                showEmpty("No history yet", "Searches, RSS checks and grabs appear here.", R.drawable.ic_history)
                return@async
            }
            val blocks = ArrayList<Block>()
            blocks.add(Block.Label(F.tf("{0} events", total)))
            recs.forEachIndexed { i, r -> blocks.add(historyItem(r, i)) }
            blocks.add(Block.Pager(pg, total, PAGE_SIZE) { p ->
                page = maxOf(1, p)
                refresh()
            })
            show(blocks, key = "h$pg")
        }
    }

    private fun historyItem(r: JSONObject, i: Int): Block.Item {
        val id = r.optInt("indexerId")
        val data = r.optJSONObject("data")
        val ev = s(r, "eventType")
        val ok = r.optBoolean("successful", true)
        var detail = dataStr(data, "query").ifEmpty { dataStr(data, "grabTitle") }.ifEmpty { dataStr(data, "title") }
        if (detail.isNotEmpty() && ev == "indexerQuery") detail = "“$detail”"
        val results = dataStr(data, "queryResults")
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
        return Block.Item(names[id] ?: if (id > 0) "#$id" else F.tr("All indexers"),
            subtitle = detail.ifEmpty { null },
            meta = F.joinDot(if (results.isEmpty()) "" else F.tf("{0} results", num(results)), dataStr(data, "source"), F.relTime(s(r, "date"))),
            tag = Tag(if (ok) F.tr(label) else F.tf("{0} failed", F.tr(label)), color), key = "h$i")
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
        val blocks = ArrayList<Block>()
        val st = o.optJSONObject("status")
        if (st != null) {
            val v = s(st, "version")
            if (v.isNotEmpty()) version = v
            val rows = arrayListOf<Block>(Block.KV("Version", ltr(v)), Block.KV("System", "${s(st, "osName")} ${s(st, "osVersion")}".trim()))
            val rt = "${s(st, "runtimeName")} ${s(st, "runtimeVersion")}".trim()
            if (rt.isNotEmpty()) rows.add(Block.KV("Runtime", rt))
            F.dateTime(s(st, "startTime")).takeIf { it.isNotEmpty() }?.let { rows.add(Block.KV("Started", ltr(it))) }
            if (s(st, "appData").isNotEmpty()) rows.add(Block.KV("App data", s(st, "appData"), mono = true))
            blocks.add(Block.Panel("Status", rows))
        }
        blocks.add(healthPanel(objects(o.optJSONArray("health"))))

        val clients = objects(o.optJSONArray("clients"))
        blocks.add(Block.Panel("Download clients", if (clients.isEmpty())
            listOf(Block.Body("None configured. Releases you grab here need a download client in Prowlarr.", translate = true))
        else clients.map { cl ->
            val on = cl.optBoolean("enable", true)
            Block.Item(cl.optString("name"),
                meta = F.joinDot(cl.optString("implementationName", cl.optString("implementation")), protocolLabel(s(cl, "protocol"))),
                tag = Tag(if (on) "Enabled" else "Disabled", if (on) AppTheme.success() else AppTheme.textMuted()))
        }))

        val tags = objects(o.optJSONArray("tags"))
        if (tags.isNotEmpty()) blocks.add(Block.Panel("Tags", listOf(Block.Body(tags.joinToString(" · ") { it.optString("label") }))))

        val tasks = objects(o.optJSONArray("tasks"))
        if (tasks.isNotEmpty()) blocks.add(Block.Panel("Scheduled tasks", tasks.map { tk ->
            val last = F.relTime(s(tk, "lastExecution"))
            val next = F.dateTime(s(tk, "nextExecution"))
            Block.Item(tk.optString("name", s(tk, "taskName")), meta = F.joinDot(if (last.isEmpty()) "" else F.tf("Last run {0}", last),
                if (next.isEmpty()) "" else F.tf("Next {0}", ltr(next))))
        }))

        val cmds = listOf(
            Triple("Sync apps", "ApplicationIndexerSync", "Indexer sync started"),
            Triple("Check health", "CheckHealth", "Health check started"),
            Triple("Backup", "Backup", "Backup started"),
            Triple("Housekeeping", "Housekeeping", "Housekeeping started"),
        )
        blocks.add(Block.Panel("Commands", cmds.chunked(2).map { pair ->
            Block.Buttons(pair.map { (label, cmd, msg) ->
                Act(label, PillStyle.OUTLINE, key = "px-cmd-$cmd") { action("px-cmd-$cmd", msg) { api -> api.simpleCommand(cmd) } }
            })
        }))
        blocks.add(Block.Body("Advanced settings are in Prowlarr's own web interface.", small = true, translate = true))
        show(blocks)
    }

    internal fun preview(ix: JSONArray, status: JSONArray?) {
        indexers = ix
        statuses = status
        version = "1.30.2"
        renderIndexers()
    }
}
