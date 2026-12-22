package com.medram.aurelserver.ui.home

import android.content.Context
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.SectionLabel
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/** A Compose island for the View-based Home column. */
internal fun composeView(ctx: Context, content: @Composable () -> Unit): View = ComposeView(ctx).apply {
    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    setContent { JxTheme { content() } }
}

/** Why the server stopped and what to do about it; the raw messages stay folded. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ErrorCard(
    d: ErrorDiagnosis.Diagnosis, raw: String,
    onDismiss: () -> Unit, onClearCache: () -> Unit, onStorage: () -> Unit, onCopy: () -> Unit, onLogs: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    JxCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row {
            Glyph(R.drawable.ic_warning, Jx.bad, 24.dp)
            Spacer(Modifier.width(12.dp))
            Text(tr(d.what), color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            RoundIconButton(R.drawable.ic_close, tr("Hide"), onDismiss, tint = Jx.muted)
        }
        Text(tr(d.fix), color = Jx.text2, fontSize = 14.sp)
        Spacer(Modifier.height(16.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (d.storage) {
                PillButton(tr("Free up space"), onClearCache, style = PillStyle.PRIMARY, compact = true)
                PillButton(tr("Storage settings"), onStorage, compact = true)
            }
            PillButton(tr("Copy the report"), onCopy, compact = true)
            PillButton(tr("Logs"), onLogs, compact = true)
            PillButton(tr(if (open) "Hide details" else "Technical details"), { open = !open }, compact = true)
        }
        if (open) {
            Spacer(Modifier.height(12.dp))
            Text(raw, color = Jx.text2, fontFamily = FontFamily.Monospace, fontSize = 12.sp, style = TextStyle(textDirection = TextDirection.Ltr),
                modifier = Modifier.fillMaxWidth().clip(jxShape(14)).background(Jx.inner).padding(12.dp))
        }
    }
}

/** The emergency password reset PIN. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ResetCard(user: String, pin: String, timer: String, onCopy: () -> Unit, onOpen: () -> Unit, onDismiss: () -> Unit) {
    JxCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Password reset"), color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(tr(timer), color = Jx.muted, fontSize = 13.sp)
        }
        Spacer(Modifier.height(4.dp))
        Text(user, color = Jx.text2, fontSize = 14.sp)
        Text(ltr(pin), color = Jx.accent, fontSize = 36.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(tr("Open the reset page"), onOpen, style = PillStyle.PRIMARY, compact = true)
            PillButton(tr("Copy the code"), onCopy, compact = true)
            PillButton(tr("Close"), onDismiss, compact = true)
        }
    }
}

class ConnectRow(val label: String, val value: String, val operable: Boolean, val ltr: Boolean, val onCopy: () -> Unit)

/** Addresses and the account, each row a copy button. */
@Composable
internal fun ConnectView(rows: List<ConnectRow>) {
    Column(Modifier.fillMaxWidth()) {
        SectionLabel(tr("Connection"))
        JxCard(Modifier.fillMaxWidth(), padding = 4.dp) {
            rows.forEachIndexed { i, r ->
                if (i > 0) JxDivider(Modifier.padding(horizontal = 12.dp))
                Row(Modifier.fillMaxWidth().clip(jxShape(18)).clickable(enabled = r.operable, role = Role.Button, onClickLabel = tr("Copy"), onClick = r.onCopy)
                    .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr(r.label), color = Jx.muted, fontSize = 13.sp)
                        Text(if (r.ltr) ltr(r.value) else tr(r.value), color = if (r.operable) Jx.text else Jx.muted, fontSize = 15.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (r.operable) Glyph(R.drawable.ic_copy, Jx.muted, 20.dp)
                }
            }
        }
    }
}
