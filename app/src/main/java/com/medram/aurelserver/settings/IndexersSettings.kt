package com.medram.aurelserver.settings

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.I18n
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.StackPresets
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/**
 * Downloads & search sites > Search sites: the ready-made sites of [StackPresets]. The ones Prowlarr already has say so;
 * the others get a tick and are tested and added with the button. Removing a site is done in the Search sites screen.
 */
class IndexersSettings(private val kit: SettingsKit, private val onApplied: () -> Unit) {
    private val act = kit.act
    private val presets: StackPresets? = runCatching { StackPresets.load(act) }.getOrNull()

    private var inUse by mutableStateOf(emptySet<String>())
    private val chosen = mutableStateMapOf<String, Boolean>()
    private val failed = mutableStateMapOf<String, Boolean>()
    private var online by mutableStateOf(true)
    private var starting by mutableStateOf(false)
    private var adding by mutableStateOf(false)

    fun build(): View {
        read(true)
        return LinesPage(act) { presets?.let { Sites(it) } }.build()
    }

    /** What Prowlarr has now. On a server without any site the recommended ones are ticked. */
    private fun read(first: Boolean) {
        val p = presets ?: return
        kit.runBg {
            val have = runCatching { p.sitesInUse(act) }.getOrNull()
            kit.ui {
                online = have != null
                inUse = have ?: emptySet()
                if (first && inUse.isEmpty()) p.indexers.forEach { chosen[it.id] = it.recommended }
            }
        }
    }

    private fun start() {
        starting = true
        MediaServiceManager.getInstance(act).startService("prowlarr", act) {
            kit.ui {
                starting = false
                read(false)
            }
        }
    }

    private fun add(p: StackPresets) {
        val sel = StackPresets.Selection()
        chosen.filterValues { it }.keys.filterTo(sel.indexerIds) { it !in inUse }
        if (adding || sel.indexerIds.isEmpty()) return
        adding = true
        failed.clear()
        Thread({
            val sites = object : StackPresets.SiteLog {
                override fun line(s: String) = Unit
                override fun site(id: String, ok: Boolean) = act.runOnUiThread { if (ok) inUse = inUse + id else failed[id] = true }
            }
            val ok = runCatching { p.apply(act, sel, sites) }.getOrDefault(false)
            act.runOnUiThread {
                adding = false
                val added = sel.indexerIds.count { it in inUse }
                kit.toast(when {
                    ok -> F.tf("{0} sites were added.", added)
                    failed.isEmpty() -> I18n.tr("Nothing was added. Check that the search is on, then try again.")
                    else -> F.tf("{0} sites were added, {1} did not answer.", added, failed.size)
                }, false)
                if (!ok) read(false)
                onApplied()
            }
        }, "search-sites").start()
    }

    @Composable
    private fun Sites(p: StackPresets) {
        if (!online) Group {
            ResultLine("The search is off", if (starting) "Starting…" else "Turn it on to add sites.", false, if (starting) null else "Turn on") { start() }
        }
        Group("Sites to search", "Movies and Series look for every new title on these sites. To remove one, open Search sites from the menu.") {
            p.indexers.forEach { SiteLine(it) }
        }
        if (p.indexers.any { it.id !in inUse }) {
            val n = p.indexers.count { it.id !in inUse && chosen[it.id] == true }
            Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                PillButton(if (adding) tr("Testing the sites…") else F.tf("Add {0} sites", n), { add(p) }, Modifier.fillMaxWidth(),
                    style = PillStyle.PRIMARY, enabled = n > 0 && online && !adding, busy = adding)
                Caption(tr("Each site is tested first. One that does not answer is left out."), modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
            }
        }
    }

    @Composable
    private fun SiteLine(ix: StackPresets.Indexer) {
        val used = ix.id in inUse
        val on = chosen[ix.id] == true
        val waiting = adding && on && !used && failed[ix.id] != true
        val line = Modifier.fillMaxWidth()
            .then(if (used || adding) Modifier else Modifier.toggleable(on, role = Role.Checkbox) { chosen[ix.id] = it })
        Row(line.heightIn(min = 56.dp).padding(horizontal = LocalSide.current, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(ltr(ix.label), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                if (failed[ix.id] == true) Text(tr("Did not answer. Try again later."), color = Jx.warn, fontSize = 13.sp)
                else if (ix.note.isNotEmpty()) Text(tr(ix.note), color = Jx.muted, fontSize = 13.sp)
            }
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                when {
                    used -> Glyph(R.drawable.ic_check, Jx.ok, 24.dp, tr("In use"))
                    waiting -> CircularProgressIndicator(Modifier.size(20.dp), color = Jx.accent, strokeWidth = 2.dp)
                    else -> Checkbox(on, null, colors = checkColors())
                }
            }
        }
    }
}
