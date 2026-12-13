package com.medram.aurelserver.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n

/**
 * The "control center" design kit (4.2.0): the colours of [AppTheme] as Compose colours, and the few pieces every
 * new screen is built from (card, section label, status dot, progress line, ring gauge, list row).
 */
object Jx {
    val bg get() = Color(AppTheme.bg())
    val card get() = Color(AppTheme.card())
    val inner get() = Color(AppTheme.inner())
    val line get() = Color(AppTheme.outline())
    val lineStrong get() = Color(AppTheme.outlineStrong())
    val text get() = Color(AppTheme.text())
    val text2 get() = Color(AppTheme.textSecondary())
    val muted get() = Color(AppTheme.textMuted())
    val accent get() = Color(AppTheme.accent())
    val onAccent get() = Color(AppTheme.onAccent())
    val accentSoft get() = Color(AppTheme.accentContainer())
    val onAccentSoft get() = Color(AppTheme.onAccentContainer())
    val ok get() = Color(AppTheme.success())
    val warn get() = Color(AppTheme.warning())
    val bad get() = Color(AppTheme.danger())

    /** Card and row radii, scaled by the user's corner choice. */
    val R_CARD get() = AppTheme.radius(16f).dp
    val R_ROW get() = AppTheme.radius(12f).dp
}

/** A rounded shape of [designedDp], scaled by Settings > Appearance > Corners. */
fun jxShape(designedDp: Int): RoundedCornerShape = RoundedCornerShape(AppTheme.radius(designedDp.toFloat()).dp)

/** Material 3 shape scale following the corner choice. */
fun jxShapes(): Shapes = Shapes(
    extraSmall = jxShape(4), small = jxShape(8), medium = jxShape(12), large = jxShape(16), extraLarge = jxShape(28),
)

fun tr(s: String): String = I18n.displayText(I18n.tr(s))

/**
 * Every Material 3 colour role taken from [AppTheme]. Roles left unset fall back to Material's baseline purple
 * (secondary, tertiary, surfaceTint, the highest surface container...), which showed up as violet on sliders,
 * text fields, chips and sheets whatever accent was chosen, so all of them are set here.
 */
fun jxColorScheme(): androidx.compose.material3.ColorScheme {
    val c = { v: Int -> Color(v) }
    val accent = AppTheme.accent()
    val onAccent = AppTheme.onAccent()
    val soft = AppTheme.accentContainer()
    val onSoft = AppTheme.onAccentContainer()
    val bg = AppTheme.bg()
    val card = AppTheme.card()
    val inner = AppTheme.inner()
    val raised = AppTheme.mix(inner, AppTheme.outline(), 0.5f)
    val text = AppTheme.text()
    val text2 = AppTheme.textSecondary()
    val danger = AppTheme.danger()
    val dangerSoft = AppTheme.dangerContainer()
    val base = if (AppTheme.isDark()) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c(accent), onPrimary = c(onAccent), primaryContainer = c(soft), onPrimaryContainer = c(onSoft),
        inversePrimary = c(accent),
        secondary = c(accent), onSecondary = c(onAccent), secondaryContainer = c(soft), onSecondaryContainer = c(onSoft),
        tertiary = c(accent), onTertiary = c(onAccent), tertiaryContainer = c(soft), onTertiaryContainer = c(onSoft),
        background = c(bg), onBackground = c(text), surface = c(bg), onSurface = c(text),
        surfaceVariant = c(card), onSurfaceVariant = c(text2), surfaceTint = c(bg),
        inverseSurface = c(text), inverseOnSurface = c(bg),
        error = c(danger), onError = c(AppTheme.onDanger()), errorContainer = c(dangerSoft), onErrorContainer = c(danger),
        outline = c(AppTheme.outlineStrong()), outlineVariant = c(AppTheme.outline()), scrim = Color.Black,
        surfaceBright = c(inner), surfaceDim = c(bg),
        surfaceContainerLowest = c(bg), surfaceContainerLow = c(card), surfaceContainer = c(card),
        surfaceContainerHigh = c(inner), surfaceContainerHighest = c(raised),
    )
}

/** Material 3 colours taken from [AppTheme], so Compose screens match the View screens. */
@Composable
fun JxTheme(content: @Composable () -> Unit) {
    val themeVersion = com.medram.aurelserver.Retheme.version.intValue
    androidx.compose.runtime.key(themeVersion) {
        MaterialTheme(colorScheme = jxColorScheme(), shapes = jxShapes(), content = content)
    }
}

/** Navy card with a hairline: the one container of the control center. */
@Composable
fun JxCard(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(Jx.R_CARD)
    var m = modifier.clip(shape).background(Jx.card).border(1.dp, Jx.line, shape)
    if (onClick != null) m = m.clickable(role = Role.Button, onClick = onClick)
    Column(m.padding(padding), content = content)
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Jx.muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) {
            Text(
                action, color = Jx.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(jxShape(8)).clickable(role = Role.Button, onClick = onAction)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
fun StatusDot(color: Color, size: Dp = 8.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color))
}

/** A thin rounded progress line; [fraction] 0..1. */
@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, height: Dp = 5.dp, color: Color = Jx.accent) {
    val f = fraction.coerceIn(0f, 1f)
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(height)).background(Jx.line)) {
        if (f > 0f) Box(Modifier.fillMaxWidth(f).height(height).clip(RoundedCornerShape(height)).background(color))
    }
}

/** A ring gauge with its value written in the middle. */
@Composable
fun RingGauge(fraction: Float, label: String, modifier: Modifier = Modifier, size: Dp = 84.dp, stroke: Dp = 8.dp, color: Color = Jx.accent) {
    val track = Jx.line
    val text = Jx.text
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val s = stroke.toPx()
            val d = this.size.minDimension - s
            val topLeft = Offset(s / 2, s / 2)
            drawArc(track, 0f, 360f, false, topLeft, Size(d, d), style = Stroke(s))
            drawArc(color, -90f, 360f * fraction.coerceIn(0f, 1f), false, topLeft, Size(d, d), style = Stroke(s, cap = StrokeCap.Round))
        }
        Text(label, color = text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

/** A list row: optional leading content, title, optional subtitle, optional trailing text and chevron. */
@Composable
fun JxRow(
    title: String,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: String? = null,
    chevron: Boolean = true,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    var m = Modifier.fillMaxWidth().clip(RoundedCornerShape(Jx.R_ROW))
    if (selected) m = m.background(Jx.accentSoft)
    if (onClick != null) m = m.clickable(role = Role.Button, onClick = onClick)
    Row(m.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title, color = if (selected) Jx.onAccentSoft else Jx.text, fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(subtitle, color = Jx.muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!trailing.isNullOrEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(trailing, color = Jx.muted, fontSize = 12.sp)
        }
        if (chevron) {
            Spacer(Modifier.width(6.dp))
            Text("›", color = Jx.muted, fontSize = 20.sp) // bidi-mirrored in RTL
        }
    }
}

@Composable
fun JxDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Jx.line))
}

/** A small rounded square holding an icon or a letter, tinted. */
@Composable
fun IconTile(size: Dp = 36.dp, color: Color = Jx.accentSoft, content: @Composable () -> Unit) {
    Box(Modifier.size(size).clip(jxShape(10)).background(color), contentAlignment = Alignment.Center) { content() }
}

@Composable
fun Caption(text: String, color: Color = Jx.muted, size: TextUnit = 12.sp, modifier: Modifier = Modifier) {
    Text(text, color = color, fontSize = size, modifier = modifier, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** Segmented tabs (Settings). */
@Composable
fun SegmentedTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val shape = jxShape(14)
    Row(
        modifier.fillMaxWidth().clip(shape).background(Jx.card).border(1.dp, Jx.line, shape).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { i, l ->
            val sel = i == selected
            Box(
                Modifier.weight(1f).clip(jxShape(10)).background(if (sel) Jx.accentSoft else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(i) }.padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    l, color = if (sel) Jx.onAccentSoft else Jx.muted, fontSize = 14.sp,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                )
            }
        }
    }
}
