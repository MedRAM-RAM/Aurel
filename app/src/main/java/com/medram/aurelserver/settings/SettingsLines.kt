package com.medram.aurelserver.settings

import android.app.Activity
import android.view.View
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.ui.design.Badge
import com.medram.aurelserver.ui.design.Chevron
import com.medram.aurelserver.ui.design.FoldArrow
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.SectionLabel
import com.medram.aurelserver.ui.design.jxSurface
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/*
 * The lines every settings page is made of. They take the English text and translate it themselves; text that is
 * already translated passes through unchanged.
 */

/** Space at both ends of a line: the inside of a [Group], nothing in the View cards that bring their own padding. */
internal val LocalSide = staticCompositionLocalOf { 0.dp }

/** Lines that belong together, under a heading. */
@Composable
internal fun Group(title: String? = null, note: String? = null, content: @Composable ColumnScope.() -> Unit) {
    if (title != null) SectionLabel(tr(title))
    val side = if (AppTheme.getSurface() == AppTheme.SURFACE_OPEN) 4.dp else 16.dp
    CompositionLocalProvider(LocalSide provides side) {
        Column(Modifier.fillMaxWidth().jxSurface(RoundedCornerShape(Jx.R_CARD)).padding(vertical = 8.dp), content = content)
    }
    if (note != null) Text(tr(note), color = Jx.muted, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 12.dp))
}

/** Free content of a [Group] (text, a button) with the same space at both ends as its lines. */
@Composable
internal fun Inside(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().padding(horizontal = LocalSide.current, vertical = 8.dp), content = content)

@Composable
private fun Words(title: String, hint: String?, modifier: Modifier, hintColor: Color = Jx.muted) {
    Column(modifier) {
        Text(tr(title), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        if (!hint.isNullOrEmpty()) Text(tr(hint), color = hintColor, fontSize = 13.sp)
    }
}

/** A setting with a switch: title and hint on the start side, the switch on the end side. */
@Composable
internal fun SwitchLine(title: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!checked) }.heightIn(min = 56.dp)
        .padding(horizontal = LocalSide.current, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Words(title, hint, Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(
            checkedThumbColor = Jx.onFill, checkedTrackColor = Jx.fill,
            uncheckedThumbColor = Jx.text2, uncheckedTrackColor = Jx.inner, uncheckedBorderColor = Jx.lineStrong))
    }
}

/** Something to open or to do, with its current value or an explanation under the title. */
@Composable
internal fun OpenLine(title: String, value: String? = null, icon: Int = 0, tint: Color = Jx.text2, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp)
        .padding(horizontal = LocalSide.current, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != 0) {
            Glyph(icon, tint, 24.dp)
            Spacer(Modifier.width(16.dp))
        }
        Words(title, value, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Chevron()
    }
}

/** A line that unfolds what belongs to it. */
@Composable
internal fun FoldLine(title: String, value: String?, open: Boolean, onClick: () -> Unit) {
    val state = tr(if (open) "Expanded" else "Collapsed")
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).semantics { stateDescription = state }.heightIn(min = 56.dp)
        .padding(horizontal = LocalSide.current, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Words(title, value, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        FoldArrow(open)
    }
}

/** Something that is either fine or needs the user: [okText] as a badge, or [button] while it is not fine. */
@Composable
internal fun StateLine(title: String, hint: String, ok: Boolean, okText: String, button: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = LocalSide.current, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Words(title, hint, Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        if (ok) Badge(tr(okText), Jx.ok) else PillButton(tr(button), onClick, compact = true)
    }
}

/** One of several choices: the chosen one carries a tick. */
@Composable
internal fun PickLine(title: String, hint: String?, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).heightIn(min = 56.dp)
        .padding(horizontal = LocalSide.current, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Words(title, hint, Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        if (selected) Glyph(R.drawable.ic_check, Jx.accent, 24.dp) else Spacer(Modifier.width(24.dp))
    }
}

/** One of several things that can be chosen together. */
@Composable
internal fun CheckLine(title: String, hint: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = onChange).heightIn(min = 56.dp)
        .padding(horizontal = LocalSide.current, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Words(title, hint, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Checkbox(on, null, Modifier.size(40.dp), colors = checkColors())
    }
}

@Composable
internal fun checkColors() = CheckboxDefaults.colors(checkedColor = Jx.fill, checkmarkColor = Jx.onFill, uncheckedColor = Jx.lineStrong)

/** An address or a code, left to right, with a button that copies it. */
@Composable
internal fun CopyLine(title: String, value: String, onCopy: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = LocalSide.current, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr(title), color = Jx.muted, fontSize = 13.sp)
            Text(ltr(value), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
        RoundIconButton(R.drawable.ic_copy, tr("Copy") + ", " + tr(title), onCopy)
    }
}

/** A line of a list the user puts together: its name, then small buttons ([actions]) for it. */
@Composable
internal fun EditLine(title: String, actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = LocalSide.current, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(tr(title), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        actions()
    }
}

/** A figure with an explanation; with [details], a tap unfolds what it is made of. */
@Composable
internal fun FigureLine(title: String, hint: String?, figure: String, details: (@Composable ColumnScope.() -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    val state = tr(if (open) "Expanded" else "Collapsed")
    var m = Modifier.fillMaxWidth()
    if (details != null) m = m.clickable(role = Role.Button) { open = !open }.semantics { stateDescription = state }
    Row(m.heightIn(min = 56.dp).padding(horizontal = LocalSide.current, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Words(title, hint, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(ltr(figure), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (details != null) {
            Spacer(Modifier.width(8.dp))
            FoldArrow(open)
        }
    }
    if (details != null && open) Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), content = details)
}

/** One result of a check: fine, or what is wrong and the button that helps. */
@Composable
internal fun ResultLine(title: String, text: String, ok: Boolean, button: String? = null, onClick: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = LocalSide.current, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(if (ok) R.drawable.ic_check else R.drawable.ic_warning, if (ok) Jx.ok else Jx.warn, 24.dp, tr(if (ok) "Fine" else "Needs attention"))
        Spacer(Modifier.width(16.dp))
        Words(title, text, Modifier.weight(1f))
        if (button != null) {
            Spacer(Modifier.width(12.dp))
            PillButton(tr(button), onClick, compact = true)
        }
    }
}

/** "Label ........ value". A value such as a version or an address stays left to right with [plain] = false. */
@Composable
internal fun SpecLine(label: String, value: String, plain: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(horizontal = LocalSide.current, vertical = 6.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically) {
        Text(tr(label), color = Jx.text2, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(if (plain) tr(value) else ltr(value), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A page of [Group]s as a View. It is composed again with fresh values each time it comes back on screen, after
 * [refresh], and whenever the state it reads changes.
 */
internal class LinesPage(private val act: Activity, private val content: @Composable ColumnScope.() -> Unit) {
    private val version = mutableIntStateOf(0)

    fun refresh() {
        version.intValue++
    }

    fun build(): View = ComposeView(act).apply {
        setContent {
            JxTheme {
                androidx.compose.runtime.key(version.intValue) { Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), content = content) }
            }
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            private var seen = false
            override fun onViewAttachedToWindow(v: View) {
                if (seen) refresh()
                seen = true
            }
            override fun onViewDetachedFromWindow(v: View) = Unit
        })
    }
}
