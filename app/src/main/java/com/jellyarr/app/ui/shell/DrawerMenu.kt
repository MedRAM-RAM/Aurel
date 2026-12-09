package com.jellyarr.app.ui.shell

import com.jellyarr.app.ui.design.jxShape
import android.app.Activity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.termux.R
import com.jellyarr.app.ui.design.Jx
import com.jellyarr.app.ui.design.JxRow
import com.jellyarr.app.ui.design.JxTheme
import com.jellyarr.app.ui.design.tr

/**
 * The side drawer of the control-center design: the app's name, then every destination with its name, grouped
 * into Media and System, the open one highlighted. The activity owns opening, closing and swiping; this only draws
 * the list and reports a tap.
 */
class DrawerMenu(act: Activity, private val onSelect: (Int) -> Unit) {

    /** One destination: the activity's tab number, its icon (a monochrome icon or a service logo) and its name. */
    class Item @JvmOverloads constructor(
        @JvmField val tab: Int,
        @JvmField val icon: Int,
        @JvmField val label: String,
        @JvmField val group: String,
        @JvmField val logo: Boolean = false,
        @JvmField val badge: String = "",
    )

    private var itemList by mutableStateOf(emptyList<Item>())
    private var selectedTab by mutableIntStateOf(0)
    private var footerText by mutableStateOf("")

    val view: ComposeView = ComposeView(act).apply {
        setContent { JxTheme { Drawer(itemList, selectedTab, footerText, onSelect) } }
    }

    fun setItems(list: List<Item>) {
        itemList = list
    }

    fun setSelected(tab: Int) {
        selectedTab = tab
    }

    /** One line at the bottom (version, server state). */
    fun setFooter(text: String) {
        footerText = text
    }
}

@Composable
private fun Drawer(items: List<DrawerMenu.Item>, selected: Int, footer: String, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).clip(jxShape(11)).background(Jx.accent), contentAlignment = Alignment.Center) {
                Image(
                    painterResource(R.drawable.ic_jellyarr_logo), contentDescription = null,
                    colorFilter = ColorFilter.tint(Jx.onAccent), modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text("Jellyarr", color = Jx.text, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            var group: String? = null
            for (it in items) {
                if (it.group != group) {
                    group = it.group
                    Text(
                        tr(it.group), color = Jx.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = if (it === items.first()) 4.dp else 16.dp, bottom = 6.dp),
                    )
                }
                val sel = it.tab == selected
                JxRow(
                    title = tr(it.label),
                    trailing = it.badge,
                    chevron = false,
                    selected = sel,
                    leading = {
                        Image(
                            painterResource(it.icon), contentDescription = null, modifier = Modifier.size(22.dp),
                            colorFilter = if (it.logo) null else ColorFilter.tint(if (sel) Jx.onAccentSoft else Jx.text2),
                        )
                    },
                    onClick = { onSelect(it.tab) },
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        if (footer.isNotEmpty()) {
            Text(footer, color = Jx.muted, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().padding(12.dp))
        }
    }
}
