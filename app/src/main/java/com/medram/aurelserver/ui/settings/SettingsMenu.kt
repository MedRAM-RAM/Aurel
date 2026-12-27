package com.medram.aurelserver.ui.settings

import android.app.Activity
import android.view.View
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.ui.design.Chevron
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.SegmentedTabs
import com.medram.aurelserver.ui.design.jxSurface
import com.medram.aurelserver.ui.design.tr

/**
 * A section of the Settings: where it is listed, how its row reads, and how its page is made.
 *
 * @param summary one line under the name with what is set now, read each time the menu is shown
 * @param attention true while the section holds something the user should put right (its row is marked)
 * @param fullPage the page brings its own scrolling list
 * @param onShow runs every time the page is opened
 */
internal class SettingsSection(
    val tab: Int,
    val name: String,
    val icon: Int,
    val summary: () -> String,
    val attention: () -> Boolean = { false },
    val fullPage: Boolean = false,
    val onShow: () -> Unit = {},
    val build: () -> View,
)

/** The list of the Settings: four tabs of three sections. The tab is remembered while the app runs. */
internal class SettingsMenu(act: Activity, private val sections: List<SettingsSection>, private val onOpen: (SettingsSection) -> Unit) {
    private var version by mutableIntStateOf(0)

    val view: ComposeView = ComposeView(act).apply { setContent { JxTheme { Menu() } } }

    /** Reads the summaries again (a setting changed, or the menu came back on screen). */
    fun refresh() {
        version++
    }

    @Composable
    private fun Menu() {
        version   // read here: a new version draws every summary again
        Column(Modifier.fillMaxWidth()) {
            Text(tr("Settings"), color = Jx.text, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp).semantics { heading() })
            SegmentedTabs(TABS.map { tr(it) }, tab, { tab = it })
            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth().jxSurface(RoundedCornerShape(Jx.R_CARD))) {
                sections.filter { it.tab == tab }.forEachIndexed { i, s ->
                    if (i > 0) JxDivider(Modifier.padding(start = 56.dp, end = 16.dp))
                    Line(s)
                }
            }
        }
    }

    @Composable
    private fun Line(s: SettingsSection) {
        val warn = s.attention()
        val side = if (AppTheme.getSurface() == AppTheme.SURFACE_OPEN) 4.dp else 16.dp
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(s) }.heightIn(min = 72.dp).padding(horizontal = side, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Glyph(s.icon, if (warn) Jx.warn else Jx.accent, 24.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(tr(s.name), color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Text(tr(s.summary()), color = if (warn) Jx.warn else Jx.muted, fontSize = 13.sp, maxLines = 2)
            }
            Spacer(Modifier.width(8.dp))
            Chevron()
        }
    }

    companion object {
        const val GENERAL = 0
        const val SERVICES = 1
        const val ADDONS = 2
        const val SYSTEM = 3
        internal val TABS = listOf("General", "Services", "Addons", "System")

        /** The tab that is open; kept when a theme change rebuilds the screen. */
        private var tab by mutableIntStateOf(GENERAL)

        /** A section was opened by its name: its tab is the one to come back to. */
        fun showTab(i: Int) {
            tab = i
        }
    }
}
