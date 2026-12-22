package com.medram.aurelserver.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.ui.F
import com.termux.R

/**
 * The pieces every Compose screen shares, so they all look the same: icon, round icon button, search field, summary
 * line, filter chips, badge, pill button, empty state, sheet title and sheet row.
 */

/** Keeps a number, size or speed in one left-to-right run inside Arabic text ("885 MB / 1.98 GB", not "MB / 1.98 GB 885"). */
fun ltr(s: String): String = if (s.isEmpty()) s else "⁦$s⁩"

/** A value from outside ("3 / 5", "~180 MB", a path) keeps its order in Arabic; text that is already Arabic is left alone. */
fun figure(s: String): String = if (com.medram.aurelserver.I18n.isArabic()) com.medram.aurelserver.I18n.isolate(s) else s

/** Joins the non-empty parts with " · ". */
fun dot(vararg parts: String?): String = F.joinDot(*parts)

/** A line of several values ("A24 · released") as [dot] would have joined it. */
fun dotted(s: String): String = if (" · " in s) dot(*s.split(" · ").toTypedArray()) else s

@Composable
fun Glyph(res: Int, tint: Color, size: Dp = 22.dp, label: String? = null) {
    Icon(painterResource(res), contentDescription = label, tint = tint, modifier = Modifier.size(size))
}

/** Whether what belongs to a line is unfolded. */
@Composable
fun FoldArrow(open: Boolean) = Glyph(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down, Jx.muted, 20.dp)

/** A 48dp round button holding an icon. */
@Composable
fun RoundIconButton(res: Int, label: String, onClick: () -> Unit, tint: Color = Jx.text2, selected: Boolean = false) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(if (selected) Jx.inner else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Glyph(res, if (selected) Jx.accent else tint, 24.dp, label) }
}

/**
 * The search box. [autoFocus]: take the focus (and the keyboard) when it appears. [onClose]: the X is always
 * shown and closes the search (it opened from a search button); without it the X only clears the text.
 */
@Composable
fun SearchField(
    value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, onSubmit: (() -> Unit)? = null,
    autoFocus: Boolean = false, onClose: (() -> Unit)? = null,
) {
    val focus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    if (autoFocus) {
        androidx.compose.runtime.LaunchedEffect(Unit) {
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
    }
    Row(
        modifier.heightIn(min = 48.dp).clip(jxShape(24)).background(Jx.inner).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(R.drawable.ic_search, Jx.muted, 20.dp)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(hint, color = Jx.muted, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = TextStyle(color = Jx.text, fontSize = 15.sp, fontFamily = JxFont),
                cursorBrush = SolidColor(Jx.accent),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                keyboardOptions = KeyboardOptions(imeAction = if (onSubmit != null) ImeAction.Search else ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onSubmit?.invoke() }),
            )
        }
        if (value.isNotEmpty() || onClose != null) {
            val close = if (onClose != null) ({ keyboard?.hide(); onClose() }) else ({ onChange("") })
            Box(Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = close), contentAlignment = Alignment.Center) {
                Glyph(R.drawable.ic_close, Jx.muted, 18.dp, tr(if (onClose != null) "Close search" else "Clear"))
            }
        }
    }
}

/** The line under the screen title: the main figure, an optional second one and a caption. */
@Composable
fun SummaryCard(value: String, second: String?, caption: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(figure(value), color = Jx.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        if (!second.isNullOrEmpty()) {
            Spacer(Modifier.width(12.dp))
            Text(figure(second), color = Jx.accent, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        if (caption.isNotEmpty()) {
            Spacer(Modifier.width(12.dp))
            Text(caption, color = Jx.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }
}

/** The round search button that opens a [SearchField]; [open] shows it highlighted. */
@Composable
fun SearchToggle(open: Boolean, onToggle: () -> Unit) {
    RoundIconButton(R.drawable.ic_search, tr(if (open) "Close search" else "Search"), onToggle, selected = open)
}

/** Filters of a list: chips that scroll sideways, the chosen one in the inverse colours. */
@Composable
fun FilterBar(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { i, label -> FilterChip(label, i == selected) { onSelect(i) } }
    }
}

@Composable
fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = jxShape(20)
    val m = if (selected) Modifier.clip(shape).background(Jx.text)
    else if (AppTheme.cardStroke() == 0) Modifier.clip(shape).background(Jx.card)
    else Modifier.clip(shape).background(Jx.card).border(1.dp, Jx.line, shape)
    Box(m.heightIn(min = 40.dp).clickable(role = Role.Tab, onClick = onClick).semantics { this.selected = selected }
        .padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (selected) Jx.bg else Jx.text2, fontSize = 13.5.sp, maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
    }
}

/** Small rounded label with a coloured dot ("Downloaded", "Missing"). */
@Composable
fun Badge(text: String, color: Color) {
    Row(
        Modifier.clip(jxShape(12)).background(color.copy(alpha = 0.14f)).padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color, 6.dp)
        Spacer(Modifier.width(5.dp))
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** Pill button: filled (primary), tonal, outlined or red. */
/** TEXT: no surface, for the quiet choice below a main button. */
enum class PillStyle { PRIMARY, TONAL, OUTLINE, DANGER, TEXT }

@Composable
fun PillButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: PillStyle = PillStyle.TONAL,
    icon: Int = 0,
    enabled: Boolean = true,
    busy: Boolean = false,
    compact: Boolean = false,
) {
    val (bg, fg) = when (style) {
        PillStyle.PRIMARY -> Jx.fill to Jx.onFill
        PillStyle.TONAL -> Jx.inner to Jx.text
        PillStyle.OUTLINE -> Color.Transparent to Jx.text
        PillStyle.DANGER -> Jx.bad.copy(alpha = 0.14f) to Jx.bad
        PillStyle.TEXT -> Color.Transparent to Jx.accent
    }
    val shape = jxShape(24)
    var m = modifier.heightIn(min = if (compact) 40.dp else 48.dp).clip(shape).background(bg)
    if (style == PillStyle.OUTLINE) m = m.border(1.dp, Jx.lineStrong, shape)
    val on = enabled && !busy
    m = m.clickable(enabled = on, role = Role.Button, onClick = onClick).padding(horizontal = if (compact) 16.dp else 20.dp, vertical = 6.dp)
    Row(m, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        val tint = if (on) fg else fg.copy(alpha = 0.5f)
        if (busy) {
            CircularProgressIndicator(Modifier.size(16.dp), color = tint, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        } else if (icon != 0) {
            Glyph(icon, tint, 18.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, color = tint, fontSize = if (compact) 13.5.sp else 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

/** Nothing to show here yet: what is missing and, when there is something to do about it, the button. */
@Composable
fun EmptyCard(title: String, text: String?, icon: Int = R.drawable.ic_downloads, button: String? = null, onButton: (() -> Unit)? = null,
              tint: Color = Jx.muted) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Glyph(icon, tint, 40.dp)
        Spacer(Modifier.height(16.dp))
        Text(title, color = Jx.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (!text.isNullOrEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(text, color = Jx.muted, fontSize = 14.sp, textAlign = TextAlign.Center)
        }
        if (button != null && onButton != null) {
            Spacer(Modifier.height(20.dp))
            PillButton(button, onButton, style = PillStyle.PRIMARY)
        }
    }
}

/** One row of a bottom sheet: icon, title, optional note. */
@Composable
fun SheetRow(icon: Int, title: String, note: String? = null, danger: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(jxShape(16)).clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, if (danger) Jx.bad else Jx.text2, 24.dp)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (danger) Jx.bad else Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (!note.isNullOrEmpty()) Text(note, color = Jx.muted, fontSize = 13.sp)
        }
    }
}

@Composable
fun SheetTitle(text: String, subtitle: String? = null) {
    Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
        Text(text, color = Jx.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrEmpty()) Text(subtitle, color = Jx.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
