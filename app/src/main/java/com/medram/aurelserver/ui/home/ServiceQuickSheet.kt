package com.medram.aurelserver.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.StatusDot
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/** Actions the quick sheet can ask for; the activity carries them out. */
object QuickAction {
    const val WEB = "web"
    const val START = "start"
    const val STOP = "stop"
    const val RESTART = "restart"
    const val LOGS = "logs"
    const val DETAILS = "details"
}

/**
 * The pop-up a Home service tile opens: status and address on top, then icon buttons (web page, start / stop,
 * restart, logs, full details). Every icon has a short label under it and a content description.
 */
@Composable
internal fun ServiceQuickSheet(
    sv: HomeDashboard.Service,
    address: String,
    onAction: (String) -> Unit,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        JxCard(Modifier.fillMaxWidth(), padding = 16.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(sv.icon), contentDescription = null, modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(sv.name, color = Jx.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(stateColor(sv.state))
                        Spacer(Modifier.width(6.dp))
                        Text(stateText(sv.state) + if (sv.detail.isNotEmpty()) " · " + sv.detail else "",
                            color = Jx.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                RoundIconButton(R.drawable.ic_close, tr("Close"), onDismiss)
            }

            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth().background(Jx.inner, jxShape(12)).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(address, color = Jx.text2, fontSize = 13.sp, fontFamily = FontFamily.Monospace, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                RoundIconButton(R.drawable.ic_copy, tr("Copy"), { onCopy(address) })
            }

            Spacer(Modifier.height(14.dp))
            val running = sv.state == 2 || sv.state == 1
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.SpaceBetween) {
                QuickIcon(R.drawable.ic_open_in_browser, "Web UI", Jx.accent) { onAction(QuickAction.WEB) }
                if (sv.state != 4) {
                    if (running) QuickIcon(R.drawable.ic_stop, "Stop", Jx.bad) { onAction(QuickAction.STOP) }
                    else QuickIcon(R.drawable.ic_play, "Start", Jx.ok) { onAction(QuickAction.START) }
                    QuickIcon(R.drawable.ic_restart, "Restart", Jx.text2) { onAction(QuickAction.RESTART) }
                }
                QuickIcon(R.drawable.ic_history, "Logs", Jx.text2) { onAction(QuickAction.LOGS) }
                QuickIcon(R.drawable.ic_info_outline, "Details", Jx.text2) { onAction(QuickAction.DETAILS) }
            }
        }
    }
}

@Composable
private fun QuickIcon(res: Int, label: String, tint: Color, onClick: () -> Unit) {
    val text = tr(label)
    Column(
        Modifier.width(56.dp).clip(jxShape(12)).clickable(role = Role.Button, onClickLabel = text, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.size(44.dp).background(Jx.inner, jxShape(22)),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { Glyph(res, tint, 22.dp, text) }
        Spacer(Modifier.height(4.dp))
        Text(text, color = Jx.muted, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center)
    }
}

