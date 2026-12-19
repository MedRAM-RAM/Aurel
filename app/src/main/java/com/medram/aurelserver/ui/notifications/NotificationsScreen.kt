package com.medram.aurelserver.ui.notifications

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.notifications.Notice
import com.medram.aurelserver.notifications.NotificationCenter
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/** The notification list opened by the bell at the top of every screen. */
class NotificationsView(private val act: Activity, private val host: Host) {

    fun interface Host {
        /** A notice was tapped: go to the screen it is about ([Notice.kind]). */
        fun open(kind: String)
    }

    private var notices by mutableStateOf<List<Notice>>(emptyList())
    private val listener: () -> Unit = { reload() }

    val view: ComposeView = ComposeView(act).apply {
        setContent {
            JxTheme {
                NotificationsScreen(
                    notices,
                    onOpen = { n -> NotificationCenter.markRead(act, n.id); host.open(n.kind) },
                    onRemove = { n -> NotificationCenter.remove(act, n.id) },
                    onMarkAll = { NotificationCenter.markAllRead(act) },
                    onClear = { NotificationCenter.clear(act) },
                )
            }
        }
    }

    init {
        // Listen only while the view is in a window, so a recreated activity does not leave listeners behind.
        view.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) {
                NotificationCenter.addListener(listener)
                reload()
            }

            override fun onViewDetachedFromWindow(v: android.view.View) {
                NotificationCenter.removeListener(listener)
            }
        })
        reload()
    }

    private fun reload() {
        notices = NotificationCenter.all(act)
    }

    /** The tab was opened. */
    fun refresh() = reload()
}

private fun kindIcon(kind: String): Int = when (kind) {
    NotificationCenter.DOWNLOAD -> R.drawable.ic_downloads
    NotificationCenter.IMPORT -> R.drawable.ic_folder_move
    NotificationCenter.SERVICE -> R.drawable.ic_services
    NotificationCenter.UPDATE -> R.drawable.ic_refresh
    else -> R.drawable.ic_info_outline
}

/** "5 min ago", "3 h ago", "2 d ago". */
internal fun ago(now: Long, then: Long): String {
    val m = ((now - then) / 60_000L).coerceAtLeast(0)
    return when {
        m < 1 -> tr("Just now")
        m < 60 -> F.tf("{0} min ago", m)
        m < 1440 -> F.tf("{0} h ago", m / 60)
        else -> F.tf("{0} d ago", m / 1440)
    }
}

@Composable
private fun NotificationsScreen(
    notices: List<Notice>,
    onOpen: (Notice) -> Unit,
    onRemove: (Notice) -> Unit,
    onMarkAll: () -> Unit,
    onClear: () -> Unit,
) {
    val unread = notices.count { !it.read }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (unread > 0) F.tf("{0} unread", unread) else tr("All caught up"),
                color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
            )
            if (unread > 0) TextAction(tr("Mark all read"), Jx.accent, onMarkAll)
            if (notices.isNotEmpty()) TextAction(tr("Clear all"), Jx.muted, onClear)
        }
        Spacer(Modifier.height(10.dp))
        if (notices.isEmpty()) {
            JxCard(Modifier.fillMaxWidth(), padding = 24.dp) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(64.dp).clip(CircleShape).background(Jx.inner), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_bell), null, tint = Jx.text2, modifier = Modifier.size(30.dp))
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(tr("No notifications"), color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        tr("Finished downloads, imports, stopped services and updates show up here."),
                        color = Jx.muted, fontSize = 13.sp, lineHeight = 19.sp, textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            val now = System.currentTimeMillis()
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = com.medram.aurelserver.ui.shell.NavReserve.dp())) {
                items(notices, key = { it.id }) { n -> NoticeCard(n, now, onOpen, onRemove) }
            }
        }
    }
}

@Composable
private fun TextAction(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(jxShape(8)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 12.dp),
    )
}

@Composable
private fun NoticeCard(n: Notice, now: Long, onOpen: (Notice) -> Unit, onRemove: (Notice) -> Unit) {
    JxCard(padding = 12.dp, onClick = { onOpen(n) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(if (n.read) Jx.inner else Jx.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(kindIcon(n.kind)), null, tint = if (n.read) Jx.text2 else Jx.onAccentSoft, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    tr(n.title), color = Jx.text, fontSize = 14.sp, fontWeight = if (n.read) FontWeight.Medium else FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (n.text.isNotBlank()) {
                    Text(n.text, color = Jx.text2, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(2.dp))
                Caption(ago(now, n.timeMs), size = 11.sp)
            }
            if (!n.read) Box(Modifier.size(8.dp).clip(CircleShape).background(Jx.accent))
            Box(
                Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button) { onRemove(n) },
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(R.drawable.ic_close), tr("Remove"), tint = Jx.muted, modifier = Modifier.size(18.dp)) }
        }
    }
}
