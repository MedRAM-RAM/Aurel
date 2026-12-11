@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.jellyarr.app.ui.downloads

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jellyarr.app.I18n
import com.jellyarr.app.MediaStorageManager
import com.jellyarr.app.services.Aria2Downloads
import com.jellyarr.app.services.DownloadEngine
import com.jellyarr.app.services.EngineSwitcher
import com.jellyarr.app.ui.F
import com.jellyarr.app.ui.design.Caption
import com.jellyarr.app.ui.design.Jx
import com.jellyarr.app.ui.design.EmptyCard
import com.jellyarr.app.ui.design.Glyph
import com.jellyarr.app.ui.design.PillButton
import com.jellyarr.app.ui.design.PillStyle
import com.jellyarr.app.ui.design.RoundIconButton
import com.jellyarr.app.ui.design.SearchField
import com.jellyarr.app.ui.design.SearchToggle
import com.jellyarr.app.ui.design.SheetRow
import com.jellyarr.app.ui.design.SheetTitle
import com.jellyarr.app.ui.design.SummaryCard
import com.jellyarr.app.ui.design.ltr
import com.jellyarr.app.ui.design.JxCard
import com.jellyarr.app.ui.design.JxTheme
import com.jellyarr.app.ui.design.ProgressLine
import com.jellyarr.app.ui.design.StatusDot
import com.jellyarr.app.ui.design.collapseHost
import com.jellyarr.app.ui.design.collapsing
import com.jellyarr.app.ui.design.rememberCollapseState
import com.jellyarr.app.ui.design.jxShape
import com.jellyarr.app.ui.design.tr
import com.jellyarr.app.util.Fmt
import com.termux.R
import java.util.concurrent.Executors

/**
 * The Downloads tab: Transmission's torrents in one organised screen (speed card, search, filters, one card per
 * download) with a "Queue & limits" sheet. The full Transmission screen (settings, detail pages, adding) stays in
 * the menu and is opened from here through [Host].
 */
class DownloadsView(private val act: Activity, private val host: Host) {

    interface Host {
        fun openAdd()
        fun openLimits()
        fun openHistory()
        fun openDetail(id: Int)
        fun openImport()
    }

    class State(
        val items: List<DownloadItem> = emptyList(),
        val loaded: Boolean = false,
        val offline: Boolean = false,
        /** DownloadEngine.TRANSMISSION or DownloadEngine.ARIA2. */
        val engine: String = DownloadEngine.TRANSMISSION,
        /** Progress of an engine switch, or null when none is running. */
        val switching: String? = null,
    )

    /** What the screen can ask for; implemented below so the composables stay stateless. */
    class Actions(
        val toggle: (DownloadItem) -> Unit,
        val forceStart: (DownloadItem) -> Unit,
        val verify: (DownloadItem) -> Unit,
        val moveTop: (DownloadItem) -> Unit,
        val remove: (DownloadItem, Boolean) -> Unit,
        val pauseAll: () -> Unit,
        val resumeAll: () -> Unit,
        val clearFinished: () -> Unit,
        val setSort: (DSort) -> Unit,
        val details: (DownloadItem) -> Unit,
        val add: () -> Unit,
        val limits: () -> Unit,
        val history: () -> Unit,
        val openImport: () -> Unit,
        val pauseIds: (List<Int>) -> Unit,
        val resumeIds: (List<Int>) -> Unit,
        val switchEngine: (String) -> Unit,
        /** aria2 only: add a magnet or link / change the shared limits. */
        val addLink: (String) -> Unit,
        val saveLimits: (DownloadEngine.Limits) -> Unit,
        val currentLimits: () -> DownloadEngine.Limits,
    )

    private var state by mutableStateOf(State())

    /** Bumped by the app header's settings button: opens the "Queue & limits" sheet. */
    private var queueRequest by mutableIntStateOf(0)
    fun openQueue() { queueRequest++ }
    private val prefs = act.getSharedPreferences("downloads_screen", Activity.MODE_PRIVATE)
    private var sort by mutableStateOf(runCatching { DSort.valueOf(prefs.getString("sort", "QUEUE") ?: "QUEUE") }.getOrDefault(DSort.QUEUE))
    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor { r -> Thread(r, "downloads-screen").apply { isDaemon = true } }
    @Volatile private var loading = false

    private val transmission = TransmissionBackend(act)
    private val aria2 = Aria2Backend()
    private fun engine() = DownloadEngine.get(act)
    private fun api(): DownloadsBackend = if (engine() == DownloadEngine.ARIA2) aria2 else transmission
    @Volatile private var switching: String? = null

    private fun toast(msg: String) = Toast.makeText(act, I18n.tr(msg), Toast.LENGTH_SHORT).show()

    private val actions = Actions(
        toggle = { i -> run(if (i.isStopped) "Resumed." else "Paused.") { a -> if (i.isStopped) a.start(intArrayOf(i.id)) else a.stop(intArrayOf(i.id)) } },
        forceStart = { i -> run("Force started.") { a -> a.startNow(intArrayOf(i.id)) } },
        verify = { i -> run("Verification started.") { a -> a.verify(intArrayOf(i.id)) } },
        moveTop = { i -> run("Moved to the top of the queue.") { a -> a.moveTop(intArrayOf(i.id)) } },
        remove = { i, files -> run(if (files) "Deleted with its files." else "Removed from the list.") { a -> a.remove(intArrayOf(i.id), files) } },
        pauseAll = { run("All downloads paused.") { a -> a.stop(null) } },
        resumeAll = { run("All downloads resumed.") { a -> a.start(null) } },
        clearFinished = {
            val ids = state.items.filter { it.state == DState.COMPLETED || it.state == DState.FAILED }.map { it.id }.toIntArray()
            if (ids.isEmpty()) toast("Nothing to clear.") else run("Cleared the finished downloads.") { a -> a.remove(ids, false) }
        },
        setSort = { s -> sort = s; prefs.edit().putString("sort", s.name).apply() },
        details = { i -> if (api().hasTransmissionPages) host.openDetail(i.id) else toast("Not available with aria2.") },
        add = { host.openAdd() },
        limits = { host.openLimits() },
        history = { if (api().hasTransmissionPages) host.openHistory() else toast("Not available with aria2.") },
        openImport = { host.openImport() },
        pauseIds = { ids -> run("Paused.") { a -> a.stop(ids.toIntArray()) } },
        resumeIds = { ids -> run("Resumed.") { a -> a.start(ids.toIntArray()) } },
        switchEngine = { target -> switchTo(target) },
        addLink = { link ->
            val dir = MediaStorageManager.getInstance(act).transmissionDownloadsDir.absolutePath
            bg.execute {
                val gid = Aria2Downloads.addUri(link.trim(), dir, false)
                main.post { toast(if (gid != null) "Download added." else "aria2 did not accept the link."); refresh() }
            }
        },
        saveLimits = { l ->
            bg.execute {
                val ok = runCatching { EngineSwitcher.applyLimits(act, engine(), l) }.isSuccess
                main.post { toast(if (ok) "Limits saved." else "aria2 did not accept the command.") }
            }
        },
        currentLimits = { DownloadEngine.limits(act) },
    )

    private fun switchTo(target: String) {
        if (switching != null || target == engine()) return
        switching = I18n.tr("Preparing…")
        state = State(state.items, state.loaded, state.offline, engine(), switching)
        Thread {
            val r = EngineSwitcher.switchTo(act, target) { msg ->
                switching = I18n.tr(msg)
                main.post { state = State(state.items, state.loaded, state.offline, engine(), switching) }
            }
            switching = null
            main.post {
                Toast.makeText(act, I18n.tr(r.message), Toast.LENGTH_LONG).show()
                state = State(emptyList(), false, false, engine(), null)
                refresh()
            }
        }.start()
    }

    val view: ComposeView = ComposeView(act).apply {
        setContent { JxTheme { DownloadsScreen(state, sort, actions, queueRequest) } }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!view.isShown || act.isFinishing) return
            refresh()
        }
    }

    /** Reads the torrents now and again every few seconds while the screen is on show. */
    fun refresh() {
        main.removeCallbacks(tick)
        main.postDelayed(tick, POLL_MS)
        if (loading) return
        loading = true
        bg.execute {
            val e = engine()
            val next = try {
                State(api().list(), loaded = true, engine = e, switching = switching)
            } catch (t: Throwable) {
                State(if (state.engine == e) state.items else emptyList(), loaded = true, offline = true, engine = e, switching = switching)
            }
            main.post {
                state = next
                loading = false
            }
        }
    }

    private fun run(ok: String, job: (DownloadsBackend) -> Unit) {
        bg.execute {
            val err = try { job(api()); null } catch (t: Throwable) { t }
            main.post {
                toast(if (err == null) ok else if (engine() == DownloadEngine.ARIA2) "aria2 did not accept the command." else "Transmission did not accept the command.")
                refresh()
            }
        }
    }

    private companion object {
        const val POLL_MS = 2500L
    }
}

private fun stateColor(s: DState): Color = when (s) {
    DState.ACTIVE -> Jx.accent
    DState.QUEUED -> Jx.warn
    DState.PAUSED -> Jx.muted
    DState.COMPLETED -> Jx.ok
    DState.FAILED -> Jx.bad
}

private fun stateLabel(i: DownloadItem): String = tr(
    when (i.state) {
        DState.ACTIVE -> if (i.status == DownloadItem.ST_CHECKING) "Verifying" else "Downloading"
        DState.QUEUED -> "Queued"
        DState.PAUSED -> "Paused"
        DState.COMPLETED -> "Completed"
        DState.FAILED -> "Failed"
    },
)

private fun metaLine(i: DownloadItem): String {
    val parts = ArrayList<String>()
    if (i.size > 0) parts.add(ltr(Fmt.bytes((i.size * i.progress).toLong()) + " / " + Fmt.bytes(i.size)))
    if (i.rateDown > 0) parts.add(ltr("↓ " + F.speed(i.rateDown)))
    if (i.rateUp > 0) parts.add(ltr("↑ " + F.speed(i.rateUp)))
    if (i.state == DState.ACTIVE && i.eta > 0) parts.add(ltr(F.duration(i.eta)) + " " + tr("left"))
    return parts.joinToString(" · ")
}

@Composable
internal fun DownloadsScreen(s: DownloadsView.State, sort: DSort, a: DownloadsView.Actions, queueRequest: Int) {
    var filter by remember { mutableStateOf(DFilter.ALL) }
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var queueSheet by remember { mutableStateOf(false) }
    LaunchedEffect(queueRequest) { if (queueRequest > 0) queueSheet = true }
    val collapse = rememberCollapseState()
    var picked by remember { mutableStateOf<Int?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Int>()) }
    val item = picked?.let { id -> s.items.firstOrNull { it.id == id } }
    val isAria2 = s.engine == DownloadEngine.ARIA2
    var confirmEngine by remember { mutableStateOf<String?>(null) }
    var addDialog by remember { mutableStateOf(false) }
    var limitsDialog by remember { mutableStateOf(false) }
    val onAdd: () -> Unit = { if (isAria2) addDialog = true else a.add() }
    val onLimits: () -> Unit = { if (isAria2) limitsDialog = true else a.limits() }
    val shown = remember(s.items, filter, query, sort) { DownloadsModel.view(s.items, filter, query, sort) }
    val totals = remember(s.items) { DownloadsModel.totals(s.items) }
    LaunchedEffect(filter, shown.isEmpty()) { collapse.show() }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 6.dp).collapseHost(collapse)) {
        SummaryCard(R.drawable.ic_downloads, ltr("↓ " + F.speed(totals.down)), ltr("↑ " + F.speed(totals.up)),
            "${totals.active} " + tr("active") + " · ${totals.queued} " + tr("in queue") + " · ${totals.paused} " + tr("paused"))
        Spacer(Modifier.height(10.dp))
        val searchShown = searchOpen || query.isNotEmpty()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { EngineSwitch(s.engine, s.switching) { confirmEngine = it } }
            Spacer(Modifier.width(4.dp))
            SearchToggle(searchShown) {
                if (searchShown) { query = ""; searchOpen = false } else searchOpen = true
            }
            RoundIconButton(R.drawable.ic_add, tr("Add download"), onAdd)
        }
        // The search field and the filters slide away while the list scrolls down and return when it scrolls up.
        Column(Modifier.collapsing(collapse)) {
            androidx.compose.animation.AnimatedVisibility(
                visible = searchShown,
                enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
            ) {
                Column {
                    Spacer(Modifier.height(10.dp))
                    SearchField(query, { query = it }, tr("Search downloads"), Modifier.fillMaxWidth(),
                        autoFocus = searchOpen && query.isEmpty(), onClose = { query = ""; searchOpen = false })
                }
            }
            Spacer(Modifier.height(10.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val labels = listOf(tr("All"), tr("Active"), tr("Paused"), tr("Completed"), tr("Failed"))
                DFilter.values().forEachIndexed { i, f ->
                    SegmentedButton(
                        selected = filter == f,
                        onClick = { filter = f },
                        shape = SegmentedButtonDefaults.itemShape(i, labels.size),
                    ) { Text(labels[i], maxLines = 1, fontSize = 12.sp, overflow = TextOverflow.Clip) }
                }
            }
        }
        if (s.loaded && s.items.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            val shownIds = shown.map { it.id }
            val chosen = selected.filter { it in shownIds }
            if (!selecting) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(tr("Pause all"), a.pauseAll, Modifier.weight(1f), icon = R.drawable.ic_pause, compact = true)
                    PillButton(tr("Start all"), a.resumeAll, Modifier.weight(1f), icon = R.drawable.ic_play, compact = true)
                    PillButton(tr("Select"), { selecting = true }, Modifier.weight(1f), style = PillStyle.OUTLINE, compact = true)
                }
            } else {
                Caption(tr("Selected") + ": " + ltr("${chosen.size} / ${shownIds.size}"))
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val all = chosen.size == shownIds.size
                    PillButton(tr(if (all) "Clear" else "Select all"), { selected = if (all) emptySet() else shownIds.toSet() },
                        Modifier.weight(1f), style = PillStyle.OUTLINE, compact = true)
                    PillButton(tr("Pause"), { a.pauseIds(chosen); selecting = false; selected = emptySet() }, Modifier.weight(1f),
                        enabled = chosen.isNotEmpty(), compact = true)
                    PillButton(tr("Start"), { a.resumeIds(chosen); selecting = false; selected = emptySet() }, Modifier.weight(1f),
                        style = PillStyle.PRIMARY, enabled = chosen.isNotEmpty(), compact = true)
                    PillButton(tr("Done"), { selecting = false; selected = emptySet() }, Modifier.weight(1f), style = PillStyle.OUTLINE,
                        compact = true)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        when {
            !s.loaded -> Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            s.offline && s.items.isEmpty() -> EmptyCard(
                tr(if (isAria2) "aria2 is not responding" else "Transmission is not responding"),
                tr(if (isAria2) "Start it from the Services tab, or switch back to Transmission above." else "Start it from the menu, then come back."),
            )
            shown.isEmpty() -> if (s.items.isEmpty()) {
                EmptyCard(tr("No downloads yet"), tr("Paste a link or magnet to start. Direct files and torrents are handled in one place."),
                    button = tr("Add download"), onButton = onAdd)
            } else {
                EmptyCard(tr("Nothing matches"), tr("Change the filter or the search words."), icon = R.drawable.ic_search)
            }
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(shown, key = { it.id }) { i ->
                    DownloadCard(
                        i, selecting = selecting, checked = i.id in selected,
                        onOpen = { if (selecting) selected = if (i.id in selected) selected - i.id else selected + i.id else picked = i.id },
                        onToggle = { a.toggle(i) },
                    )
                }
            }
        }
    }

    if (queueSheet) QueueSheet(sort, a, isAria2, onLimits, onClose = { queueSheet = false })
    if (item != null) ItemSheet(item, a, isAria2, onClose = { picked = null })
    confirmEngine?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmEngine = null },
            title = { Text(tr("Switch to") + " " + DownloadEngine.displayName(target) + "?") },
            text = {
                Text(tr("Every download moves over with its files, paused ones stay paused, and data already on the phone is checked instead of downloaded again. Speed limits, trackers and the Radarr / Sonarr link move too. The other engine stops."))
            },
            confirmButton = { TextButton(onClick = { a.switchEngine(target); confirmEngine = null }) { Text(tr("Switch")) } },
            dismissButton = { TextButton(onClick = { confirmEngine = null }) { Text(tr("Cancel")) } },
        )
    }
    if (addDialog) AddLinkDialog(onAdd = { a.addLink(it); addDialog = false }, onClose = { addDialog = false })
    if (limitsDialog) LimitsDialog(a.currentLimits(), onSave = { a.saveLimits(it); limitsDialog = false }, onClose = { limitsDialog = false })
}

/** Transmission | aria2, always on top of the list; shows the switch's progress while it runs. */
@Composable
private fun EngineSwitch(engine: String, switching: String?, onPick: (String) -> Unit) {
    if (switching != null) {
        JxCard(padding = 12.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Jx.accent)
                Spacer(Modifier.width(10.dp))
                Text(switching, color = Jx.text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        return
    }
    val engines = listOf(DownloadEngine.TRANSMISSION, DownloadEngine.ARIA2)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        engines.forEachIndexed { i, e ->
            SegmentedButton(
                selected = engine == e,
                onClick = { if (engine != e) onPick(e) },
                shape = SegmentedButtonDefaults.itemShape(i, engines.size),
            ) { Text(DownloadEngine.displayName(e), maxLines = 1, fontSize = 13.sp) }
        }
    }
}

@Composable
private fun AddLinkDialog(onAdd: (String) -> Unit, onClose: () -> Unit) {
    var link by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("Add download")) },
        text = {
            OutlinedTextField(link, { link = it }, singleLine = false, maxLines = 4, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("magnet:?xt=… / https://…") })
        },
        confirmButton = { TextButton(onClick = { onAdd(link) }, enabled = link.isNotBlank()) { Text(tr("Add")) } },
        dismissButton = { TextButton(onClick = onClose) { Text(tr("Cancel")) } },
    )
}

/** aria2's limits; the same values are given to Transmission when switching back. */
@Composable
private fun LimitsDialog(cur: DownloadEngine.Limits, onSave: (DownloadEngine.Limits) -> Unit, onClose: () -> Unit) {
    var down by remember { mutableStateOf(cur.downKBps.toString()) }
    var up by remember { mutableStateOf(cur.upKBps.toString()) }
    var active by remember { mutableStateOf(cur.maxActive.toString()) }
    var peers by remember { mutableStateOf(cur.peers.toString()) }
    @Composable
    fun field(label: String, v: String, set: (String) -> Unit) = OutlinedTextField(
        v, { t -> set(t.filter { it.isDigit() }.take(7)) }, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    )
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("Speed and queue limits")) },
        text = {
            Column {
                Caption(tr("0 = no limit. Kept when you switch engines."))
                Spacer(Modifier.height(8.dp))
                field(tr("Download limit (KB/s)"), down) { down = it }
                field(tr("Upload limit (KB/s)"), up) { up = it }
                field(tr("Downloads at once"), active) { active = it }
                field(tr("Peers per download"), peers) { peers = it }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(DownloadEngine.Limits(down.toIntOrNull() ?: 0, up.toIntOrNull() ?: 0,
                    (active.toIntOrNull() ?: cur.maxActive).coerceIn(1, 50), (peers.toIntOrNull() ?: cur.peers).coerceIn(10, 1000)))
            }) { Text(tr("Save")) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(tr("Cancel")) } },
    )
}

@Composable
private fun DownloadCard(i: DownloadItem, selecting: Boolean, checked: Boolean, onOpen: () -> Unit, onToggle: () -> Unit) {
    val c = stateColor(i.state)
    JxCard(padding = 12.dp, onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                Checkbox(checked = checked, onCheckedChange = { onOpen() },
                    colors = CheckboxDefaults.colors(checkedColor = Jx.accent, checkmarkColor = Jx.onAccent, uncheckedColor = Jx.lineStrong))
            }
            Column(Modifier.weight(1f)) {
                Text(i.name, color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(c)
                    Spacer(Modifier.width(6.dp))
                    Text(stateLabel(i) + if (i.state == DState.ACTIVE || i.state == DState.PAUSED) " · " + ltr("${(i.progress * 100).toInt()}%") else "",
                        color = c, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
            if (!selecting && (i.state == DState.ACTIVE || i.state == DState.QUEUED || i.state == DState.PAUSED)) {
                RoundIconButton(if (i.isStopped) R.drawable.ic_play else R.drawable.ic_pause,
                    tr(if (i.isStopped) "Resume" else "Pause"), onToggle, Jx.accent)
            }
        }
        if (i.state != DState.COMPLETED) {
            Spacer(Modifier.height(8.dp))
            ProgressLine(i.progress.toFloat(), color = c)
        }
        val meta = if (i.state == DState.FAILED && i.errorText.isNotBlank()) i.errorText else metaLine(i)
        if (meta.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(meta, color = Jx.muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val SORT_LABELS = mapOf(
    DSort.QUEUE to "Queue order", DSort.ADDED to "Newest first", DSort.PROGRESS to "Progress", DSort.SIZE to "Size", DSort.NAME to "Name",
)

@Composable
private fun QueueSheet(sort: DSort, a: DownloadsView.Actions, isAria2: Boolean, onLimits: () -> Unit, onClose: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var sorting by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet, containerColor = Jx.card) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            SheetTitle(tr("Queue & limits"))
            SheetRow(R.drawable.ic_pause, tr("Pause all")) { a.pauseAll(); onClose() }
            SheetRow(R.drawable.ic_play, tr("Resume all")) { a.resumeAll(); onClose() }
            SheetRow(R.drawable.ic_check_all, tr("Clear finished"), tr("Removes completed and failed downloads from the list. Files stay.")) {
                a.clearFinished(); onClose()
            }
            SheetRow(R.drawable.ic_settings, tr("Speed and queue limits"), tr(if (isAria2) "aria2 settings" else "Transmission settings")) { onClose(); onLimits() }
            SheetRow(R.drawable.ic_sort, tr("Order"), tr(SORT_LABELS.getValue(sort))) { sorting = !sorting }
            if (sorting) {
                Column(Modifier.padding(start = 58.dp, bottom = 4.dp)) {
                    DSort.values().forEach { s ->
                        Row(
                            Modifier.fillMaxWidth().clip(jxShape(10)).clickable(role = Role.RadioButton) { a.setSort(s); sorting = false }
                                .padding(vertical = 10.dp, horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatusDot(if (s == sort) Jx.accent else Jx.line, 10.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(tr(SORT_LABELS.getValue(s)), color = if (s == sort) Jx.text else Jx.text2, fontSize = 14.sp,
                                fontWeight = if (s == sort) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
            if (!isAria2) SheetRow(R.drawable.ic_activity, tr("History"), tr("Everything that happened to your downloads")) { onClose(); a.history() }
            SheetRow(R.drawable.ic_folder_move, tr("Import to library"), tr("Radarr / Sonarr import the finished files they have not picked up")) {
                onClose(); a.openImport()
            }
        }
    }
}

@Composable
private fun ItemSheet(i: DownloadItem, a: DownloadsView.Actions, isAria2: Boolean, onClose: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmFiles by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet, containerColor = Jx.card) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            SheetTitle(i.name)
            val meta = metaLine(i)
            if (meta.isNotEmpty()) Caption(meta, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
            Spacer(Modifier.height(8.dp))
            if (i.state != DState.COMPLETED) {
                SheetRow(if (i.isStopped) R.drawable.ic_play else R.drawable.ic_pause, tr(if (i.isStopped) "Resume" else "Pause")) {
                    a.toggle(i); onClose()
                }
                SheetRow(R.drawable.ic_bolt, tr("Force start"), tr("Ignores the queue limit")) { a.forceStart(i); onClose() }
                SheetRow(R.drawable.ic_arrow_up, tr("Move to top")) { a.moveTop(i); onClose() }
            }
            if (!isAria2) {
                SheetRow(R.drawable.ic_verify, tr("Verify data"), tr("Checks the downloaded pieces")) { a.verify(i); onClose() }
                SheetRow(R.drawable.ic_info_outline, tr("Details"), tr("Files, peers and trackers")) { onClose(); a.details(i) }
            }
            SheetRow(R.drawable.ic_close, tr("Remove from list"), tr("Files stay on the phone")) { a.remove(i, false); onClose() }
            SheetRow(R.drawable.ic_trash, tr("Delete with files"), danger = true) { confirmFiles = true }
        }
    }
    if (confirmFiles) {
        AlertDialog(
            onDismissRequest = { confirmFiles = false },
            title = { Text(tr("Delete with files")) },
            text = { Text(tr("The download and every file it saved will be deleted from the phone.")) },
            confirmButton = {
                TextButton(onClick = { a.remove(i, true); confirmFiles = false; onClose() }) { Text(tr("Delete"), color = Jx.bad) }
            },
            dismissButton = { TextButton(onClick = { confirmFiles = false }) { Text(tr("Cancel")) } },
        )
    }
}
