package com.medram.aurelserver.ui.media

import android.app.Activity
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.viewinterop.AndroidView
import com.medram.aurelserver.services.ArrMessages
import com.medram.aurelserver.DownloadQualityView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.MediaLibrariesView
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.MediaToolsView
import com.medram.aurelserver.services.ArrManualImport
import com.medram.aurelserver.services.ArrManualImport.Candidate
import com.medram.aurelserver.services.ArrManualImport.Match
import com.medram.aurelserver.services.BlockedImports
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.services.SonarrApi
import com.medram.aurelserver.services.TitleMatch
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.page.Act
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.page.BlockView
import com.medram.aurelserver.ui.page.IconAct
import com.medram.aurelserver.ui.page.PageScreen
import com.medram.aurelserver.ui.page.Tag
import com.medram.aurelserver.ui.shell.HeaderAction
import com.termux.R
import org.json.JSONArray
import java.io.File
import java.util.Locale

/**
 * The Media tab: Import (the manual import of Radarr and Sonarr), Libraries, Tools and Download quality.
 *
 * Import lists what Radarr or Sonarr find in a download folder (their own `manualimport` answer, with their match and
 * the reasons they reject a file), lets the user fix a match and imports the chosen files with the service's own
 * ManualImport command, as a copy or a move. The app never moves or deletes a file itself.
 */
class MediaTab(act: Activity, private val host: Host) : PageScreen<Unit>(act, arrayOf("Import", "Libraries", "Tools", "Download quality")) {

    interface Host {
        /** True while the Media tab is the one on screen. */
        fun isShown(): Boolean
        /** Settings > Start & stop services, where Radarr and Sonarr are installed. */
        fun openCompanionServices()
    }

    private val libraries by lazy { MediaLibrariesView(act) }
    private val tools by lazy { MediaToolsView(act) }
    private val quality by lazy { DownloadQualityView(act) }

    private var service = ArrManualImport.RADARR
    private var mode = "copy"
    private val folders = HashMap<String, String>()
    private var candidates: List<Candidate> = emptyList()
    private val overrides = HashMap<String, Match>()
    private val selected = HashSet<String>()
    private var waiting: Map<String, ArrManualImport.Waiting> = emptyMap()
    private var loadedFor: String? = null
    private var loading = false
    private var loadError: Throwable? = null
    private var loadGen = 0

    /** Asks the service about the files on screen; made anew by every scan, so its titles are never old ones. */
    private var imports: BlockedImports? = null

    /** Screenshot tests: both services count as installed and running, nothing is asked over the network. */
    private var preview = false

    override fun api() = Unit

    override fun onBack(): Boolean = false

    fun build(): View {
        refresh()
        return getView()
    }

    /** The tab was opened. */
    fun onShown() {
        if (section == 0) reload() else refresh()
        if (section == 1) libraries.refresh(false)
        if (section == 2) tools.refresh(false)
        if (section == 3) quality.reload()
    }

    /** Opens the Import section and scans again (Downloads > Import to library, the Home card). */
    fun openImport() {
        if (section != 0) go(0) else reload()
    }

    /** Opens the Download quality section (Settings > Download quality points here). */
    fun openQuality() {
        if (section != 3) go(3) else quality.reload()
    }

    override fun headerActions(): List<HeaderAction> =
        listOf(HeaderAction(R.drawable.ic_refresh, "Refresh", Runnable { if (section == 0) reload() else refreshSection() }))

    private fun refreshSection() {
        when (section) {
            1 -> libraries.refresh(true)
            2 -> tools.refresh(true)
            3 -> quality.reload()
        }
        refresh()
    }

    override fun refresh() {
        when (section) {
            1 -> show(listOf(libraries.block))
            2 -> show(listOf(tools.block))
            3 -> show(listOf(Block.Custom { AndroidView(factory = { quality.view() }, modifier = Modifier.fillMaxWidth()) }))
            else -> {
                if (loadedFor != key() && !loading) reload() else showImport()
            }
        }
    }

    // ------------------------------------------------------------------ service and folder

    private fun svc(id: String) = try { MediaServiceManager.getInstance(act).getService(id) } catch (_: Throwable) { null }

    private fun installed(): List<String> =
        listOf(ArrManualImport.RADARR, ArrManualImport.SONARR).filter { preview || svc(it)?.isInstalled == true }

    private fun running(id: String) = preview || svc(id)?.isRunning == true

    private fun defaultFolder(id: String): String {
        val msm = MediaStorageManager.getInstance(act)
        return (if (id == ArrManualImport.SONARR) msm.sonarrDownloadsDir else msm.radarrDownloadsDir).absolutePath
    }

    private fun folder(): String = folders[service] ?: defaultFolder(service)

    private fun key() = service + "|" + folder()

    private fun switchService(id: String) {
        if (id == service) return
        service = id
        reload()
    }

    /** Screenshot tests: shows [list] as if [id] had answered it. */
    internal fun previewImport(id: String, list: List<Candidate>, w: Map<String, ArrManualImport.Waiting>) {
        preview = true
        service = id
        loadedFor = key()
        candidates = list
        waiting = w
        selected.clear()
        list.filter { it.ready }.forEach { selected.add(it.path) }
        showImport()
    }

    internal fun previewCandidate(i: Int) = showCandidate(candidates[i])

    // ------------------------------------------------------------------ loading

    private fun reload() {
        val inst = installed()
        if (inst.isEmpty() || (service !in inst)) {
            if (inst.isNotEmpty()) service = inst[0]
            if (inst.isEmpty()) {
                showImport()
                return
            }
        }
        val id = service
        val dir = folder()
        loadedFor = key()
        if (!running(id)) {
            loading = false
            showImport()
            return
        }
        loading = true
        loadError = null
        val g = ++loadGen
        showImport()
        val asked = BlockedImports.of(act, id)
        async({ _ -> asked.scan(dir, dir == defaultFolder(id)) }, { t ->
            if (g == loadGen) {
                loading = false
                loadError = t
                showImport()
            }
        }) { scan ->
            if (g != loadGen) return@async
            loading = false
            imports = asked
            candidates = scan.files
            waiting = scan.waiting
            overrides.clear()
            selected.clear()
            candidates.filter { it.ready }.forEach { selected.add(it.path) }
            showImport()
        }
    }

    // ------------------------------------------------------------------ the Import page

    private fun matchOf(c: Candidate): Match? = overrides[c.path] ?: c.match

    /** A proposal of the app is chosen one by one, never with "Select all". */
    private fun selectable(c: Candidate) = c.isMatched(matchOf(c)) && !(c.guess && overrides[c.path] == null)

    private fun importable(): List<Candidate> = candidates.filter { it.path in selected && it.isMatched(matchOf(it)) }

    private fun showImport() {
        if (section != 0) return
        val inst = installed()
        if (inst.isEmpty()) {
            show(listOf(Block.Empty(
                "Movies and Series are not installed",
                "They move finished downloads into the library. What they could not move shows up here, for you to sort.",
                R.drawable.ic_folder_move,
                Act("Install them", PillStyle.PRIMARY) { host.openCompanionServices() },
            )))
            return
        }
        val blocks = ArrayList<Block>()
        if (inst.size > 1) {
            blocks.add(Block.Segments(listOf("Movies", "Series"), if (service == ArrManualImport.SONARR) 1 else 0) { i ->
                switchService(if (i == 1) ArrManualImport.SONARR else ArrManualImport.RADARR)
            })
        }
        if (!running(service)) {
            blocks.add(offlineBlock(service, { running(service) }))
            show(blocks)
            return
        }

        blocks.add(Block.Panel("How to import", listOf(
            Block.Item(F.tr("Folder"), meta = folder(), icon = R.drawable.ic_folder_move, titleLines = 1,
                trailing = IconAct(R.drawable.ic_tune, "Change folder") { pickFolder() }, onClick = { pickFolder() }),
            Block.Segments(listOf("Copy", "Move"), if (mode == "move") 1 else 0) { i ->
                mode = if (i == 1) "move" else "copy"
                showImport()
            },
            Block.Body(
                if (mode == "move") "Move: the file leaves the download folder, and the download is no longer shared with others."
                else "Copy: the download stays where it is, and is removed by itself once it is in the library.",
                small = true,
            ),
        )))

        val summary = Block.Summary(R.drawable.ic_folder_move, candidates.size.toString(), null, "Files waiting for import")
        when {
            loading -> blocks.add(Block.Loading(F.tr("Looking for files…")))
            loadError != null -> blocks.add(Block.Failure("Could not list the files", F.firstLine(loadError),
                listOf(Act("Retry", PillStyle.OUTLINE) { reload() })))
            candidates.isEmpty() -> blocks.add(Block.Empty(
                "Nothing to import",
                "Finished downloads in this folder that are not in the library yet show up here.",
                R.drawable.ic_check_all,
            ))
            else -> {
                val n = importable().size
                val allSelected = candidates.all { it.path in selected || !selectable(it) }
                blocks.add(Block.Buttons(listOf(
                    Act(F.tf("Import {0}", n), PillStyle.PRIMARY, R.drawable.ic_folder_move, key = "arr-import", enabled = n > 0) { confirmImport() },
                    Act(if (allSelected && n > 0) "Clear selection" else "Select all", PillStyle.OUTLINE) { selectAll(!(allSelected && n > 0)) },
                )))
                blocks.add(Block.Label(F.tf("Files ({0})", candidates.size)))
                candidates.forEach { blocks.add(item(it)) }
            }
        }
        show(blocks, summary)
    }

    private fun reasons(c: Candidate): List<String> {
        val w = if (c.downloadId.isNotEmpty()) waiting[c.downloadId.uppercase(Locale.ROOT)] else null
        val named = c.isMatched(matchOf(c))
        return (c.rejections.map { it.reason } + w?.messages.orEmpty()).filterNot { named && ArrMessages.aboutTitle(it) }
            .map { ArrMessages.plain(it) }.distinct()
    }

    private fun item(c: Candidate): Block {
        val m = matchOf(c)
        val matched = c.isMatched(m)
        val sel = c.path in selected
        val tag = when {
            !matched -> Tag("Needs a match", AppTheme.warning())
            sel -> Tag("Selected", AppTheme.accent())
            c.guess && overrides[c.path] == null -> Tag("Is this it?", AppTheme.warning())
            c.rejections.isNotEmpty() && overrides[c.path] == null -> Tag("Rejected", AppTheme.danger())
            else -> Tag("Ready", AppTheme.success())
        }
        val why = reasons(c)
        return Block.Item(
            title = c.name,
            subtitle = if (matched) m!!.label(service) else F.tr("Not matched: tap to choose"),
            meta = F.joinDot(F.tr(c.quality).ifEmpty { null }, if (c.size > 0) F.size(c.size) else null),
            tag = tag,
            icon = ServiceLooks.iconRes(service),
            note = why.joinToString("\n").ifEmpty { null },
            noteColor = if (c.rejections.any { it.permanent }) AppTheme.danger() else AppTheme.warning(),
            trailing = IconAct(R.drawable.ic_check_all, if (sel) "Unselect" else "Select", selected = sel) { toggle(c) },
            titleLines = 3,
            onClick = { openCandidate(c) },
            key = c.path,
        )
    }

    private fun toggle(c: Candidate) {
        if (!c.isMatched(matchOf(c))) {
            chooseMatch(c)
            return
        }
        if (!selected.remove(c.path)) selected.add(c.path)
        showImport()
    }

    private fun selectAll(on: Boolean) {
        selected.clear()
        if (on) candidates.filter(::selectable).forEach { selected.add(it.path) }
        showImport()
    }

    private fun setMatch(c: Candidate, m: Match) {
        overrides[c.path] = m
        if (c.isMatched(m)) selected.add(c.path)
        showImport()
    }

    private fun openCandidate(c: Candidate) {
        if (debounce()) return
        showCandidate(c)
    }

    private fun showCandidate(c: Candidate) {
        val m = matchOf(c)
        val matched = c.isMatched(m)
        val s = Sheet(c.name, F.joinDot(F.tr(c.quality).ifEmpty { null }, if (c.size > 0) F.size(c.size) else null))
        val rows = ArrayList<Block>()
        rows.add(Block.KV(if (service == ArrManualImport.SONARR) "Series" else "Movie", if (matched) m!!.label(service) else "—"))
        rows.add(Block.KV("Path", c.path, true))
        if (c.downloadId.isNotEmpty()) rows.add(Block.KV("Download", c.downloadId, true))
        val blocks = ArrayList<Block>()
        blocks.add(Block.Panel(null, rows))
        val why = reasons(c)
        if (why.isNotEmpty()) {
            blocks.add(Block.Panel(F.tr("Why it was not imported"),
                why.map { Block.Body(it, AppTheme.danger(), small = true) }))
        }
        s.blocks = blocks
        val sel = c.path in selected
        s.buttons = listOf(
            Act(if (service == ArrManualImport.SONARR) "Choose series" else "Choose movie", PillStyle.OUTLINE) {
                s.dismiss()
                chooseMatch(c)
            },
            Act(if (sel) "Unselect" else "Select", PillStyle.PRIMARY, enabled = matched) {
                s.dismiss()
                toggle(c)
            },
        )
        s.show()
    }

    private fun chooseMatch(c: Candidate) {
        val asked = imports ?: return
        if (!asked.loaded) toast("Loading the library…")
        async({ _ -> asked.titles.sortedBy { it.title.lowercase(Locale.ROOT) } to asked.likeliest(c).take(5) }, slow = true) { (all, likely) ->
            if (asked === imports) pickTitle(c, all, likely)
        }
    }

    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    internal fun pickTitle(c: Candidate, titles: List<TitleMatch.Title>, likely: List<TitleMatch.Title>) {
        val tv = service == ArrManualImport.SONARR
        if (titles.isEmpty()) {
            info(if (tv) "No series yet" else "No movies yet",
                "Add it in Discover first, then come back to import this file.")
            return
        }
        val query = mutableStateOf("")
        val s = Sheet(if (tv) "Choose series" else "Choose movie", c.name)
        s.blocks = listOf(
            Block.Field("Search", query, hint = if (tv) "Series title" else "Movie title"),
            Block.Custom {
                val q = norm(query.value)
                val shown = titles.filter { t -> q.isEmpty() || norm(t.title).contains(q) || t.names.any { norm(it).contains(q) } }.take(60)
                Column {
                    if (shown.isEmpty()) BlockView(Block.Body("No match in the library.", small = true))
                    if (q.isEmpty() && likely.isNotEmpty()) {
                        BlockView(Block.Label(F.tr("Most likely")))
                        likely.forEach { TitleRow(it) { s.dismiss(); chosen(c, it) } }
                        BlockView(Block.Label(F.tr(if (tv) "All series" else "All movies")))
                    }
                    shown.forEach { TitleRow(it) { s.dismiss(); chosen(c, it) } }
                }
            },
        )
        s.show()
    }

    /** The name releases use is under a translated one: that is the name to compare the file with. */
    @Composable
    private fun TitleRow(t: TitleMatch.Title, onClick: () -> Unit) = BlockView(Block.Item(
        title = if (t.year > 0) "${t.title} (${t.year})" else t.title,
        subtitle = t.latin.ifEmpty { null },
        icon = ServiceLooks.iconRes(service),
        titleLines = 2,
        onClick = onClick,
    ))

    /** The user says which title [c] is: the service looks at the file again as that title, and finds the episodes itself. */
    private fun chosen(c: Candidate, t: TitleMatch.Title) {
        val asked = imports ?: return
        fun use(file: Candidate) {
            if (asked !== imports) return
            candidates = candidates.map { if (it.path == file.path) file else it }
            if (service == ArrManualImport.SONARR) chooseEpisodes(file, t) else setMatch(file, Match(t.id, t.title, t.year))
        }
        async({ _ -> asked.asTitle(c, t) }, { use(c) }, slow = true) { use(it) }
    }

    private fun chooseEpisodes(c: Candidate, series: TitleMatch.Title) {
        toast("Loading episodes…")
        async({ _ -> ArrManualImport.episodes(SonarrApi.get(act).episodes(series.id)) }, slow = true) { all ->
            if (all.isEmpty()) {
                info("No episodes", "The episodes of this series are not known yet. Open it in Series, refresh it and try again.")
                return@async
            }
            val current = listOfNotNull(overrides[c.path], c.match).firstOrNull { it.id == series.id }?.episodes.orEmpty().map { it.id }.toSet()
            // The season of the episodes found in the file name comes first, or nobody sees that they are ticked.
            val open = all.filter { it.id in current }.map { it.season }.toSet()
            val eps = all.sortedBy { it.season !in open }
            val states = eps.map { mutableStateOf(it.id in current) }
            val s = Sheet("Choose episodes", series.title)
            val blocks = ArrayList<Block>()
            var season = Int.MIN_VALUE
            eps.forEachIndexed { i, e ->
                if (e.season != season) {
                    season = e.season
                    blocks.add(Block.Label(if (season == 0) F.tr("Specials") else F.tf("Season {0}", season)))
                }
                blocks.add(Block.Toggle(F.joinDot(e.label(), e.title), null, states[i]))
            }
            s.blocks = blocks
            s.buttons = listOf(
                Act("Cancel", PillStyle.OUTLINE) { s.dismiss() },
                Act("Done", PillStyle.PRIMARY) {
                    val chosen = eps.filterIndexed { i, _ -> states[i].value }
                    s.dismiss()
                    if (chosen.isEmpty()) toast("Choose at least one episode.")
                    else setMatch(c, Match(series.id, series.title, series.year, chosen))
                },
            )
            s.show()
        }
    }

    // ------------------------------------------------------------------ folder

    private fun pickFolder() {
        val msm = MediaStorageManager.getInstance(act)
        val options = LinkedHashSet<String>()
        options.add(defaultFolder(service))
        options.add(msm.transmissionDownloadsDir.absolutePath)
        options.add(msm.downloadsDir.absolutePath)
        options.add(folder())
        val list = options.toList()
        val labels = list.map { it } + F.tr("Other folder…")
        choose("Folder to scan", labels, list.indexOf(folder())) { i ->
            if (i == list.size) askFolder() else setFolder(list[i])
        }
    }

    private fun askFolder() {
        val path = mutableStateOf(folder())
        val s = Sheet("Other folder")
        s.blocks = listOf(
            Block.Field("Folder", path, hint = "/storage/emulated/0/...", mono = true),
            Block.Body("A folder on this phone or its memory card.",
                small = true),
        )
        s.confirmButtons("Scan") {
            val p = path.value.trim()
            if (p.isEmpty()) return@confirmButtons
            if (!File(p).isDirectory) {
                toast("That folder does not exist.")
                return@confirmButtons
            }
            s.dismiss()
            setFolder(p)
        }
        s.show()
    }

    private fun setFolder(p: String) {
        if (p == defaultFolder(service)) folders.remove(service) else folders[service] = p
        reload()
    }

    // ------------------------------------------------------------------ import

    private fun confirmImport() {
        val chosen = importable()
        val files = JSONArray()
        chosen.forEach { c -> ArrManualImport.toImportFile(c, matchOf(c))?.let { files.put(it) } }
        if (files.length() == 0) {
            toast("Choose the files to import first.")
            return
        }
        val id = service
        val m = mode
        val msg = F.tf("{0} files will be added to the library.", files.length()) + "\n\n" +
            F.tr(if (m == "move") "Move: the file leaves the download folder, and the download is no longer shared with others."
            else "Copy: the download stays where it is, and is removed by itself once it is in the library.")
        confirm("Import files", msg, if (m == "move") "Move" else "Copy") {
            action("arr-import", F.tr("The import has started. The files show up in the library when it is done."), after = {
                main.postDelayed({ if (!dead() && service == id) reload() }, 5000)
            }, slow = true) { _ ->
                if (id == ArrManualImport.SONARR) SonarrApi.get(act).manualImport(files, m) else RadarrApi.get(act).manualImport(files, m)
            }
        }
    }
}
