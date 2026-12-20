package com.medram.aurelserver.ui

import android.app.Activity
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.dot
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.page.Act
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.page.PageScreen
import com.medram.aurelserver.ui.page.Poster
import com.medram.aurelserver.ui.page.Tag
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * What the Sonarr and Radarr screens share: live queue, history, interactive release search and the System section
 * (status, health, disk, root folders, profiles, indexers / clients with "Test all", task buttons).
 */
abstract class ArrPage<A : Any>(
    act: Activity,
    sections: Array<String>,
    /** Display name ("Sonarr"). */
    protected val serviceName: String,
    /** MediaServiceManager id ("sonarr"). */
    private val serviceId: String,
    /** Index of the Queue section (polled while visible). */
    private val queueSection: Int,
    primaryCount: Int = sections.size,
) : PageScreen<A>(act, sections, primaryCount) {

    protected companion object {
        const val PAGE_SIZE = 40
        const val LIST_CHUNK = 90

        /** Per-site preview searches of the interactive search: several at once, apart from the screen pools. */
        val PREVIEW: java.util.concurrent.ThreadPoolExecutor = java.util.concurrent.ThreadPoolExecutor(8, 8, 20,
            java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()) { r ->
            Thread(r, "release-preview").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

        fun str(o: JSONObject?, k: String): String = if (o == null || o.isNull(k)) "" else o.optString(k, "")

        fun qualityName(withQuality: JSONObject?): String =
            str(withQuality?.optJSONObject("quality")?.optJSONObject("quality"), "name")

        fun isRejected(r: JSONObject): Boolean {
            if (r.optBoolean("rejected", false)) return true
            if (r.has("approved") && !r.optBoolean("approved", true)) return true
            val rej = r.optJSONArray("rejections")
            return rej != null && rej.length() > 0
        }

        /**
         * Poster addresses: the service's cached local cover (library items only) and the remote one (TMDb / TVDB).
         * The first non-empty one is loaded; the other is tried when it fails.
         */
        fun posterUrls(o: JSONObject): Pair<String, String> {
            var local = ""
            var remote = ""
            val imgs = o.optJSONArray("images")
            for (i in 0 until (imgs?.length() ?: 0)) {
                val im = imgs!!.optJSONObject(i) ?: continue
                if (im.optString("coverType") != "poster") continue
                local = str(im, "url")
                remote = str(im, "remoteUrl")
                break
            }
            if (remote.isEmpty()) remote = str(o, "remotePoster")
            if (remote.startsWith("http://")) remote = "https://" + remote.substring(7)
            if (local.startsWith("http")) {
                if (remote.isEmpty()) remote = local
                local = ""
            }
            if (o.optInt("id") <= 0) local = ""
            return Pair(local, remote)
        }

        fun objects(arr: JSONArray?): List<JSONObject> =
            (0 until (arr?.length() ?: 0)).mapNotNull { arr!!.optJSONObject(it) }

        /** A size, speed or count kept in one left-to-right run. */
        fun num(s: String): String = ltr(s)
    }

    protected var page = 1

    /** Set by the host: shows the Discover tab, the one place where series and movies are added. */
    var openDiscover: Runnable? = null
    private var pollPending = false
    private var queueShown = false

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
    /** Hands a Prowlarr result to the service (POST /release/push); throws the reason when it is refused. */
    protected abstract fun push(api: A, release: JSONObject)
    protected abstract fun addRootFolder(api: A, path: String)
    protected abstract fun deleteRootFolder(api: A, id: Int)
    protected abstract fun testAll(api: A, kind: String): JSONArray

    protected abstract fun fetchStatus(api: A): JSONObject
    protected abstract fun systemExtras(): List<Pair<String, (A) -> Any>>

    /** Task buttons: label, command name, toast. */
    protected abstract fun tasks(): List<Triple<String, String, String>>
    protected open fun onVersion(v: String) {}

    // ================================================================== base overrides

    override fun errorText(t: Throwable): String =
        if (isOffline(t)) F.tf("{0} is not running", serviceName) else F.firstLine(t)

    override val tickMs: Long = 5000L
    override fun wantsTick(): Boolean = section == queueSection && !inDetail()
    override fun onTick() = loadQueue(true)

    /** Full-screen failure: "not running" with a Start button, or the error with Retry. */
    protected fun failureBlock(t: Throwable, what: String): Block =
        if (isOffline(t)) offlineBlock(serviceId, serviceName, { isPortOpen() }) else errorBlock(what, errorText(t))

    protected fun showFailure(t: Throwable, what: String) = show(listOf(failureBlock(t, what)))

    protected fun poster(o: JSONObject?): Poster? {
        if (o == null) return null
        val (local, remote) = posterUrls(o)
        val first = local.ifEmpty { remote }
        if (first.isEmpty()) return null
        return poster("$serviceId:$first") { px ->
            val api = api()
            var b = try { loadImage(api, first, px) } catch (t: Throwable) { null }
            if (b == null && local.isNotEmpty() && remote.isNotEmpty()) b = loadImage(api, remote, px)
            b
        }
    }

    // ================================================================== queue (live)

    protected fun loadQueue(silent: Boolean) {
        val g = gen
        if (silent) {
            if (pollPending) return
            pollPending = true
        } else {
            queueShown = false
            showLoading("Loading queue…")
        }
        async({ api -> fetchQueue(api) }, { t ->
            if (silent) pollPending = false
            if (g != gen || section != queueSection || inDetail()) return@async
            if (queueShown) {
                if (!silent) toast(errorText(t))
            } else showFailure(t, "Could not load the queue")
        }) { o ->
            if (silent) pollPending = false
            if (g != gen || section != queueSection || inDetail()) return@async
            queueShown = true
            fillQueue(o)
        }
        syncTicker()
    }

    private fun fillQueue(o: JSONObject) {
        val list = objects(o.optJSONArray("records"))
        val total = o.optInt("totalRecords", list.size)
        if (list.isEmpty()) {
            show(listOf(Block.Empty("The queue is empty", "Grabbed releases appear here while they download.",
                com.termux.R.drawable.ic_downloads)))
            return
        }
        val blocks = ArrayList<Block>()
        blocks.add(Block.Label(if (total > list.size) F.tf("Showing {0} of {1} items", list.size, total)
        else if (list.size == 1) F.tr("1 item") else F.tf("{0} items", list.size)))
        list.forEach { blocks.add(queueItem(it)) }
        show(blocks)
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

    private fun queueItem(r: JSONObject): Block.Item {
        val id = r.optInt("id")
        val itemId = r.optInt("seriesId", r.optInt("movieId"))
        val title = queueTitle(r).ifEmpty { str(r, "title") }
        val (label, color) = queueState(r)
        val size = r.optDouble("size", 0.0)
        val left = if (r.has("sizeleft")) r.optDouble("sizeleft", 0.0) else r.optDouble("sizeLeft", 0.0)
        val pct = if (size > 0) ((size - left) * 100.0 / size).coerceIn(0.0, 100.0) else 0.0
        val eta = F.timeSpan(str(r, "timeleft").ifEmpty { str(r, "timeLeft") })
        val meta = dot(num(String.format(Locale.US, "%.0f%%", pct)),
            if (size > 0) num(F.size((size - left).toLong()) + " / " + F.size(size.toLong())) else "",
            if (eta.isNotEmpty() && str(r, "status").equals("downloading", true)) F.tf("{0} left", num(eta)) else "",
            str(r, "downloadClient"), F.capitalize(str(r, "protocol")))
        val sub = dot(queueSubtitle(r), str(r, "title").takeIf { it != title })
        return Block.Item(
            title, subtitle = sub, meta = meta, tag = Tag(label, color), progress = (pct / 100.0).toFloat(), progressColor = color,
            note = firstStatusMessage(r).ifEmpty { null },
            acts = listOf(Act("Remove", PillStyle.DANGER) { if (!debounce()) showRemoveQueue(id, title) }),
            onClick = if (itemId > 0) ({ openItem(itemId) }) else null, key = "q$id",
        )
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
                showEmpty("No history yet", "Grabs, imports and failures show up here.", com.termux.R.drawable.ic_history)
                return@async
            }
            val blocks = ArrayList<Block>()
            blocks.add(Block.Label(F.tf("{0} events", total)))
            recs.forEach { blocks.add(historyItem(it)) }
            blocks.add(Block.Pager(pg, total, PAGE_SIZE) { p -> goPage(p) })
            show(blocks, key = "h$pg")
        }
    }

    protected fun goPage(p: Int) {
        page = maxOf(1, p)
        refresh()
    }

    private fun historyItem(r: JSONObject): Block.Item {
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
        val data = r.optJSONObject("data")
        val id = historyItemId(r)
        return Block.Item(
            historyTitle(r), subtitle = dot(historyMeta(r), F.relTime(str(r, "date")), qualityName(r)),
            tag = Tag(label, color), meta = str(r, "sourceTitle").ifEmpty { null }, note = str(data, "reason").ifEmpty { null },
            onClick = if (id > 0) ({ openItem(id) }) else null,
        )
    }

    // ================================================================== interactive release search

    /** What to ask each Prowlarr site for while the service's own search runs: the text and the categories. */
    protected class Preview(val query: String, val categories: IntArray)

    /**
     * Opens a sheet, runs [search] (slow) and lists the releases, accepted first, with Grab buttons. With [preview],
     * every Prowlarr site is also asked on its own and its results show as soon as they arrive (Grab pushes them to
     * the service); the service's full list replaces them when it is done.
     */
    protected fun showReleases(subtitle: String, preview: Preview? = null, search: (A) -> JSONArray) {
        val s = Sheet("Interactive search", subtitle)
        s.blocks = listOf(Block.Loading("Searching your indexers… this can take a minute."))
        s.buttons = listOf(Act("Close", PillStyle.OUTLINE) { s.dismiss() })
        s.show()
        val early = ArrayList<JSONObject>()
        var waiting = 0
        var done = false
        fun renderEarly(error: String? = null) {
            if (!s.isShowing || (done && error == null) || early.isEmpty()) return
            val head = if (error != null) Block.Body(error, AppTheme.danger())
                else Block.Label(F.tf("{0} results so far · searching {1} more sites", early.size, waiting))
            s.blocks = listOf(head) + early.sortedByDescending { it.optInt("seeders") }.take(80).mapIndexed { i, r -> earlyItem(r, i) }
        }
        if (preview != null) previewSearch(preview, { n -> waiting = n }) { found ->
            waiting--
            early.addAll(found)
            renderEarly()
        }
        async(search, { t ->
            done = true
            if (!s.isShowing) return@async
            if (early.isNotEmpty()) renderEarly(errorText(t)) else s.blocks = listOf(Block.Body(errorText(t), AppTheme.danger()))
        }, slow = true) { arr ->
            done = true
            if (!s.isShowing) return@async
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
                if (early.isNotEmpty()) renderEarly(F.tf("{0} accepted none of these releases.", serviceName))
                else s.blocks = listOf(Block.Empty("No releases found", "Check that Prowlarr has working indexers.", com.termux.R.drawable.ic_search))
                return@async
            }
            val accepted = rel.count { !isRejected(it) }
            s.blocks = listOf(Block.Label(F.tf("{0} releases · {1} accepted", rel.size, accepted))) +
                rel.take(80).mapIndexed { i, r -> releaseItem(r, i) }
        }
    }

    /** Asks every enabled Prowlarr site on its own; [count] gets how many, then [found] runs once per site (UI thread). */
    private fun previewSearch(p: Preview, count: (Int) -> Unit, found: (List<JSONObject>) -> Unit) {
        val app = act.applicationContext
        try {
            PREVIEW.execute {
                val prowlarr = try { com.medram.aurelserver.services.ProwlarrApi.get(app) } catch (_: Throwable) { return@execute }
                val ids = try { objects(prowlarr.indexers()).filter { it.optBoolean("enable") }.map { it.optInt("id") } } catch (_: Throwable) { return@execute }
                main.post { count(ids.size) }
                for (id in ids) PREVIEW.execute {
                    val res = try { objects(prowlarr.search(p.query, "search", intArrayOf(id), p.categories)) } catch (_: Throwable) { emptyList() }
                    main.post { if (!dead()) found(res) }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun earlyItem(r: JSONObject, i: Int): Block.Item {
        val key = "push-$serviceId-$i-${r.optString("guid").hashCode()}"
        return Block.Item(
            r.optString("title", "?"), titleLines = 3,
            subtitle = dot(num(F.size(r.optLong("size"))), str(r, "indexer"), F.ageMinutes(r.optDouble("ageMinutes", r.optInt("age") * 1440.0))),
            meta = F.tf("{0} seeders · {1} peers", r.optInt("seeders"), r.optInt("leechers")),
            acts = listOf(Act("Grab", PillStyle.PRIMARY, key = key) {
                action(key, "Sent to the download client", slow = true) { api -> push(api, r) }
            }),
        )
    }

    private fun releaseItem(r: JSONObject, i: Int): Block.Item {
        val torrent = str(r, "protocol").equals("torrent", true)
        val rejected = isRejected(r)
        val rej = r.optJSONArray("rejections")
        val reasons = (0 until minOf(2, rej?.length() ?: 0)).mapNotNull { k ->
            val o = rej!!.opt(k)
            val reason = if (o is JSONObject) o.optString("reason", "") else o.toString()
            reason.takeIf { it.isNotEmpty() && it != "null" }?.let { "• $it" }
        }
        val key = "grab-$serviceId-$i-${r.optString("guid").hashCode()}"
        val go = {
            action(key, "Sent to the download client", slow = true) { api -> grab(api, r) }
        }
        return Block.Item(
            r.optString("title", "?"), titleLines = 3,
            subtitle = dot(qualityName(r), num(F.size(r.optLong("size"))), str(r, "indexer"),
                F.ageMinutes(r.optDouble("ageMinutes", r.optInt("age") * 1440.0))),
            meta = if (torrent) F.tf("{0} seeders · {1} peers", r.optInt("seeders"), r.optInt("leechers")) else null,
            note = reasons.joinToString("\n").ifEmpty { null },
            acts = listOf(Act(if (rejected) "Grab anyway" else "Grab", if (rejected) PillStyle.OUTLINE else PillStyle.PRIMARY, key = key) {
                if (rejected) {
                    confirm("Grab a rejected release?",
                        F.tf("{0} rejected this release for the reasons shown. Download it anyway?", serviceName), "Grab anyway") { go() }
                } else go()
            }),
        )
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

    private fun renderSystem(o: JSONObject) {
        val blocks = ArrayList<Block>()
        val st = o.optJSONObject("status")
        if (st != null) {
            val v = str(st, "version")
            if (v.isNotEmpty()) onVersion(v)
            val rows = arrayListOf<Block>(
                Block.KV("Version", v, mono = true),
                Block.KV("System", "${str(st, "osName")} ${str(st, "osVersion")}".trim()),
            )
            val rt = "${str(st, "runtimeName")} ${str(st, "runtimeVersion")}".trim()
            if (rt.isNotEmpty()) rows.add(Block.KV("Runtime", rt))
            val started = F.dateTime(str(st, "startTime"))
            if (started.isNotEmpty()) rows.add(Block.KV("Started", started))
            if (str(st, "appData").isNotEmpty()) rows.add(Block.KV("App data", str(st, "appData"), mono = true))
            blocks.add(Block.Panel("Status", rows))
        }

        blocks.add(healthPanel(objects(o.optJSONArray("health"))))

        val disk = objects(o.optJSONArray("disk"))
        if (disk.isNotEmpty()) {
            blocks.add(Block.Panel("Disk space", disk.map { d ->
                val total = d.optLong("totalSpace")
                val free = d.optLong("freeSpace")
                val label = str(d, "label")
                val used = if (total > 0) ((total - free) * 100 / total).toInt() else 0
                val c = if (used >= 95) AppTheme.danger() else if (used >= 85) AppTheme.warning() else AppTheme.accent()
                Block.Meter(used / 100f, c, str(d, "path") + if (label.isEmpty()) "" else "  ($label)",
                    F.tf("{0} free of {1}", num(F.size(free)), num(F.size(total))))
            }))
        }

        val roots = objects(o.optJSONArray("roots"))
        val rootRows = ArrayList<Block>()
        if (roots.isEmpty()) rootRows.add(Block.Body("No root folder yet. Nothing can be added until you add one.", small = true, translate = true))
        roots.forEach { rf ->
            val ok = rf.optBoolean("accessible", true)
            val rid = rf.optInt("id")
            rootRows.add(Block.Item(
                ltr(str(rf, "path")),
                tag = if (ok) null else Tag("Not accessible", AppTheme.danger()),
                subtitle = if (ok) F.tf("{0} free", num(F.size(rf.optLong("freeSpace")))) else null,
                acts = listOf(Act("Remove", PillStyle.DANGER, key = "root-$rid") {
                    confirm("Remove root folder?", F.tf("{0} stops using this folder. Files on disk are not deleted.", serviceName),
                        "Remove", true) { action("root-$rid", "Root folder removed", { refresh() }) { api -> deleteRootFolder(api, rid) } }
                }),
            ))
        }
        blocks.add(Block.Panel("Root folders", rootRows, Act("Add", PillStyle.TONAL, com.termux.R.drawable.ic_add) { if (!debounce()) showAddRoot() }))

        val profs = objects(o.optJSONArray("profiles"))
        blocks.add(Block.Panel("Quality profiles",
            if (profs.isEmpty()) listOf(Block.Body("None configured.", small = true, translate = true))
            else profs.map { p -> Block.KV(p.optString("name", "?"), F.tr(if (p.optBoolean("upgradeAllowed")) "Upgrades allowed" else "No upgrades")) }))

        blocks.add(providerPanel("Indexers", o.optJSONArray("indexers"), "indexer", "Indexers are synced from Prowlarr."))
        blocks.add(providerPanel("Download clients", o.optJSONArray("clients"), "downloadclient", null))

        blocks.add(Block.Panel("Tasks", listOf(Block.Buttons(tasks().map { (label, cmd, msg) ->
            Act(label, PillStyle.OUTLINE, key = "task-$serviceId-$cmd") { action("task-$serviceId-$cmd", msg) { api -> command(api, cmd) } }
        }))))
        blocks.add(Block.Body(F.tf("Advanced settings are in {0}'s own web interface.", serviceName), small = true))
        show(blocks)
    }

    private fun providerPanel(title: String, arr: JSONArray?, kind: String, note: String?): Block.Panel {
        val list = objects(arr)
        val rows = ArrayList<Block>()
        if (list.isEmpty()) rows.add(Block.Body("None configured.", small = true, translate = true))
        list.forEach { o ->
            val on = if (kind == "indexer")
                o.optBoolean("enableRss") || o.optBoolean("enableAutomaticSearch") || o.optBoolean("enableInteractiveSearch")
            else o.optBoolean("enable", true)
            rows.add(Block.Item(o.optString("name", "?"),
                subtitle = dot(o.optString("implementationName", o.optString("implementation", "")), F.capitalize(str(o, "protocol"))),
                tag = Tag(if (on) "Enabled" else "Disabled", if (on) AppTheme.success() else AppTheme.textMuted())))
        }
        if (note != null) rows.add(Block.Body(note, small = true, translate = true))
        val key = "test-$serviceId-$kind"
        return Block.Panel(title, rows, if (list.isEmpty()) null else Act("Test all", PillStyle.TONAL, key = key) { runTestAll(key, kind, list) })
    }

    private fun runTestAll(key: String, kind: String, providers: List<JSONObject>) {
        if (isBusy(key)) return
        setBusy(key, true)
        async({ api -> testAll(api, kind) }, { t ->
            setBusy(key, false)
            toast(errorText(t))
        }, slow = true) { res ->
            setBusy(key, false)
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
        val path = mutableStateOf("")
        fun body(err: String?) = listOf<Block>(Block.Field("Folder path", path, "/storage/emulated/0/AurelServerMedia", mono = true, error = err))
        s.blocks = body(null)
        val key = "addroot-$serviceId"
        s.confirmButtons("Add", key = key) {
            val p = path.value.trim()
            if (p.isEmpty()) {
                s.blocks = body("Enter a folder path.")
                return@confirmButtons
            }
            setBusy(key, true)
            async({ api -> addRootFolder(api, p) }, { t ->
                setBusy(key, false)
                s.blocks = body(errorText(t))
            }) {
                setBusy(key, false)
                s.dismiss()
                toast("Root folder added")
                refresh()
            }
        }
        s.show()
    }

    /** Monitored switch that rolls back when the server refuses. */
    protected fun monitorToggle(title: String, note: String?, checked: Boolean, apply: (A, Boolean) -> Unit, done: (Boolean) -> Unit): Block.Toggle {
        val state = mutableStateOf(checked)
        return Block.Toggle(title, note, state) { on ->
            async({ api -> apply(api, on) }, { t ->
                state.value = !on
                toast(errorText(t))
            }) { done(on) }
        }
    }

    protected fun copyWith(o: JSONObject, key: String, value: Any): JSONObject =
        JSONObject(o.toString()).apply { put(key, value) }
}
