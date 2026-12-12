package com.medram.aurelserver.ui.home

import android.content.Context
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.ui.design.Badge
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.SectionLabel
import com.medram.aurelserver.ui.design.StatusDot
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/** A Compose island for the View-based Home column. */
internal fun composeView(ctx: Context, content: @Composable () -> Unit): View = ComposeView(ctx).apply {
    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    setContent { JxTheme { content() } }
}

/** Status pill and uptime. */
@Composable
internal fun Hero(text: String, color: Int, uptime: String) {
    val c = Color(color)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.clip(jxShape(20)).background(c.copy(alpha = 0.14f)).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            StatusDot(c, 8.dp)
            Spacer(Modifier.width(8.dp))
            Text(tr(text), color = c, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Spacer(Modifier.weight(1f))
        Text(tr("UPTIME"), color = Jx.muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(6.dp))
        Text(ltr(uptime), color = Jx.text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun StartupCard(title: String, busy: Boolean, stages: List<ServerStatus.Step>, companions: List<ServerStatus.Step>) {
    JxCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(tr(title), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape), color = Jx.accent, trackColor = Jx.line)
        else LinearProgressIndicator(progress = { 1f }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape), color = Jx.ok, trackColor = Jx.line)
        Spacer(Modifier.height(8.dp))
        stages.forEach { StepRow(it) }
        if (companions.isNotEmpty()) {
            if (stages.isNotEmpty()) Spacer(Modifier.height(6.dp))
            companions.forEach { StepRow(it) }
        }
    }
}

@Composable
private fun StepRow(s: ServerStatus.Step) {
    val (color, word) = when (s.state) {
        2 -> Jx.ok to "READY"
        1 -> Jx.warn to "IN PROGRESS"
        else -> Jx.muted to "WAITING"
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(color, 8.dp)
        Spacer(Modifier.width(10.dp))
        Text(tr(s.label), color = if (s.state == 0) Jx.text2 else Jx.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Text(tr(word), color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Why the server stopped, and what to do. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ErrorCard(
    category: String, what: String, why: String, fix: String, raw: String, storageFull: Boolean,
    onDismiss: () -> Unit, onClearCache: () -> Unit, onStorage: () -> Unit, onCopy: () -> Unit, onLogs: () -> Unit,
) {
    val shape = jxShape(16)
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(shape).background(Jx.bad.copy(alpha = 0.10f))
        .border(1.dp, Jx.bad.copy(alpha = 0.4f), shape).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("ERROR DIAGNOSIS"), color = Jx.bad, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Badge(tr(category), Jx.bad)
            Spacer(Modifier.width(8.dp))
            PillButton(tr("DISMISS"), onDismiss, style = PillStyle.OUTLINE, compact = true)
        }
        Spacer(Modifier.height(10.dp))
        Heading("WHAT HAPPENED")
        Text(tr(what), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Heading("ROOT CAUSE & ANALYSIS")
        Text(tr(why), color = Jx.bad, fontSize = 13.sp, lineHeight = 19.sp)
        Heading("RECOMMENDED ACTION")
        Text(tr(fix), color = Jx.ok, fontSize = 13.sp, lineHeight = 19.sp)
        Spacer(Modifier.height(10.dp))
        Text(raw, color = Jx.bad, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 8, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().clip(jxShape(10)).background(Jx.bad.copy(alpha = 0.10f)).padding(10.dp))
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (storageFull) {
                PillButton(tr("CLEAR CACHE & FREE SPACE"), onClearCache, style = PillStyle.DANGER, compact = true)
                PillButton(tr("OPEN STORAGE SETTINGS"), onStorage, style = PillStyle.OUTLINE, compact = true)
            }
            PillButton(tr("COPY DIAGNOSTICS"), onCopy, style = PillStyle.TONAL, compact = true)
            PillButton(tr("VIEW LOGS"), onLogs, style = PillStyle.OUTLINE, compact = true)
        }
    }
}

@Composable
private fun Heading(text: String) {
    Spacer(Modifier.height(8.dp))
    Text(tr(text), color = Jx.text2, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(2.dp))
}

/** The emergency password reset PIN. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ResetCard(user: String, pin: String, timer: String, onCopy: () -> Unit, onOpen: () -> Unit, onDismiss: () -> Unit) {
    val shape = jxShape(16)
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(shape).background(Jx.card).border(1.dp, Jx.bad, shape).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("EMERGENCY PASSWORD RESET ACTIVE"), color = Jx.bad, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Badge(ltr(timer), Jx.bad)
        }
        Spacer(Modifier.height(8.dp))
        Text(user, color = Jx.text, fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().clip(jxShape(12)).background(Jx.inner).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tr("ONE-TIME RESET PIN CODE"), color = Jx.text2, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text(ltr(pin), color = Jx.bad, fontSize = 28.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(tr("COPY PIN"), onCopy, style = PillStyle.DANGER, compact = true)
            PillButton(tr("OPEN RESET PAGE"), onOpen, style = PillStyle.OUTLINE, compact = true)
            PillButton(tr("DISMISS"), onDismiss, style = PillStyle.OUTLINE, compact = true)
        }
    }
}

class ConnectRow(val label: String, val value: String, val operable: Boolean, val mono: Boolean, val onCopy: () -> Unit)

@Composable
internal fun ConnectView(rows: List<ConnectRow>) {
    JxCard(Modifier.fillMaxWidth(), padding = 8.dp) {
        Text(tr("Connect"), color = Jx.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 4.dp))
        rows.forEachIndexed { i, r ->
            if (i > 0) JxDivider()
            Row(Modifier.fillMaxWidth().clip(jxShape(12)).clickable(enabled = r.operable, role = Role.Button, onClick = r.onCopy)
                .padding(horizontal = 8.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (r.operable) Jx.ok else Jx.muted, 8.dp)
                Spacer(Modifier.width(12.dp))
                Text(tr(r.label), color = Jx.text2, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.width(84.dp))
                Text(if (r.mono) ltr(r.value) else tr(r.value), color = if (r.operable) Jx.text else Jx.muted, fontSize = 13.sp,
                    fontFamily = if (r.mono) FontFamily.Monospace else null, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                Glyph(R.drawable.ic_copy, if (r.operable) Jx.text else Jx.muted, 18.dp, tr("Copy"))
            }
        }
    }
}

/** The corner buttons: power and restart, with the emergency buttons above them. */
@Composable
internal fun Dock(
    crashLabel: String?, showReinstall: Boolean, reinstallEnabled: Boolean,
    power: ServerControlsModel, onCrash: () -> Unit, onReinstall: () -> Unit, onPower: () -> Unit, onRestart: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), horizontalAlignment = Alignment.End) {
        if (crashLabel != null) PillButton(tr(crashLabel), onCrash, Modifier.fillMaxWidth(), style = PillStyle.DANGER)
        if (showReinstall) {
            Spacer(Modifier.height(6.dp))
            PillButton(tr("REINSTALL RUNTIME"), onReinstall, Modifier.fillMaxWidth(), style = PillStyle.OUTLINE, enabled = reinstallEnabled)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Circle(R.drawable.ic_restart, tr("Restart server"), Jx.card, if (power.canRestart) Jx.text else Jx.muted, power.canRestart, onRestart)
            Spacer(Modifier.width(12.dp))
            Circle(R.drawable.ic_power, tr(power.label), power.fill, power.icon, power.enabled, onPower)
        }
    }
}

class ServerControlsModel(val label: String, val fill: Color, val icon: Color, val enabled: Boolean, val canRestart: Boolean)

@Composable
private fun Circle(icon: Int, label: String, fill: Color, tint: Color, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(56.dp).alpha(if (enabled) 1f else 0.45f).clip(CircleShape).background(fill).border(1.dp, Jx.line, CircleShape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Glyph(icon, tint, 24.dp, label)
    }
}
