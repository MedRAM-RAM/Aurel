package com.jellyarr.app.ui.design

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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.termux.R

/**
 * The pieces of the Downloads screen, shared by every Compose screen so they all look the same: icon, round icon
 * button, search field, summary card, filter bar, badge, empty card, sheet title and sheet row.
 */

/** Keeps a number, size or speed in one left-to-right run inside Arabic text ("885 MB / 1.98 GB", not "MB / 1.98 GB 885"). */
fun ltr(s: String): String = if (s.isEmpty()) s else "⁦$s⁩"

/** Joins the non-empty parts with " · ". */
fun dot(vararg parts: String?): String = parts.filter { !it.isNullOrBlank() }.joinToString(" · ")

@Composable
fun Glyph(res: Int, tint: Color, size: Dp = 22.dp, label: String? = null) {
    Icon(painterResource(res), contentDescription = label, tint = tint, modifier = Modifier.size(size))
}

/** A 44dp round button holding an icon. */
@Composable
fun RoundIconButton(res: Int, label: String, onClick: () -> Unit, tint: Color = Jx.text2, selected: Boolean = false) {
    Box(
        Modifier.size(44.dp).clip(CircleShape).background(if (selected) Jx.accentSoft else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Glyph(res, if (selected) Jx.onAccentSoft else tint, 22.dp, label) }
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, onSubmit: (() -> Unit)? = null) {
    Row(
        modifier.height(48.dp).clip(jxShape(12)).background(Jx.inner).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(R.drawable.ic_search, Jx.muted, 20.dp)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(hint, color = Jx.muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = TextStyle(color = Jx.text, fontSize = 14.sp),
                cursorBrush = SolidColor(Jx.accent), modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = if (onSubmit != null) ImeAction.Search else ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onSubmit?.invoke() }),
            )
        }
        if (value.isNotEmpty()) {
            Box(Modifier.size(32.dp).clip(CircleShape).clickable(role = Role.Button) { onChange("") }, contentAlignment = Alignment.Center) {
                Glyph(R.drawable.ic_close, Jx.muted, 18.dp, tr("Clear"))
            }
        }
    }
}

/** Round icon, a large monospace figure (with an optional second one) and a caption: the top card of a screen. */
@Composable
fun SummaryCard(icon: Int, value: String, second: String?, caption: String) {
    // icon 0: no round icon and a smaller card
    val small = icon == 0
    JxCard(padding = if (small) 10.dp else 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!small) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(Jx.accentSoft), contentAlignment = Alignment.Center) {
                    Glyph(icon, Jx.onAccentSoft, 26.dp)
                }
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(value, color = Jx.text, fontSize = if (small) 16.sp else 18.sp, fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!second.isNullOrEmpty()) Text(second, color = Jx.text2, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (caption.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Caption(caption)
                }
            }
        }
    }
}

/** The joined segmented bar of the Downloads screen; scrolls sideways when the labels do not fit. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilterBar(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scroll = labels.size > 5
    val m = if (scroll) modifier.horizontalScroll(rememberScrollState()) else modifier.fillMaxWidth()
    SingleChoiceSegmentedButtonRow(m) {
        labels.forEachIndexed { i, label ->
            SegmentedButton(
                selected = i == selected,
                onClick = { onSelect(i) },
                shape = SegmentedButtonDefaults.itemShape(i, labels.size),
            ) { Text(label, maxLines = 1, fontSize = 12.sp, overflow = TextOverflow.Clip) }
        }
    }
}

/** Small rounded label with a coloured dot ("Downloaded", "Missing"). */
@Composable
fun Badge(text: String, color: Color) {
    Row(
        Modifier.clip(jxShape(8)).background(color.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color, 6.dp)
        Spacer(Modifier.width(5.dp))
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** Pill button: filled (primary), tonal, outlined or red. */
enum class PillStyle { PRIMARY, TONAL, OUTLINE, DANGER }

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
        PillStyle.PRIMARY -> Jx.accent to Jx.onAccent
        PillStyle.TONAL -> Jx.accentSoft to Jx.onAccentSoft
        PillStyle.OUTLINE -> Color.Transparent to Jx.text
        PillStyle.DANGER -> Jx.bad.copy(alpha = 0.14f) to Jx.bad
    }
    val shape = jxShape(22)
    var m = modifier.heightIn(min = if (compact) 36.dp else 44.dp).clip(shape).background(bg)
    if (style == PillStyle.OUTLINE) m = m.border(1.dp, Jx.lineStrong, shape)
    val on = enabled && !busy
    m = m.clickable(enabled = on, role = Role.Button, onClick = onClick).padding(horizontal = if (compact) 14.dp else 18.dp)
    Row(m, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        val tint = if (on) fg else fg.copy(alpha = 0.5f)
        if (busy) {
            CircularProgressIndicator(Modifier.size(16.dp), color = tint, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        } else if (icon != 0) {
            Glyph(icon, tint, 18.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, color = tint, fontSize = if (compact) 13.sp else 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun EmptyCard(title: String, text: String?, icon: Int = R.drawable.ic_downloads, button: String? = null, onButton: (() -> Unit)? = null,
              tint: Color = Jx.text2) {
    JxCard(Modifier.fillMaxWidth(), padding = 24.dp) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(64.dp).clip(CircleShape).background(Jx.inner), contentAlignment = Alignment.Center) {
                Glyph(icon, tint, 30.dp)
            }
            Spacer(Modifier.height(14.dp))
            Text(title, color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            if (!text.isNullOrEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(text, color = Jx.muted, fontSize = 13.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
            }
            if (button != null && onButton != null) {
                Spacer(Modifier.height(16.dp))
                PillButton(button, onButton)
            }
        }
    }
}

/** One row of a bottom sheet: round icon, title, optional note. */
@Composable
fun SheetRow(icon: Int, title: String, note: String? = null, danger: Boolean = false, onClick: () -> Unit) {
    val tint = if (danger) Jx.bad else Jx.onAccentSoft
    Row(
        Modifier.fillMaxWidth().clip(jxShape(12)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (danger) Jx.bad.copy(alpha = 0.16f) else Jx.accentSoft),
            contentAlignment = Alignment.Center,
        ) { Glyph(icon, tint, 22.dp) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (danger) Jx.bad else Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (!note.isNullOrEmpty()) Text(note, color = Jx.muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

@Composable
fun SheetTitle(text: String, subtitle: String? = null) {
    Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
        Text(text, color = Jx.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrEmpty()) Text(subtitle, color = Jx.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
