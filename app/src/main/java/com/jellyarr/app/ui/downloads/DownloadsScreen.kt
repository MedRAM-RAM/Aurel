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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import com.jellyarr.app.services.TransmissionApi
import com.jellyarr.app.ui.F
import com.jellyarr.app.ui.design.Caption
import com.jellyarr.app.ui.design.Jx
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
        fun organizeFiles()
    }

    class State(val items: List<DownloadItem> = emptyList(), val loaded: Boolean = false, val offline: Boolean = false)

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
        val organize: () -> Unit,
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

    private fun api() = TransmissionApi.get(act)

    private fun toast(msg: String) = Toast.makeText(act, I18n.tr(msg), Toast.LENGTH_SHORT).show()

    private val actions = Actions(
        toggle = { i -> run(if (i.isStopped) "Resumed." else "Paused.") { a -> if (i.isStopped) a.torrentStart(intArrayOf(i.id)) else a.torrentStop(intArrayOf(i.id)) } },
        forceStart = { i -> run("Force started.") { a -> a.torrentStartNow(intArrayOf(i.id)) } },
        verify = { i -> run("Verification started.") { a -> a.torrentVerify(intArrayOf(i.id)) } },
        moveTop = { i -> run("Moved to the top of the queue.") { a -> a.queueMoveTop(intArrayOf(i.id)) } },
        remove = { i, files -> run(if (files) "Deleted with its files." else "Removed from the list.") { a -> a.torrentRemove(intArrayOf(i.id), files) } },
        pauseAll = { run("All downloads paused.") { a -> a.torrentStop(null) } },
        resumeAll = { run("All downloads resumed.") { a -> a.torrentStart(null) } },
        clearFinished = {
            val ids = state.items.filter { it.state == DState.COMPLETED || it.state == DState.FAILED }.map { it.id }.toIntArray()
            if (ids.isEmpty()) toast("Nothing to clear.") else run("Cleared the finished downloads.") { a -> a.torrentRemove(ids, false) }
        },
        setSort = { s -> sort = s; prefs.edit().putString("sort", s.name).apply() },
        details = { i -> host.openDetail(i.id) },
        add = { host.openAdd() },
        limits = { host.openLimits() },
        history = { host.openHistory() },
        organize = { host.organizeFiles() },
    )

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
            val next = try {
                State(DownloadsModel.parse(api().torrentList()), loaded = true)
            } catch (t: Throwable) {
                State(state.items, loaded = true, offline = true)
            }
            main.post {
                state = next
                loading = false
            }
        }
    }

    private fun run(ok: String, job: (TransmissionApi) -> Unit) {
        bg.execute {
            val err = try { job(api()); null } catch (t: Throwable) { t }
            main.post {
                toast(if (err == null) ok else "Transmission did not accept the command.")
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
    if (i.size > 0) parts.add(Fmt.bytes((i.size * i.progress).toLong()) + " / " + Fmt.bytes(i.size))
    if (i.rateDown > 0) parts.add("↓ " + F.speed(i.rateDown))
    if (i.rateUp > 0) parts.add("↑ " + F.speed(i.rateUp))
    if (i.state == DState.ACTIVE && i.eta > 0) parts.add(F.duration(i.eta) + " " + tr("left"))
    return parts.joinToString(" · ")
}

@Composable
private fun Glyph(res: Int, tint: Color, size: Dp = 22.dp, label: String? = null) {
    Icon(painterResource(res), contentDescription = label, tint = tint, modifier = Modifier.size(size))
}

/** A 44dp round button holding an icon. */
@Composable
private fun RoundIconButton(res: Int, label: String, onClick: () -> Unit, tint: Color = Jx.text2) {
    Box(
        Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Glyph(res, tint, 22.dp, label) }
}

@Composable
private fun DownloadsScreen(s: DownloadsView.State, sort: DSort, a: DownloadsView.Actions, queueRequest: Int) {
    var filter by remember { mutableStateOf(DFilter.ALL) }
    var query by remember { mutableStateOf("") }
    var queueSheet by remember { mutableStateOf(false) }
    LaunchedEffect(queueRequest) { if (queueRequest > 0) queueSheet = true }
    val collapse = rememberCollapseState()
    var picked by remember { mutableStateOf<Int?>(null) }
    val item = picked?.let { id -> s.items.firstOrNull { it.id == id } }
    val shown = remember(s.items, filter, query, sort) { DownloadsModel.view(s.items, filter, query, sort) }
    val totals = remember(s.items) { DownloadsModel.totals(s.items) }
    LaunchedEffect(filter, shown.isEmpty()) { collapse.show() }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 6.dp).collapseHost(collapse)) {
        SpeedCard(totals)
        // The search field and the filters slide away while the list scrolls down and return when it scrolls up.
        Column(Modifier.collapsing(collapse)) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SearchField(query, { query = it }, Modifier.weight(1f))
                Spacer(Modifier.width(4.dp))
                RoundIconButton(R.drawable.ic_add, tr("Add download"), a.add)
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
        Spacer(Modifier.height(12.dp))
        when {
            !s.loaded -> Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            s.offline && s.items.isEmpty() -> EmptyCard(
                tr("Transmission is not responding"), tr("Start it from the menu, then come back."), null, null,
            )
            shown.isEmpty() -> if (s.items.isEmpty()) {
                EmptyCard(tr("No downloads yet"), tr("Paste a link or magnet to start. Direct files and torrents are handled in one place."),
                    tr("Add download"), a.add)
            } else {
                EmptyCard(tr("Nothing matches"), tr("Change the filter or the search words."), null, null)
            }
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(shown, key = { it.id }) { i -> DownloadCard(i, onOpen = { picked = i.id }, onToggle = { a.toggle(i) }) }
            }
        }
    }

    if (queueSheet) QueueSheet(sort, a, onClose = { queueSheet = false })
    if (item != null) ItemSheet(item, a, onClose = { picked = null })
}

@Composable
private fun SpeedCard(t: DownloadsSummary) {
    JxCard(padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(Jx.accentSoft), contentAlignment = Alignment.Center) {
                Glyph(R.drawable.ic_downloads, Jx.onAccentSoft, 26.dp)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("↓ " + F.speed(t.down), color = Jx.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace, maxLines = 1)
                    Text("↑ " + F.speed(t.up), color = Jx.text2, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace, maxLines = 1)
                }
                Spacer(Modifier.height(2.dp))
                Caption("${t.active} " + tr("active") + " · ${t.queued} " + tr("in queue") + " · ${t.paused} " + tr("paused"))
            }
        }
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier) {
    Row(
        modifier.height(48.dp).clip(jxShape(12)).background(Jx.inner).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(R.drawable.ic_search, Jx.muted, 20.dp)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(tr("Search downloads"), color = Jx.muted, fontSize = 14.sp, maxLines = 1)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = TextStyle(color = Jx.text, fontSize = 14.sp),
                cursorBrush = SolidColor(Jx.accent), modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Box(Modifier.size(32.dp).clip(CircleShape).clickable(role = Role.Button) { onChange("") }, contentAlignment = Alignment.Center) {
                Glyph(R.drawable.ic_close, Jx.muted, 18.dp, tr("Clear"))
            }
        }
    }
}

@Composable
private fun DownloadCard(i: DownloadItem, onOpen: () -> Unit, onToggle: () -> Unit) {
    val c = stateColor(i.state)
    JxCard(padding = 12.dp, onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(i.name, color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(c)
                    Spacer(Modifier.width(6.dp))
                    Text(stateLabel(i) + if (i.state == DState.ACTIVE || i.state == DState.PAUSED) " · ${(i.progress * 100).toInt()}%" else "",
                        color = c, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
            if (i.state == DState.ACTIVE || i.state == DState.QUEUED || i.state == DState.PAUSED) {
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

@Composable
private fun EmptyCard(title: String, text: String, button: String?, onButton: (() -> Unit)?) {
    JxCard(Modifier.fillMaxWidth(), padding = 24.dp) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(64.dp).clip(CircleShape).background(Jx.inner), contentAlignment = Alignment.Center) {
                Glyph(R.drawable.ic_downloads, Jx.text2, 30.dp)
            }
            Spacer(Modifier.height(14.dp))
            Text(title, color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(text, color = Jx.muted, fontSize = 13.sp, lineHeight = 19.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (button != null && onButton != null) {
                Spacer(Modifier.height(16.dp))
                Box(
                    Modifier.height(44.dp).clip(jxShape(22)).background(Jx.accentSoft)
                        .clickable(role = Role.Button, onClick = onButton).padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(button, color = Jx.onAccentSoft, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

/** One row of a bottom sheet: round icon, title, optional note. */
@Composable
private fun SheetRow(icon: Int, title: String, note: String? = null, danger: Boolean = false, onClick: () -> Unit) {
    val tint = if (danger) Jx.bad else Jx.onAccentSoft
    Row(
        Modifier.fillMaxWidth().clip(jxShape(12)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (danger) Jx.bad.copy(alpha = 0.16f) else Jx.accentSoft),
            contentAlignment = Alignment.Center,
        ) { Glyph(icon, tint, 22.dp) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (danger) Jx.bad else Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (!note.isNullOrEmpty()) Text(note, color = Jx.muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun SheetTitle(text: String) {
    Text(text, color = Jx.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
}

private val SORT_LABELS = mapOf(
    DSort.QUEUE to "Queue order", DSort.ADDED to "Newest first", DSort.PROGRESS to "Progress", DSort.SIZE to "Size", DSort.NAME to "Name",
)

@Composable
private fun QueueSheet(sort: DSort, a: DownloadsView.Actions, onClose: () -> Unit) {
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
            SheetRow(R.drawable.ic_settings, tr("Speed and queue limits"), tr("Transmission settings")) { onClose(); a.limits() }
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
            SheetRow(R.drawable.ic_activity, tr("History"), tr("Everything that happened to your downloads")) { onClose(); a.history() }
            SheetRow(R.drawable.ic_folder_move, tr("Organize in library"), tr("Sort finished files into movie and series folders")) {
                onClose(); a.organize()
            }
        }
    }
}

@Composable
private fun ItemSheet(i: DownloadItem, a: DownloadsView.Actions, onClose: () -> Unit) {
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
            SheetRow(R.drawable.ic_verify, tr("Verify data"), tr("Checks the downloaded pieces")) { a.verify(i); onClose() }
            SheetRow(R.drawable.ic_info_outline, tr("Details"), tr("Files, peers and trackers")) { onClose(); a.details(i) }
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
