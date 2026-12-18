package com.medram.aurelserver.settings

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.services.AutomationPrefs
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.design.Badge
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.SectionLabel
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/**
 * Settings > Sync: the full stack sync (what it links, which services take part, its live result with the services'
 * own reasons when something fails), the two automatic syncs, and the unified account card.
 */
class SyncSettings(private val kit: SettingsKit, private val accountCard: @Composable () -> Unit, private val onSynced: () -> Unit) {
    private val act = kit.act
    private val mgr get() = MediaServiceManager.getInstance(act)

    private var running by mutableStateOf(false)
    private var result by mutableStateOf<Pair<Boolean, String>?>(null)
    private val lines = mutableStateListOf<String>()
    private var tick by mutableIntStateOf(0)

    fun build(): View = ComposeView(act).apply { setContent { JxTheme { Section() } } }

    /** The section came on screen: re-read which services run. */
    fun refresh() {
        tick++
    }

    /** Screenshot tests: show a finished run without starting one. */
    internal fun preview(steps: List<String>, ok: Boolean, message: String) {
        lines.clear()
        lines.addAll(steps)
        result = ok to message
    }

    private fun runSync() {
        if (running) return
        running = true
        result = null
        lines.clear()
        mgr.autoWireStack({ ok, message ->
            running = false
            result = ok to message
            tick++
            onSynced()
        }, { line -> lines.add(line) })
    }

    @Composable
    private fun Section() {
        tick // read: a change re-reads the services
        Column(Modifier.fillMaxWidth()) {
            SectionLabel(tr("Full sync"), Modifier.padding(start = 4.dp))
            JxCard(Modifier.fillMaxWidth()) {
                Text(tr("Links the running services to each other"), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Caption(tr("Only services that are installed and running take part."), modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
                for (item in listOf(
                    "Download folders and the Movies / TV libraries",
                    "The download client (Transmission or qBittorrent) signed in and linked to Radarr and Sonarr",
                    "Prowlarr indexers in Radarr and Sonarr",
                    "Media already on the phone added to Radarr / Sonarr",
                    "API keys and the Jellyfin connection",
                )) {
                    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
                        Text("•", color = Jx.accent, fontSize = 13.sp, modifier = Modifier.padding(end = 8.dp))
                        Text(tr(item), color = Jx.text2, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }
                Services()
                PillButton(
                    tr(if (running) "Syncing…" else "Run full sync"), { runSync() },
                    Modifier.fillMaxWidth().padding(top = 14.dp), style = PillStyle.PRIMARY, icon = R.drawable.ic_sync,
                    enabled = !running, busy = running,
                )
                Progress()
            }

            SectionLabel(tr("Automatic sync"), Modifier.padding(start = 4.dp))
            JxCard(Modifier.fillMaxWidth()) {
                var stack by remember { mutableStateOf(AutomationPrefs.isStackAutoSync(act)) }
                var account by remember { mutableStateOf(AutomationPrefs.isAccountAutoSync(act)) }
                SwitchLine(tr("Sync when a service starts or stops"),
                    tr("Runs the full sync by itself, in the background."), stack) {
                    stack = it
                    AutomationPrefs.setStackAutoSync(act, it)
                }
                JxDivider(Modifier.padding(vertical = 6.dp))
                SwitchLine(tr("Keep the account signed in everywhere"),
                    tr("Signs a service in with the unified account when it is not signed in yet."), account) {
                    account = it
                    AutomationPrefs.setAccountAutoSync(act, it)
                }
            }

            accountCard()
        }
    }

    @Composable
    private fun Services() {
        val ids = listOf("transmission" to com.medram.aurelserver.services.QBit.name(act), "radarr" to "Radarr", "sonarr" to "Sonarr", "prowlarr" to "Prowlarr")
        val installed = ids.mapNotNull { (id, name) ->
            runCatching { mgr.getService(id) }.getOrNull()?.takeIf { it.isInstalled }?.let { name to it.isRunning }
        }
        Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(jxShape(12)).background(Jx.inner).padding(12.dp)) {
            if (installed.isEmpty()) {
                Caption(tr("No companion services are installed."))
            }
            installed.forEachIndexed { i, (name, up) ->
                if (i > 0) JxDivider(Modifier.padding(vertical = 6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Badge(tr(if (up) "Running" else "Not running"), if (up) Jx.ok else Jx.muted)
                }
            }
        }
    }

    @Composable
    private fun Progress() {
        if (lines.isEmpty() && result == null && !running) return
        Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(jxShape(12)).background(Jx.inner).padding(12.dp)) {
            if (running && lines.isEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Jx.accent)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Starting…"), color = Jx.accent, fontSize = 12.5.sp)
                }
            }
            // The steps are English log lines: keep them left to right even in Arabic.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                SelectionContainer {
                    Column(Modifier.fillMaxWidth()) {
                        for (l in lines) Line(l)
                    }
                }
            }
            result?.let { (ok, msg) ->
                JxDivider(Modifier.padding(vertical = 8.dp))
                Text((if (ok) "✓ " else "✗ ") + tr(msg), color = if (ok) Jx.ok else Jx.bad, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    @Composable
    private fun Line(l: String) {
        val color: Color = when {
            l.startsWith("✓") -> Jx.ok
            l.startsWith("✗") -> Jx.bad
            l.startsWith("•") -> Jx.warn
            else -> Jx.muted
        }
        Text(l, color = color, fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 17.sp, modifier = Modifier.padding(vertical = 1.dp))
    }
}
