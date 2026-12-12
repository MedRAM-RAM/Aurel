package com.medram.aurelserver.ui.settings

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.ComposeView
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.ui.design.IconTile
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.JxRow
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.SegmentedTabs
import com.medram.aurelserver.ui.design.tr

/**
 * The Settings list of the control-center design: four tabs (General, Services, Addons, System), each a card of
 * sections; a tap opens the section (the activity shows it). The tab is remembered while the app runs.
 */
class SettingsMenu(act: Activity, private val onOpen: (String) -> Unit) {

    /** A section: its name (also the key the activity opens it by), a one-line summary and its icon. */
    class Entry(@JvmField val tab: Int, @JvmField val name: String, @JvmField val summary: String, @JvmField val icon: Int)

    /** A button under the list (GitHub, report a bug). */
    class Action(@JvmField val label: String, @JvmField val run: Runnable)

    private var entryList by mutableStateOf(emptyList<Entry>())
    private var actionList by mutableStateOf(emptyList<Action>())
    private var tab by mutableIntStateOf(0)

    val view: ComposeView = ComposeView(act).apply {
        setContent {
            JxTheme { Menu(entryList, actionList, tab, { tab = it }, onOpen) }
        }
    }

    fun setEntries(list: List<Entry>) {
        entryList = list
    }

    fun setActions(list: List<Action>) {
        actionList = list
    }

    /** Updates the summary line of one section (Appearance after a change...). */
    fun setSummary(name: String, summary: String) {
        entryList = entryList.map { if (it.name == name) Entry(it.tab, it.name, summary, it.icon) else it }
    }

    companion object {
        const val TAB_GENERAL = 0
        const val TAB_SERVICES = 1
        const val TAB_ADDONS = 2
        const val TAB_SYSTEM = 3
    }
}

@Composable
private fun Menu(
    entries: List<SettingsMenu.Entry>,
    actions: List<SettingsMenu.Action>,
    tab: Int,
    onTab: (Int) -> Unit,
    onOpen: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(tr("Settings"), color = Jx.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
        SegmentedTabs(listOf(tr("General"), tr("Services"), tr("Addons"), tr("System")), tab, onTab)
        Spacer(Modifier.height(12.dp))
        val shown = entries.filter { it.tab == tab }
        if (shown.isNotEmpty()) {
            JxCard(padding = 4.dp) {
                shown.forEachIndexed { i, e ->
                    if (i > 0) JxDivider(Modifier.padding(horizontal = 12.dp))
                    JxRow(
                        title = tr(e.name),
                        subtitle = tr(e.summary),
                        leading = {
                            IconTile {
                                Image(painterResource(e.icon), contentDescription = null, modifier = Modifier.size(20.dp),
                                    colorFilter = ColorFilter.tint(Jx.onAccentSoft))
                            }
                        },
                        onClick = { onOpen(e.name) },
                    )
                }
            }
        }
        if (tab == SettingsMenu.TAB_SYSTEM && actions.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                actions.forEach { a ->
                    JxCard(Modifier.weight(1f), padding = 14.dp, onClick = { a.run.run() }) {
                        Text(tr(a.label), color = Jx.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.align(Alignment.CenterHorizontally))
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
