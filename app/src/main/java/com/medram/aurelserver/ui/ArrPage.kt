package com.medram.aurelserver.ui

import android.app.Activity
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import com.medram.aurelserver.services.ArrMessages
import com.medram.aurelserver.services.Rest
import com.medram.aurelserver.services.Wait1080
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
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import java.util.Locale

/**
 * What the Sonarr and Radarr screens share: live queue, history, interactive release search and the System section
 * (status, health, disk, root folders, profiles, indexers / clients with "Test all", task buttons).
 */
abstract class ArrPage<A : Rest>(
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

        const val OTHER = "Other"
        /** Quality chips, best first; [resolution] puts every release in one of them. */
        val QUALITIES = listOf("2160p", "1080p", "720p", "SD", OTHER)

        fun resolution(r: JSONObject): String {
            val t = (qualityName(r) + " " + str(r, "title")).lowercase(Locale.ROOT)
            return when {
                "2160p" in t || Regex("\\b(4k|uhd)\\b").containsMatchIn(t) -> "2160p"
                "1080p" in t || "1080i" in t -> "1080p"
                "720p" in t -> "720p"
                Regex("\\b(480p|576p|360p|sdtv|dvdrip|dvd|xvid|hdtv)\\b").containsMatchIn(t) -> "SD"
                else -> OTHER
            }
        }

        /** The page of a release on its site, when it has one. */
        fun pageUrl(r: JSONObject): String? =
            listOf(str(r, "infoUrl"), str(r, "commentUrl"), str(r, "guid")).firstOrNull { it.startsWith("http") && !it.contains("127.0.0.1") }

        fun languageName(code: String): String =
            Locale.forLanguageTag(code).getDisplayLanguage(Locale.forLanguageTag(com.medram.aurelserver.I18n.currentLanguage()))
                .replaceFirstChar { it.titlecase() }.ifEmpty { code }

        /** Release pages read for languages: a few at a time, apart from the screen pools. */
        val PAGES: java.util.concurrent.ThreadPoolExecutor = java.util.concurrent.ThreadPoolExecutor(3, 3, 20,
            java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()) { r ->
            Thread(r, "release-page").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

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
        if (isOffline(t)) F.tf("{0} is off", ServiceLooks.fullName(serviceId)) else F.firstLine(t)

    override val tickMs: Long = 5000L
    override fun wantsTick(): Boolean = section == queueSection && !inDetail()
    override fun onTick() = loadQueue(true)

    /** Full-screen failure: "not running" with a Start button, or the error with Retry. */
    protected fun failureBlock(t: Throwable, what: String): Block =
        if (isOffline(t)) offlineBlock(serviceId, { isPortOpen() }) else errorBlock(what, errorText(t))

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

    /** Opens the queue, from the Home tab. */
    fun showQueue() = pickSection(queueSection)

    /** Screenshot tests: a queue without a service behind it. */
    internal fun previewQueue(o: JSONObject) {
        section = queueSection
        fillQueue(o)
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
            Wait1080.holds(r) -> "Waiting for 1080p" to AppTheme.textMuted()
            status == "delay" -> "Delayed" to AppTheme.textMuted()
            status == "completed" -> "Completed" to AppTheme.success()
            status.isEmpty() -> "Unknown" to AppTheme.textMuted()
            else -> F.capitalize(status) to AppTheme.textMuted()
        }
    }

    private fun firstStatusMessage(r: JSONObject): String {
        str(r, "errorMessage").takeIf { it.isNotEmpty() }?.let { return ArrMessages.plain(it) }
        for (m0 in objects(r.optJSONArray("statusMessages"))) {
            val mm = m0.optJSONArray("messages")
            if (mm != null && mm.length() > 0 && mm.optString(0, "").isNotEmpty()) return ArrMessages.plain(mm.optString(0, ""))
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
        val held = Wait1080.holds(r)
        val meta = dot(num(String.format(Locale.US, "%.0f%%", pct)),
            if (size > 0) num(F.size((size - left).toLong()) + " / " + F.size(size.toLong())) else "",
            if (eta.isNotEmpty() && str(r, "status").equals("downloading", true)) F.tf("{0} left", eta) else "",
            str(r, "downloadClient"), F.capitalize(str(r, "protocol")))
        val sub = dot(queueSubtitle(r), str(r, "title").takeIf { it != title })
        return Block.Item(
            title, subtitle = sub, meta = meta, tag = Tag(label, color), progress = (pct / 100.0).toFloat(), progressColor = color,
            note = firstStatusMessage(r).ifEmpty { if (held && eta.isNotEmpty()) F.tf("If no 1080p release comes out, this one is downloaded in {0}.", eta) else null },
            acts = listOfNotNull(
                if (held) Act("Take 720p now", key = "now-$id") {
                    action("now-$id", "Sent to the download client", { if (section == queueSection) loadQueue(true) }) { it.call("POST", "/queue/grab/$id", null) }
                } else null,
                Act("Remove", PillStyle.DANGER) { if (!debounce()) showRemoveQueue(id, title) },
            ),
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

    /** What to ask each Prowlarr site for while the service's own search runs: the text, the categories, and the [title] it is for. */
    protected class Preview(val query: String, val categories: IntArray, val title: Int)

    /**
     * Opens a sheet, runs [search] (slow) and lists the releases, accepted first, with Grab and Details buttons. With
     * [preview], every Prowlarr site is also asked on its own and its results show as soon as they arrive (Grab pushes
     * them to the service); the service's full list replaces them when it is done. Chips on top (they stay while the
     * list scrolls) filter by quality and by language; each release shows its dubs and subtitles, read from its title
     * and from its page on the site.
     */
    protected fun showReleases(subtitle: String, preview: Preview? = null, search: (A) -> JSONArray) {
        val s = Sheet("Interactive search", subtitle)
        s.blocks = listOf(Block.Loading("Searching your indexers… this can take a minute."))
        s.buttons = listOf(Act("Close", PillStyle.OUTLINE) { s.dismiss() })
        s.show()
        val early = ArrayList<JSONObject>()
        var full: List<JSONObject>? = null
        var waiting = 0
        var error: String? = null
        var quality: String? = null
        var lang: String? = null
        val pages = HashMap<String, com.medram.aurelserver.services.ReleaseLanguages>()
        val asked = HashSet<String>()
        // Early picks the service did not take on push: sent from its own list once that arrives.
        val waitingPicks = ArrayList<Pair<JSONObject, String>>()

        fun fromList(r: JSONObject, list: List<JSONObject>, key: String) {
            val same = com.medram.aurelserver.services.ManualGrab.match(r, list)
            if (same != null) action(key, "Sent to the download client", slow = true) { api -> grab(api, same) }
            else action(key, if (preview != null) "Sent to the download client" else "Sent to the download client. When it is done, import it from Media > Import.", slow = true) {
                com.medram.aurelserver.services.ManualGrab.toClient(act.applicationContext, r, serviceId, preview?.title ?: 0)
            }
        }

        // A manual pick is always downloaded: the quality settings only steer automatic downloads.
        fun pick(r: JSONObject, fromService: Boolean, key: String) {
            if (fromService) { action(key, "Sent to the download client", slow = true) { api -> grab(api, r) }; return }
            if (isBusy(key)) return
            setBusy(key, true)
            async({ api -> push(api, r) }, { _ ->
                setBusy(key, false)
                val list = full
                when {
                    list != null -> fromList(r, list, key)
                    error != null -> fromList(r, emptyList(), key)
                    else -> {
                        setBusy(key, true)
                        waitingPicks.add(r to key)
                        toast(F.tf("{0} is still searching. This release is sent as soon as it finishes.", serviceName))
                    }
                }
            }, slow = true) {
                setBusy(key, false)
                toast("Sent to the download client")
            }
        }

        fun flushPicks(list: List<JSONObject>) {
            val picks = ArrayList(waitingPicks)
            waitingPicks.clear()
            for ((r, key) in picks) { setBusy(key, false); fromList(r, list, key) }
        }

        fun langs(r: JSONObject) = com.medram.aurelserver.services.ReleaseLanguages.fromTitle(str(r, "title")) +
            (pages[pageUrl(r)] ?: com.medram.aurelserver.services.ReleaseLanguages())

        lateinit var render: () -> Unit
        render = render@{
            if (!s.isShowing) return@render
            val list = full ?: early.sortedByDescending { it.optInt("seeders") }
            if (list.isEmpty()) {
                if (error != null) s.blocks = listOf(Block.Body(error!!, AppTheme.danger()))
                return@render
            }
            val qualities = QUALITIES.filter { q -> list.any { resolution(it) == q } }
            val allLangs = list.flatMap { langs(it).all }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
            val q = quality?.takeIf { it in qualities }
            val lg = lang?.takeIf { it in allLangs }
            quality = q
            lang = lg
            val shown = list.filter { r -> (q == null || resolution(r) == q) && (lg == null || lg in langs(r).all) }
            val qLabels = listOf(F.tf("All ({0})", list.size)) + qualities.map { q -> F.tr(q) + " (" + list.count { resolution(it) == q } + ")" }
            val lLabels = listOf(F.tr("All languages")) + allLangs.map { languageName(it) }
            s.header = listOf(Block.Custom {
                ChipRow(qLabels, if (q == null) 0 else qualities.indexOf(q) + 1) { quality = if (it == 0) null else qualities[it - 1]; render() }
                if (allLangs.isNotEmpty()) {
                    androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(4.dp))
                    ChipRow(lLabels, if (lg == null) 0 else allLangs.indexOf(lg) + 1) { lang = if (it == 0) null else allLangs[it - 1]; render() }
                }
            })
            val head = when {
                error != null -> Block.Body(error!!, AppTheme.danger())
                full == null -> Block.Label(F.tf("{0} results so far · searching {1} more sites", early.size, waiting))
                else -> Block.Label(F.tf("{0} releases · {1} accepted", list.size, list.count { !isRejected(it) }))
            }
            val fromService = full != null
            s.blocks = listOf(head) + shown.take(80).mapIndexed { i, r ->
                releaseItem(r, i, langs(r), fromService, { key -> pick(r, fromService, key) }) { showReleaseDetails(r, fromService, pages, render) }
            }
            // Read the pages of the first releases shown, a few at a time, for the languages their titles do not give.
            shown.take(15).mapNotNull { pageUrl(it) }.filter { asked.add(it) }.forEach { url ->
                readPage(url, false) { found -> if (found != null) { pages[url] = found; render() } }
            }
        }

        if (preview != null) previewSearch(preview, { n -> waiting = n }) { found ->
            waiting--
            early.addAll(found)
            if (full == null) render()
        }
        async(search, { t ->
            error = errorText(t)
            flushPicks(emptyList())
            render()
        }, slow = true) { arr ->
            val rel = objects(arr).sortedWith(Comparator { a, b ->
                val ra = isRejected(a)
                val rb = isRejected(b)
                if (ra != rb) return@Comparator if (ra) 1 else -1
                val wa = a.optInt("releaseWeight", Int.MAX_VALUE)
                val wb = b.optInt("releaseWeight", Int.MAX_VALUE)
                if (wa != wb) return@Comparator wa.compareTo(wb)
                b.optInt("seeders").compareTo(a.optInt("seeders"))
            })
            flushPicks(rel)
            if (rel.isEmpty()) {
                if (early.isNotEmpty()) {
                    error = F.tf("{0} accepted none of these releases.", serviceName)
                    render()
                } else if (s.isShowing) {
                    s.blocks = listOf(Block.Empty("No releases found", "Check that Prowlarr has working indexers.", com.termux.R.drawable.ic_search))
                }
                return@async
            }
            full = rel
            render()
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

    /** Reads a release's page off the UI thread; [done] gets the languages found there, or null. */
    private fun readPage(url: String, solver: Boolean, done: (com.medram.aurelserver.services.ReleaseLanguages?) -> Unit) {
        try {
            PAGES.execute {
                val text = com.medram.aurelserver.services.ReleasePage.text(url, solver)
                val found = text?.let { com.medram.aurelserver.services.ReleaseLanguages.fromPage(it) }
                main.post { if (!dead()) done(found) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun languageLine(l: com.medram.aurelserver.services.ReleaseLanguages): String? {
        val parts = ArrayList<String>()
        if (l.audio.isNotEmpty()) parts.add(F.tf("Audio: {0}", l.audio.joinToString(", ") { languageName(it) }))
        else if (l.multiAudio) parts.add(F.tr("Several audio tracks"))
        if (l.subs.isNotEmpty()) parts.add(F.tf("Subtitles: {0}", l.subs.joinToString(", ") { languageName(it) }))
        else if (l.multiSubs) parts.add(F.tr("Several subtitles"))
        if (l.hardSubs) parts.add(F.tr("Burned-in subtitles"))
        return parts.joinToString(" · ").ifEmpty { null }
    }

    private fun releaseItem(r: JSONObject, i: Int, l: com.medram.aurelserver.services.ReleaseLanguages, fromService: Boolean,
                            go: (String) -> Unit, details: () -> Unit): Block.Item {
        val torrent = str(r, "protocol").equals("torrent", true) || !fromService
        val rejected = fromService && isRejected(r)
        val reasons = if (fromService) rejections(r).take(2).map { "• $it" } else emptyList()
        val key = (if (fromService) "grab" else "push") + "-$serviceId-$i-${r.optString("guid").hashCode()}"
        return Block.Item(
            r.optString("title", "?"), titleLines = 3,
            subtitle = dot(qualityName(r).ifEmpty { resolution(r).takeIf { it != OTHER } ?: "" }, num(F.size(r.optLong("size"))), str(r, "indexer"),
                F.ageMinutes(r.optDouble("ageMinutes", r.optInt("age") * 1440.0))),
            meta = if (torrent) F.tf("{0} seeders · {1} peers", r.optInt("seeders"), r.optInt("leechers")) else null,
            note = (listOfNotNull(languageLine(l)) + reasons).joinToString("\n").ifEmpty { null },
            acts = listOf(
                Act("Grab", if (rejected) PillStyle.OUTLINE else PillStyle.PRIMARY, key = key) { go(key) },
                Act("Details", PillStyle.OUTLINE) { details() },
            ),
            key = key,
        )
    }

    /** Everything known about one release; its page is read (through the Cloudflare solver when needed) for languages. */
    private fun showReleaseDetails(r: JSONObject, fromService: Boolean, pages: HashMap<String, com.medram.aurelserver.services.ReleaseLanguages>,
                                   changed: () -> Unit) {
        val d = Sheet("Release details", str(r, "indexer"))
        val url = pageUrl(r)
        fun fill(l: com.medram.aurelserver.services.ReleaseLanguages, reading: Boolean) {
            val rows = arrayListOf<Block>(Block.Body(r.optString("title", "?"), raw = true))
            val kv = arrayListOf<Block>()
            qualityName(r).ifEmpty { resolution(r).takeIf { it != OTHER } ?: "" }.takeIf { it.isNotEmpty() }?.let { kv.add(Block.KV("Quality", it)) }
            kv.add(Block.KV("Size", num(F.size(r.optLong("size")))))
            kv.add(Block.KV("Seeders", F.tf("{0} seeders · {1} peers", r.optInt("seeders"), r.optInt("leechers"))))
            F.ageMinutes(r.optDouble("ageMinutes", r.optInt("age") * 1440.0)).takeIf { it.isNotEmpty() }?.let { kv.add(Block.KV("Age", it)) }
            kv.add(Block.KV("Audio", when {
                l.audio.isNotEmpty() -> l.audio.joinToString(", ") { languageName(it) }
                l.multiAudio -> F.tr("Several audio tracks")
                else -> F.tr("Not stated")
            }))
            kv.add(Block.KV("Subtitles", when {
                l.subs.isNotEmpty() -> l.subs.joinToString(", ") { languageName(it) } + if (l.hardSubs) " · " + F.tr("Burned-in subtitles") else ""
                l.multiSubs -> F.tr("Several subtitles")
                l.hardSubs -> F.tr("Burned-in subtitles")
                else -> F.tr("Not stated")
            }))
            rows.add(Block.Panel(null, kv))
            if (fromService) rejections(r).takeIf { it.isNotEmpty() }?.let { rows.add(Block.Panel("Automatic downloads skip it because", it.map { x -> Block.Body(x, small = true) })) }
            if (reading) rows.add(Block.Loading("Reading the release's page…"))
            else if (url == null) rows.add(Block.Body("This site gives no page for the release; the title is all there is.", small = true))
            d.blocks = rows
        }
        val base = com.medram.aurelserver.services.ReleaseLanguages.fromTitle(str(r, "title"))
        fill(base + (pages[url] ?: com.medram.aurelserver.services.ReleaseLanguages()), url != null)
        d.buttons = listOfNotNull(
            url?.let { u -> Act("Open page", PillStyle.OUTLINE) { openLink(u) } },
            Act("Close", PillStyle.PRIMARY) { d.dismiss() },
        )
        d.show()
        if (url != null) readPage(url, true) { found ->
            if (found != null) {
                pages[url] = (pages[url] ?: com.medram.aurelserver.services.ReleaseLanguages()) + found
                changed()
            }
            if (d.isShowing) fill(base + (pages[url] ?: com.medram.aurelserver.services.ReleaseLanguages()), false)
        }
    }

    private fun openLink(url: String) {
        try {
            act.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (_: Exception) {
            toast("No app can open this link")
        }
    }

    private fun rejections(r: JSONObject): List<String> {
        val rej = r.optJSONArray("rejections") ?: return emptyList()
        return (0 until rej.length()).mapNotNull { k ->
            val o = rej.opt(k)
            val reason = if (o is JSONObject) o.optString("reason", "") else o.toString()
            reason.takeIf { it.isNotEmpty() && it != "null" }?.let { ArrMessages.plain(it) }
        }.distinct()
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
        if (roots.isEmpty()) rootRows.add(Block.Body("No root folder yet. Nothing can be added until you add one.", small = true))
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
            if (profs.isEmpty()) listOf(Block.Body("None configured.", small = true))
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
        if (list.isEmpty()) rows.add(Block.Body("None configured.", small = true))
        list.forEach { o ->
            val on = if (kind == "indexer")
                o.optBoolean("enableRss") || o.optBoolean("enableAutomaticSearch") || o.optBoolean("enableInteractiveSearch")
            else o.optBoolean("enable", true)
            rows.add(Block.Item(o.optString("name", "?"),
                subtitle = dot(o.optString("implementationName", o.optString("implementation", "")), F.capitalize(str(o, "protocol"))),
                tag = Tag(if (on) "Enabled" else "Disabled", if (on) AppTheme.success() else AppTheme.textMuted())))
        }
        if (note != null) rows.add(Block.Body(note, small = true))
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
                name + (f0?.let { ": " + ArrMessages.plain(it.optString("errorMessage", "")) } ?: "")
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
