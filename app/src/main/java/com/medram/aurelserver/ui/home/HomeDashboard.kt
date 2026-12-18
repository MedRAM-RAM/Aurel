package com.medram.aurelserver.ui.home

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.TextStyle
import com.medram.aurelserver.ui.design.jxShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import com.medram.aurelserver.ui.F
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.ComposeView
import com.medram.aurelserver.MediaStorageManager
import com.termux.R
import com.medram.aurelserver.model.ServiceState
import com.medram.aurelserver.services.AddonManager
import com.medram.aurelserver.services.ArrManualImport
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.services.SonarrApi
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.ProgressLine
import com.medram.aurelserver.ui.design.StatusDot
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.util.Fmt
import java.util.concurrent.Executors

/**
 * The Home tab's dashboard (the "control room" layout): the phone's load and storage, every unfinished download
 * summed into one bar, the files waiting for the user and a small tile per service. Hosted in the View-based Home tab as a ComposeView;
 * the Jellyfin controls (start, stop, open) and the connect card stay below it.
 */
class HomeDashboard(private val act: Activity, private val host: Host) {

    /** What the dashboard needs from the activity. */
    interface Host {
        /** 0 = stopped, 1 = starting, 2 = running, 3 = failed, 4 = stopping. */
        fun jellyfinState(): Int
        fun openService(id: String)
        fun openDownloads()
        fun openMedia()
        /** Settings > Addons (the Stremio tile). */
        fun openAddons()
        /** One of [QuickAction] for a service, from the tile's pop-up. */
        fun serviceAction(id: String, action: String)
    }

    class Service(val id: String, val name: String, val icon: Int, val state: Int, val detail: String, val status: String? = null)
    class Snapshot(
        val storageUsed: Long = 0,
        val storageTotal: Long = 0,
        val services: List<Service> = emptyList(),
        val downloads: DownloadTotals? = null,
        val perf: PerfSample = PerfSample(),
        /** Radarr / Sonarr downloads that finished but wait for an import. */
        val pendingImports: Int = 0,
        val loaded: Boolean = false,
        /** One of [ServiceTiles] LAYOUT_*. */
        val tileLayout: Int = ServiceTiles.LAYOUT_BALANCED,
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
        val port = m?.defaultPort ?: 8096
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
        services.add(Service("jellyfin", "Jellyfin", R.drawable.logo_jellyfin, js, ""))
        for ((id, icon) in listOf(
            "sonarr" to R.drawable.logo_sonarr, "radarr" to R.drawable.logo_radarr,
            "prowlarr" to R.drawable.logo_prowlarr, "transmission" to com.medram.aurelserver.ui.ServiceLooks.iconRes("transmission"),
        )) {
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
            services.add(Service(id, s.displayName, icon, state, detail))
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
            { it.id }, { it.name }, { it.state == 2 })
        return Snapshot(used, total, ordered, downloads, perf, waitingImports(running), true, ServiceTiles.layout(act))
    }

    @Volatile private var waitingCount = 0
    @Volatile private var waitingAt = 0L

    /** Queue items of Radarr / Sonarr that wait for an import, asked at most once a minute. */
    private fun waitingImports(running: Set<String>): Int {
        val now = android.os.SystemClock.elapsedRealtime()
        if (waitingAt != 0L && now - waitingAt < 60_000L) return waitingCount
        waitingAt = now
        var n = 0
        if ("radarr" in running) n += runCatching { ArrManualImport.waiting(RadarrApi.get(act).queue(1, 200)).size }.getOrDefault(0)
        if ("sonarr" in running) n += runCatching { ArrManualImport.waiting(SonarrApi.get(act).queue(1, 200)).size }.getOrDefault(0)
        waitingCount = n
        return n
    }

    /** The Stremio & Nuvio addon as one more tile: running, stopped, or not installed (tap to add it). */
    private fun stremioTile(): Service? = try {
        val am = AddonManager.get(act)
        val id = AddonManager.STREMIO
        val installed = am.installedVersion(id) != null && !am.isRemoved(id)
        val running = installed && am.addon(id)?.isRunning == true
        Service(STREMIO_TILE, "Stremio", R.drawable.logo_stremio_addon, if (running) 2 else 0, "",
            if (installed) null else "Add")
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
        2 -> "Running"
        1 -> "Starting"
        3 -> "Failed"
        4 -> "Stopping"
        else -> "Stopped"
    },
)

@Composable
internal fun Dashboard(s: HomeDashboard.Snapshot, host: HomeDashboard.Host) {
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        if (s.downloads != null) CompactPerformanceCard(s) else PerformanceCard(s)
        s.downloads?.let { d ->
            Spacer(Modifier.height(10.dp))
            DownloadsBar(d, host::openDownloads)
        }
        if (s.pendingImports > 0) {
            Spacer(Modifier.height(10.dp))
            JxCard(onClick = host::openMedia, padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(Jx.warn, 10.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${s.pendingImports} " + tr("downloads wait for an import"),
                            color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Caption(tr("Radarr / Sonarr did not import them: open Import"))
                    }
                    Text(if (LocalLayoutDirection.current == LayoutDirection.Rtl) "‹" else "›", color = Jx.muted, fontSize = 20.sp)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(tr("Services"), Modifier.weight(1f), color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            // The optional Add tile is an installation shortcut, not an offline service.
            val installed = s.services.filter { it.status == null }
            val running = installed.count { it.state == 2 }
            val failed = installed.count { it.state == 3 }
            if (failed > 0) {
                Caption("$failed " + tr("Failed"), color = Jx.bad)
                Spacer(Modifier.width(8.dp))
            }
            if (installed.isNotEmpty()) {
                Text(
                    ltr("$running / ${installed.size}") + " " + tr("active"),
                    Modifier.background(Jx.accentSoft, jxShape(12)).padding(horizontal = 10.dp, vertical = 4.dp),
                    color = Jx.onAccentSoft, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                )
            }
        }
        ServiceGrid(s.services, s.tileLayout, host)
    }
}

// Keep pairs of numbers and Latin units together in a right-to-left paragraph.
private fun ltr(value: String) = "\u2066$value\u2069"

private val Mono = FontFamily.Monospace

@Composable
private fun CompactPerformanceCard(s: HomeDashboard.Snapshot) {
    val p = s.perf
    val memory = if (p.memTotal > 0) "${(p.memUsed * 100 / p.memTotal)}%" else "—"
    JxCard(Modifier.fillMaxWidth(), padding = 12.dp) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Metric(tr("CPU"), if (p.cpuPercent >= 0) "${p.cpuPercent}%" else "—", Jx.accent, Modifier.weight(1f))
            Metric(tr("Memory"), memory, Jx.text, Modifier.weight(1f))
            Metric(tr("Battery temperature"), p.tempC?.let { "${it.toInt()}°C" } ?: "—", Jx.text, Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Metric("↓ " + tr("Download"), shortRate(p.rxRate), Jx.text, Modifier.weight(1f), valueSize = 12.sp)
            Metric("↑ " + tr("Upload"), shortRate(p.txRate), Jx.text, Modifier.weight(1f), valueSize = 12.sp)
            Metric(tr("Storage"), if (s.storageTotal > 0) ltr(Fmt.bytes(s.storageUsed) + " / " + Fmt.bytes(s.storageTotal)) else "—", Jx.text, Modifier.weight(1f), valueSize = 12.sp)
        }
    }
}

/** Load of the phone at a glance: CPU, memory, temperature, network, a CPU trace and the storage bar. */
@Composable
private fun PerformanceCard(s: HomeDashboard.Snapshot) {
    val p = s.perf
    val memF = if (p.memTotal > 0) p.memUsed.toFloat() / p.memTotal else 0f
    val t = p.tempC
    val cpuColor = when {
        p.cpuPercent >= 85 -> Jx.bad
        p.cpuPercent >= 60 -> Jx.warn
        else -> Jx.accent
    }
    JxCard(Modifier.fillMaxWidth(), padding = 16.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Caption(tr("CPU") + " · " + tr("app and services"), color = Jx.text2)
                Text(if (p.cpuPercent >= 0) "${p.cpuPercent}%" else "—",
                    color = cpuColor, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = Mono)
            }
            Spacer(Modifier.width(12.dp))
            Sparkline(p.cpuHistory, cpuColor, Modifier.weight(1f).height(48.dp))
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Metric(tr("Memory"), if (p.memTotal > 0) "${(memF * 100).toInt()}%" else "—",
                if (memF > 0.9f) Jx.bad else if (memF > 0.8f) Jx.warn else Jx.text, Modifier.weight(1f),
                if (p.memTotal > 0) ltr(Fmt.bytes(p.memUsed) + " / " + Fmt.bytes(p.memTotal)) else null)
            Metric(tr("Battery temperature"), if (t != null) "${t.toInt()}°C" else "—",
                if (t != null && t >= 45f) Jx.bad else if (t != null && t >= 40f) Jx.warn else Jx.text,
                Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Metric("↓ " + tr("Download"), shortRate(p.rxRate), Jx.text, Modifier.weight(1f), valueSize = 12.sp)
            Metric("↑ " + tr("Upload"), shortRate(p.txRate), Jx.text, Modifier.weight(1f), valueSize = 12.sp)
        }
        Spacer(Modifier.height(14.dp))
        val f = if (s.storageTotal > 0) s.storageUsed.toFloat() / s.storageTotal else 0f
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Caption(tr("Storage"), modifier = Modifier.weight(1f))
            Text(
                if (s.storageTotal > 0) ltr(Fmt.bytes(s.storageUsed) + " / " + Fmt.bytes(s.storageTotal)) else "—",
                color = Jx.text2, fontSize = 12.sp, fontFamily = Mono,
            )
        }
        Spacer(Modifier.height(6.dp))
        ProgressLine(f, height = 8.dp, color = if (f > 0.9f) Jx.bad else if (f > 0.75f) Jx.warn else Jx.accent)
        if (s.storageTotal > 0) {
            Spacer(Modifier.height(4.dp))
            Caption(ltr(Fmt.bytes(s.storageTotal - s.storageUsed)) + " " + tr("free"), size = 11.sp)
        }
    }
}

@Composable
private fun Metric(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier,
    detail: String? = null,
    valueSize: TextUnit = 16.sp,
) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Caption(label, color = Jx.text2)
        Text(value, color = color, fontSize = valueSize, fontWeight = FontWeight.SemiBold,
            style = TextStyle(textDirection = TextDirection.Ltr), maxLines = 2)
        if (detail != null) Caption(detail, size = 11.sp)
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
        val rtl = layoutDirection == LayoutDirection.Rtl
        val fill = Path().apply {
            addPath(path)
            lineTo(if (rtl) 0f else size.width, size.height)
            lineTo(if (rtl) size.width else 0f, size.height)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.24f), Color.Transparent)))
        drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Every unfinished download summed into one bar. */
@Composable
private fun DownloadsBar(d: DownloadTotals, onClick: () -> Unit) {
    JxCard(padding = 14.dp, onClick = onClick) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Downloads"), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Caption("${d.count} " + tr("active"), modifier = Modifier.weight(1f))
            Text("${(d.fraction * 100).toInt()}%", color = Jx.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = Mono)
        }
        Spacer(Modifier.height(8.dp))
        ProgressLine(d.fraction, height = 8.dp, color = if (d.rate > 0) Jx.accent else Jx.muted)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(ltr(Fmt.bytes(d.done) + " / " + Fmt.bytes(d.size)), color = Jx.muted, fontSize = 12.sp, fontFamily = Mono,
                modifier = Modifier.weight(1f))
            Caption(
                if (d.rate > 0) ltr("↓ " + Fmt.bytes(d.rate) + "/s") + (if (d.etaSeconds >= 0) " · " + F.duration(d.etaSeconds) + " " + tr("left") else "")
                else tr("Waiting"),
            )
        }
    }
}

/**
 * Service tiles in the layout chosen in Settings > Appearance ([ServiceTiles]): rows that fill the width whatever
 * the count, a fixed three-column grid, two columns of short tiles, or a list.
 */
@Composable
private fun ServiceGrid(services: List<HomeDashboard.Service>, layout: Int, host: HomeDashboard.Host) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = maxWidth.value / LocalDensity.current.fontScale
        val effective = ServiceTiles.adaptiveLayout(layout, available)
        TileRows(services, effective, host)
    }
}

@Composable
private fun TileRows(services: List<HomeDashboard.Service>, layout: Int, host: HomeDashboard.Host) {
    val rows = ServiceTiles.rows(services.size, layout)
    val gap = if (layout == ServiceTiles.LAYOUT_LIST) 6.dp else 8.dp
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        var from = 0
        rows.forEach { n ->
            val row = services.subList(from, from + n)
            from += n
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { sv ->
                    val open = { if (sv.id == HomeDashboard.STREMIO_TILE) host.openAddons() else host.openService(sv.id) }
                    val m = Modifier.weight(1f)
                    when (layout) {
                        ServiceTiles.LAYOUT_COMPACT -> CompactTile(sv, m, open)
                        ServiceTiles.LAYOUT_LIST -> ListTile(sv, m, open)
                        else -> Tile(sv, m, wide = n < 3 && layout == ServiceTiles.LAYOUT_BALANCED, open = open)
                    }
                }
                if (layout == ServiceTiles.LAYOUT_GRID) repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private fun tileStatusColor(sv: HomeDashboard.Service): Color = if (sv.status != null) Jx.accent else stateColor(sv.state)

private fun tileStatus(sv: HomeDashboard.Service): String = tr(sv.status ?: stateText(sv.state))

@Composable
private fun Tile(sv: HomeDashboard.Service, modifier: Modifier, wide: Boolean, open: () -> Unit) {
    JxCard(modifier.heightIn(min = 96.dp), padding = 12.dp, onClick = open) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(sv.icon), contentDescription = null, modifier = Modifier.size(if (wide) 28.dp else 24.dp))
            Spacer(Modifier.weight(1f))
            StatusDot(tileStatusColor(sv))
        }
        Spacer(Modifier.height(10.dp))
        Text(sv.name, color = Jx.text, fontSize = if (wide) 14.sp else 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        val status = if (wide && sv.detail.isNotEmpty()) tileStatus(sv) + " · " + sv.detail else tileStatus(sv)
        Text(status, color = if (sv.status != null) Jx.accent else Jx.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CompactTile(sv: HomeDashboard.Service, modifier: Modifier, open: () -> Unit) {
    JxCard(modifier.heightIn(min = 64.dp), padding = 0.dp, onClick = open) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(sv.icon), contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(sv.name, color = Jx.text, fontSize = if (sv.name.length > 10) 12.sp else 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tileStatus(sv), color = if (sv.status != null) Jx.accent else Jx.muted, fontSize = 11.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            StatusDot(tileStatusColor(sv))
        }
    }
}

@Composable
private fun ListTile(sv: HomeDashboard.Service, modifier: Modifier, open: () -> Unit) {
    JxCard(modifier.heightIn(min = 64.dp), padding = 0.dp, onClick = open) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(sv.icon), contentDescription = null, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(sv.name, color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sv.detail.isNotEmpty()) Caption(sv.detail, size = 11.sp)
            }
            Spacer(Modifier.width(6.dp))
            StatusDot(tileStatusColor(sv))
            Spacer(Modifier.width(6.dp))
            Text(tileStatus(sv), color = if (sv.status != null) Jx.accent else Jx.text2, fontSize = 12.sp, maxLines = 1)
            Spacer(Modifier.width(6.dp))
            Text(if (LocalLayoutDirection.current == LayoutDirection.Rtl) "‹" else "›", color = Jx.muted, fontSize = 20.sp)
        }
    }
}
