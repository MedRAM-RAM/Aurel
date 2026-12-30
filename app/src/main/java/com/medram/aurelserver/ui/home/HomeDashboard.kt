package com.medram.aurelserver.ui.home

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.model.ServiceState
import com.medram.aurelserver.services.AddonManager
import com.medram.aurelserver.services.ArrManualImport
import com.medram.aurelserver.services.BlockedImports
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.Wait1080
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Chevron
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.ProgressLine
import com.medram.aurelserver.ui.design.SectionLabel
import com.medram.aurelserver.ui.design.StatusDot
import com.medram.aurelserver.ui.design.dot
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.jxSurface
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.util.Fmt
import com.termux.R
import java.util.concurrent.Executors

/**
 * The Home tab's dashboard, under the sign: every unfinished download summed into one bar, the files waiting for the
 * user, a tile per service named by what it does, and the phone's load. Hosted in the View-based Home tab as a ComposeView.
 */
class HomeDashboard(private val act: Activity, private val host: Host) {

    /** What the dashboard needs from the activity. */
    interface Host {
        /** 0 = stopped, 1 = starting, 2 = running, 3 = failed, 4 = stopping. */
        fun jellyfinState(): Int
        fun openService(id: String)
        fun openDownloads()
        fun openMedia()
        /** The queue of "radarr" or "sonarr". */
        fun openQueue(service: String)
        /** Settings > Addons (the Stremio tile). */
        fun openAddons()
        /** One of [QuickAction] for a service, from the tile's pop-up. */
        fun serviceAction(id: String, action: String)
    }

    /** [name] is the program's own name; its title comes from [ServiceLooks]. [status] replaces the state ("Add"). */
    class Service(val id: String, val name: String, val state: Int, val detail: String, val status: String? = null)
    class Snapshot(
        val storageUsed: Long = 0,
        val storageTotal: Long = 0,
        val services: List<Service> = emptyList(),
        val downloads: DownloadTotals? = null,
        val perf: PerfSample = PerfSample(),
        /** Radarr / Sonarr downloads that finished but wait for an import. */
        val pendingImports: Int = 0,
        /** How many titles of Radarr / Sonarr wait for a 1080p release ([Wait1080]), by service. */
        val held: Map<String, Int> = emptyMap(),
        val loaded: Boolean = false,
        /** One of [ServiceTiles] LAYOUT_*. */
        val tileLayout: Int = ServiceTiles.LAYOUT_COMPACT,
    )

    private var snapshot by mutableStateOf(Snapshot())
    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor { r -> Thread(r, "home-dashboard").apply { isDaemon = true } }
    @Volatile private var loading = false
    private val stats = SystemStats(act)

    /** The service whose pop-up is open (tapped tile), or null. */
    private var quick by mutableStateOf<String?>(null)

    /** Tiles open the pop-up instead of jumping to the service's tab. */
    private val tileHost = object : Host by host {
        override fun openService(id: String) { quick = id }
    }

    val view: ComposeView = ComposeView(act).apply {
        setContent {
            JxTheme {
                Dashboard(snapshot, tileHost)
                val id = quick
                val sv = if (id != null) snapshot.services.firstOrNull { it.id == id } else null
                if (sv != null) {
                    ServiceQuickSheet(
                        sv, addressOf(sv.id),
                        onAction = { a -> quick = null; host.serviceAction(sv.id, a); main.postDelayed({ refresh() }, 1500) },
                        onCopy = { copy(it) },
                        onDismiss = { quick = null },
                    )
                }
            }
        }
    }

    private fun addressOf(id: String): String {
        val m = MediaServiceManager.getInstance(act).getService(id)?.manifest
        val port = m?.defaultPort ?: com.medram.aurelserver.services.Ports.jellyfin
        val path = m?.webPath
        val lan = try { com.medram.aurelserver.NetworkUtils.getAllAvailableLanEndpoints().firstOrNull() } catch (_: Throwable) { null }
        return lan?.getUrl(port, path) ?: ("http://127.0.0.1:" + port + (if (path == null || path == "/") "" else path))
    }

    private fun copy(text: String) {
        val cm = act.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
        cm.setPrimaryClip(android.content.ClipData.newPlainText("address", text))
        android.widget.Toast.makeText(act, tr("Copied"), android.widget.Toast.LENGTH_SHORT).show()
    }

    private var paused = false
    private var disposed = false

    fun pause() {
        paused = true
        main.removeCallbacks(tick)
    }

    fun resume() {
        paused = false
        refresh()
    }

    fun dispose() {
        disposed = true
        main.removeCallbacksAndMessages(null)
        bg.shutdownNow()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (view.isShown) refresh()
        }
    }

    /** Re-reads everything now and keeps doing it every few seconds while the dashboard is on screen. */
    fun refresh() {
        if (paused || disposed || act.isFinishing || act.isDestroyed || loading) return
        main.removeCallbacks(tick)
        loading = true
        try {
            bg.execute {
                val s = try { load() } catch (_: Throwable) { snapshot }
                main.post {
                    if (disposed) return@post
                    snapshot = s
                    loading = false
                    main.removeCallbacks(tick)
                    if (!paused) main.postDelayed(tick, POLL_MS)
                }
            }
        } catch (_: Throwable) {
            loading = false
        }
    }

    private fun load(): Snapshot {
        val sm = MediaStorageManager.getInstance(act)
        var used = 0L
        var total = 0L
        try {
            val st = StatFs(sm.mediaRoot.absolutePath)
            total = st.totalBytes
            used = total - st.availableBytes
        } catch (_: Throwable) {
        }
        val mgr = MediaServiceManager.getInstance(act)
        val services = ArrayList<Service>()
        val js = host.jellyfinState()
        services.add(Service("jellyfin", "Jellyfin", js, ""))
        for (id in listOf("radarr", "sonarr", "transmission", "prowlarr")) {
            val s = mgr?.getService(id) ?: continue
            if (!s.isInstalled) continue
            val st = s.state
            val state = when {
                st.isRunning -> 2
                st.isStarting -> 1
                st == ServiceState.STOPPING -> 4
                st == ServiceState.ERROR || st == ServiceState.FAILED || st == ServiceState.CRASH_LOOP_PROTECTION || st == ServiceState.BLOCKED -> 3
                else -> 0
            }
            val detail = if (state == 2) s.uptimeFormatted ?: "" else ""
            services.add(Service(id, s.displayName, state, detail))
        }
        stremioTile()?.let { services.add(it) }
        var downloads: DownloadTotals? = null
        if (services.any { it.id == "transmission" && it.state == 2 }) {
            try {
                val ts = sm.queryTransmissionTorrents().filter { it.percentDone < 1.0 && !it.isSeeding }
                if (ts.isNotEmpty()) downloads = DownloadTotals.of(ts.map { Triple(it.sizeWhenDone, it.leftUntilDone, it.rateDownload) })
            } catch (_: Throwable) {
            }
        }
        val perf = try { stats.sample() } catch (_: Throwable) { PerfSample() }
        val running = services.filter { it.state == 2 }.map { it.id }.toSet()
        val ordered = ServiceTiles.order(services, ServiceTiles.orderMode(act), ServiceTiles.custom(act),
            { it.id }, { tr(ServiceLooks.title(it.id)) }, { it.state == 2 })
        readQueues(running)
        return Snapshot(used, total, ordered, downloads, perf, waitingImports, held, true, ServiceTiles.layout(act))
    }

    private var waitingImports = 0
    private var held = emptyMap<String, Int>()
    private var queuesAt = 0L

    /** What waits in the queues of Radarr / Sonarr, for an import or for a 1080p release; asked at most once a minute. */
    private fun readQueues(running: Set<String>) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (queuesAt != 0L && now - queuesAt < 60_000L) return
        queuesAt = now
        val queues = listOf(ArrManualImport.RADARR, ArrManualImport.SONARR).filter { it in running }
            .mapNotNull { id -> runCatching { id to BlockedImports.of(act, id).queue() }.getOrNull() }
        waitingImports = queues.sumOf { (_, queue) -> ArrManualImport.waiting(queue).size }
        held = queues.associate { (id, queue) -> id to Wait1080.held(queue) }.filterValues { it > 0 }
    }

    /** The Stremio & Nuvio addon as one more tile: running, stopped, or not installed (tap to add it). */
    private fun stremioTile(): Service? = try {
        val am = AddonManager.get(act)
        val id = AddonManager.STREMIO
        val installed = am.installedVersion(id) != null && !am.isRemoved(id)
        val running = installed && am.addon(id)?.isRunning == true
        Service(STREMIO_TILE, "", if (running) 2 else 0, "", if (installed) null else "Add")
    } catch (_: Throwable) {
        null
    }

    companion object {
        const val STREMIO_TILE = "stremio"
        private const val POLL_MS = 4000L
    }
}

internal fun stateColor(state: Int): Color = when (state) {
    2 -> Jx.ok
    1, 4 -> Jx.warn
    3 -> Jx.bad
    else -> Jx.muted
}

internal fun stateText(state: Int): String = tr(
    when (state) {
        2 -> "On"
        1 -> "Starting"
        3 -> "Failed"
        4 -> "Stopping"
        else -> "Off"
    },
)

@Composable
internal fun Dashboard(s: HomeDashboard.Snapshot, host: HomeDashboard.Host) {
    Column(Modifier.fillMaxWidth()) {
        s.downloads?.let {
            DownloadsBar(it, host::openDownloads)
            Spacer(Modifier.height(8.dp))
        }
        if (s.pendingImports > 0) {
            Waiting(R.drawable.ic_warning, Jx.warn, tr("Finished, but not in your library yet") + " (${s.pendingImports})",
                tr("Tap to choose where they go."), host::openMedia)
            Spacer(Modifier.height(8.dp))
        }
        s.held.keys.firstOrNull()?.let { service ->
            Waiting(R.drawable.ic_history, Jx.muted, tr("Waiting for 1080p") + " (${s.held.values.sum()})",
                F.tf("Only 720p is out yet. It is downloaded if no 1080p comes within {0} hours.", Wait1080.HOURS)) { host.openQueue(service) }
            Spacer(Modifier.height(8.dp))
        }
        ServiceGrid(s.services, s.tileLayout, host)
        PhoneLoad(s)
    }
}

/** Every unfinished download summed into one bar. */
@Composable
private fun DownloadsBar(d: DownloadTotals, onClick: () -> Unit) {
    val color = Jx.section(AppTheme.DOWNLOADS)
    JxCard(Modifier.fillMaxWidth(), onClick = onClick, fill = Jx.sectionFill(AppTheme.DOWNLOADS)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.ic_downloads, color, 24.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(F.tf("Downloading {0}", F.tf(if (d.count == 1) "{0} file" else "{0} files", d.count)), color = Jx.text, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Caption(if (d.rate <= 0) tr("Waiting for a source")
                    else dot(ltr(Fmt.bytes(d.rate) + "/s"), if (d.etaSeconds >= 0) F.tf("{0} left", F.duration(d.etaSeconds)) else null))
            }
            Spacer(Modifier.width(12.dp))
            Text(ltr("${(d.fraction * 100).toInt()}%"), color = Jx.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(12.dp))
        ProgressLine(d.fraction, height = 8.dp, color = if (d.rate > 0) color else Jx.muted)
    }
}

/** What waits in Radarr / Sonarr: files they could not place by themselves, or titles whose 1080p release is not out yet. */
@Composable
private fun Waiting(icon: Int, color: Color, title: String, text: String, onClick: () -> Unit) {
    JxCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon, color, 24.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Caption(text, maxLines = 4)
            }
            Chevron()
        }
    }
}

/**
 * Service tiles in the layout chosen in Settings > Appearance ([ServiceTiles]): two columns, up to three that fill the
 * width, a fixed three-column grid, or a list.
 */
@Composable
private fun ServiceGrid(services: List<HomeDashboard.Service>, layout: Int, host: HomeDashboard.Host) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = maxWidth.value / LocalDensity.current.fontScale
        val effective = ServiceTiles.adaptiveLayout(layout, available)
        if (effective == ServiceTiles.LAYOUT_LIST) ServiceList(services, host) else TileRows(services, effective, host)
    }
}

private fun open(sv: HomeDashboard.Service, host: HomeDashboard.Host) =
    if (sv.id == HomeDashboard.STREMIO_TILE) host.openAddons() else host.openService(sv.id)

@Composable
private fun TileRows(services: List<HomeDashboard.Service>, layout: Int, host: HomeDashboard.Host) {
    // Without cards there is nothing between two tiles: more air instead.
    val gap = if (AppTheme.getSurface() == AppTheme.SURFACE_OPEN) 24.dp else 8.dp
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        var from = 0
        ServiceTiles.rows(services.size, layout).forEach { n ->
            val row = services.subList(from, from + n)
            from += n
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                row.forEach { sv -> Tile(sv, Modifier.weight(1f), narrow = n > 2 || layout == ServiceTiles.LAYOUT_GRID) { open(sv, host) } }
                if (layout == ServiceTiles.LAYOUT_GRID) repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private fun tileStatusColor(sv: HomeDashboard.Service): Color = when {
    sv.status != null -> Jx.accent
    sv.state == 3 -> Jx.bad
    sv.state == 1 || sv.state == 4 -> Jx.warn
    else -> Jx.muted
}

/** "Radarr · Running"; a narrow tile keeps the state only, its icon and title already say which one it is. */
private fun tileNote(sv: HomeDashboard.Service, narrow: Boolean = false): String =
    dot(if (narrow) null else sv.name, if (sv.status != null) tr(sv.status) else stateText(sv.state))

@Composable
private fun Tile(sv: HomeDashboard.Service, modifier: Modifier, narrow: Boolean, open: () -> Unit) {
    val section = ServiceLooks.section(sv.id)
    Column(
        modifier.jxSurface(jxShape(22), Jx.sectionFill(section)).clickable(role = Role.Button, onClick = open)
            .padding(horizontal = if (AppTheme.getSurface() == AppTheme.SURFACE_OPEN) 4.dp else if (narrow) 12.dp else 16.dp, vertical = 14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Glyph(ServiceLooks.glyph(sv.id), Jx.section(section), 26.dp)
            Spacer(Modifier.weight(1f))
            if (sv.status == null) StatusDot(stateColor(sv.state))
        }
        Spacer(Modifier.height(10.dp))
        Text(tr(ServiceLooks.title(sv.id)), color = Jx.text, fontSize = if (narrow) 14.sp else 16.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(tileNote(sv, narrow), color = tileStatusColor(sv), fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One card with a row per service. */
@Composable
private fun ServiceList(services: List<HomeDashboard.Service>, host: HomeDashboard.Host) {
    JxCard(Modifier.fillMaxWidth(), padding = 4.dp) {
        services.forEachIndexed { i, sv ->
            if (i > 0) JxDivider(Modifier.padding(horizontal = 12.dp))
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open(sv, host) }.heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(ServiceLooks.glyph(sv.id), Jx.section(ServiceLooks.section(sv.id)), 26.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr(ServiceLooks.title(sv.id)), color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(tileNote(sv), color = tileStatusColor(sv), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (sv.detail.isNotEmpty()) Caption(tr(sv.detail))
                Spacer(Modifier.width(8.dp))
                if (sv.status == null) StatusDot(stateColor(sv.state)) else Chevron()
            }
        }
    }
}

/** How the phone is doing: three figures, and the rest of them when tapped. */
@Composable
private fun PhoneLoad(s: HomeDashboard.Snapshot) {
    var open by rememberSaveable { mutableStateOf(false) }
    val p = s.perf
    val memory = if (p.memTotal > 0) p.memUsed.toFloat() / p.memTotal else -1f
    val used = if (s.storageTotal > 0) s.storageUsed.toFloat() / s.storageTotal else -1f
    val hot = p.tempC != null && p.tempC >= 45f
    SectionLabel(tr("This phone"))
    JxCard(Modifier.fillMaxWidth(), onClick = { open = !open }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Figure(tr("CPU"), if (p.cpuPercent >= 0) "${p.cpuPercent}%" else "—", level(p.cpuPercent / 100f, 0.6f, 0.85f), Modifier.weight(1f))
            Figure(tr("Memory"), if (memory >= 0) "${(memory * 100).toInt()}%" else "—", level(memory, 0.8f, 0.9f), Modifier.weight(1f))
            Figure(tr("Free space"), if (s.storageTotal > 0) Fmt.bytes(s.storageTotal - s.storageUsed) else "—", level(used, 0.9f, 0.95f), Modifier.weight(1.3f))
        }
        if (hot && !open) {
            Spacer(Modifier.height(12.dp))
            Text(F.tf("The battery is hot: {0}", "${p.tempC?.toInt()}°C"), color = Jx.bad, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        if (open) {
            Spacer(Modifier.height(16.dp))
            Sparkline(p.cpuHistory, Jx.accent, Modifier.fillMaxWidth().height(48.dp))
            Spacer(Modifier.height(8.dp))
            Fact(tr("Memory in use"), if (p.memTotal > 0) Fmt.bytes(p.memUsed) + " / " + Fmt.bytes(p.memTotal) else "—")
            Fact(tr("Storage in use"), if (s.storageTotal > 0) Fmt.bytes(s.storageUsed) + " / " + Fmt.bytes(s.storageTotal) else "—")
            Fact(tr("Battery temperature"), p.tempC?.let { "${it.toInt()}°C" } ?: "—", if (hot) Jx.bad else Jx.text)
            Fact(tr("Download speed"), shortRate(p.rxRate))
            Fact(tr("Upload speed"), shortRate(p.txRate))
        }
    }
}

@Composable
private fun level(value: Float, warn: Float, bad: Float): Color = if (value >= bad) Jx.bad else if (value >= warn) Jx.warn else Jx.text

@Composable
private fun Figure(label: String, value: String, color: Color, modifier: Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(ltr(value), color = color, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, color = Jx.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Fact(label: String, value: String, color: Color = Jx.text) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Jx.text2, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(ltr(value), color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

internal fun shortRate(b: Long): String = when {
    b < 0 -> "—"
    b >= 1_000_000_000 -> String.format(java.util.Locale.ROOT, "%.1f GB/s", b / 1_000_000_000.0)
    b >= 1_000_000 -> String.format(java.util.Locale.ROOT, "%.1f MB/s", b / 1_000_000.0)
    b >= 1_000 -> "${b / 1_000} KB/s"
    else -> "${b} B/s"
}

@Composable
private fun Sparkline(values: List<Int>, color: Color, modifier: Modifier) {
    val track = Jx.line
    Canvas(modifier) {
        drawLine(track, Offset(0f, size.height - 1f), Offset(size.width, size.height - 1f), 1f)
        if (values.size < 2) return@Canvas
        val max = maxOf(25, values.maxOrNull() ?: 0).toFloat()
        val step = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            // In RTL the newest reading stays on the trailing edge like the rest of the card's content.
            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - i * step else i * step
            val y = size.height - 2f - (v / max) * (size.height - 4f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
