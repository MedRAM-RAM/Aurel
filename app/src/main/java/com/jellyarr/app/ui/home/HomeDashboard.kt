package com.jellyarr.app.ui.home

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import androidx.compose.foundation.Image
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.ComposeView
import com.jellyarr.app.MediaStorageManager
import com.termux.R
import com.jellyarr.app.model.ServiceState
import com.jellyarr.app.services.AutoImport
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.ui.design.Caption
import com.jellyarr.app.ui.design.Jx
import com.jellyarr.app.ui.design.JxCard
import com.jellyarr.app.ui.design.JxTheme
import com.jellyarr.app.ui.design.ProgressLine
import com.jellyarr.app.ui.design.RingGauge
import com.jellyarr.app.ui.design.SectionLabel
import com.jellyarr.app.ui.design.StatusDot
import com.jellyarr.app.ui.design.tr
import com.jellyarr.app.util.Fmt
import java.util.concurrent.Executors

/**
 * The top of the Home tab in the control-center design: storage at a glance, one tile per service with its state,
 * the downloads running now and the files waiting for the user. Hosted in the View-based Home tab as a ComposeView;
 * the Jellyfin controls (start, stop, open) and the connect card stay below it.
 */
class HomeDashboard(private val act: Activity, private val host: Host) {

    /** What the dashboard needs from the activity. */
    interface Host {
        /** 0 = stopped, 1 = starting, 2 = running. */
        fun jellyfinState(): Int
        fun openService(id: String)
        fun openDownloads()
        fun openMedia()
    }

    class Service(val id: String, val name: String, val icon: Int, val state: Int, val detail: String)
    class Download(val name: String, val fraction: Float, val rate: Long, val stalled: Boolean)
    class Snapshot(
        val storageUsed: Long = 0,
        val storageTotal: Long = 0,
        val services: List<Service> = emptyList(),
        val downloads: List<Download> = emptyList(),
        val downloadsTotal: Int = 0,
        val pendingImports: Int = 0,
        val importStatus: String = "",
        val loaded: Boolean = false,
    )

    private var snapshot by mutableStateOf(Snapshot())
    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor { r -> Thread(r, "home-dashboard").apply { isDaemon = true } }
    @Volatile private var loading = false

    val view: ComposeView = ComposeView(act).apply {
        setContent { JxTheme { Dashboard(snapshot, host) } }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!view.isShown || act.isFinishing) return
            refresh()
            main.postDelayed(this, POLL_MS)
        }
    }

    /** Re-reads everything now and keeps doing it every few seconds while the dashboard is on screen. */
    fun refresh() {
        main.removeCallbacks(tick)
        main.postDelayed(tick, POLL_MS)
        if (loading) return
        loading = true
        try {
            bg.execute {
                val s = try { load() } catch (_: Throwable) { snapshot }
                main.post {
                    snapshot = s
                    loading = false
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
            "prowlarr" to R.drawable.logo_prowlarr, "transmission" to R.drawable.logo_transmission,
        )) {
            val s = mgr?.getService(id) ?: continue
            if (!s.isInstalled) continue
            val st = s.state
            val state = when {
                st.isRunning -> 2
                st.isStarting || st == ServiceState.STOPPING -> 1
                st == ServiceState.ERROR || st == ServiceState.FAILED || st == ServiceState.CRASH_LOOP_PROTECTION || st == ServiceState.BLOCKED -> 3
                else -> 0
            }
            val detail = if (state == 2) s.uptimeFormatted ?: "" else ""
            services.add(Service(id, s.displayName, icon, state, detail))
        }
        var downloads = emptyList<Download>()
        var dlTotal = 0
        if (services.any { it.id == "transmission" && it.state == 2 }) {
            try {
                val ts = sm.queryTransmissionTorrents().filter { it.percentDone < 1.0 }
                dlTotal = ts.size
                downloads = ts.sortedByDescending { it.rateDownload }.take(3).map {
                    Download(it.name ?: "", it.percentDone.toFloat(), it.rateDownload, it.rateDownload <= 0)
                }
            } catch (_: Throwable) {
            }
        }
        return Snapshot(used, total, services, downloads, dlTotal, AutoImport.pendingCount(act), AutoImport.status(), true)
    }

    private companion object {
        const val POLL_MS = 4000L
    }
}

private fun stateColor(state: Int): Color = when (state) {
    2 -> Jx.ok
    1 -> Jx.warn
    3 -> Jx.bad
    else -> Jx.muted
}

private fun stateText(state: Int): String = tr(
    when (state) {
        2 -> "Running"
        1 -> "Starting"
        3 -> "Failed"
        else -> "Stopped"
    },
)

@Composable
private fun Dashboard(s: HomeDashboard.Snapshot, host: HomeDashboard.Host) {
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        StorageCard(s)
        if (s.pendingImports > 0 || s.importStatus.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            JxCard(onClick = host::openMedia, padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(if (s.importStatus.isNotEmpty()) Jx.accent else Jx.warn, 10.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (s.importStatus.isNotEmpty()) tr(s.importStatus) else "${s.pendingImports} " + tr("files are waiting for you"),
                            color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Caption(tr("Finished downloads that need a decision"))
                    }
                    Text("›", color = Jx.muted, fontSize = 20.sp)
                }
            }
        }
        SectionLabel(tr("Services"))
        ServiceGrid(s.services, host)
        if (s.downloadsTotal > 0) {
            SectionLabel(tr("Downloads in progress"), action = tr("View all"), onAction = host::openDownloads)
            JxCard(padding = 14.dp, onClick = host::openDownloads) {
                s.downloads.forEachIndexed { i, d ->
                    if (i > 0) Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(d.name, color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Caption("${(d.fraction * 100).toInt()}% · " + if (d.stalled) tr("Waiting") else Fmt.bytes(d.rate) + "/s")
                    }
                    Spacer(Modifier.height(6.dp))
                    ProgressLine(d.fraction, color = if (d.stalled) Jx.muted else Jx.accent)
                }
                if (s.downloadsTotal > s.downloads.size) {
                    Spacer(Modifier.height(10.dp))
                    Caption("+${s.downloadsTotal - s.downloads.size} " + tr("more"))
                }
            }
        }
    }
}

@Composable
private fun StorageCard(s: HomeDashboard.Snapshot) {
    JxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val f = if (s.storageTotal > 0) s.storageUsed.toFloat() / s.storageTotal else 0f
            RingGauge(f, if (s.storageTotal > 0) "${(f * 100).toInt()}%" else "—",
                color = if (f > 0.9f) Jx.bad else if (f > 0.75f) Jx.warn else Jx.accent)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Caption(tr("Storage"), size = 13.sp)
                Text(
                    if (s.storageTotal > 0) Fmt.bytes(s.storageUsed) + " / " + Fmt.bytes(s.storageTotal) else "—",
                    color = Jx.text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                )
                if (s.storageTotal > 0) Caption(Fmt.bytes(s.storageTotal - s.storageUsed) + " " + tr("free"))
            }
        }
    }
}

@Composable
private fun ServiceGrid(services: List<HomeDashboard.Service>, host: HomeDashboard.Host) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        services.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { sv ->
                    JxCard(Modifier.weight(1f), padding = 12.dp, onClick = { host.openService(sv.id) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(painterResource(sv.icon), contentDescription = null, modifier = Modifier.size(26.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(sv.name, color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    StatusDot(stateColor(sv.state))
                                    Spacer(Modifier.width(6.dp))
                                    Caption(stateText(sv.state) + if (sv.detail.isNotEmpty()) " · ${sv.detail}" else "")
                                }
                            }
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}
