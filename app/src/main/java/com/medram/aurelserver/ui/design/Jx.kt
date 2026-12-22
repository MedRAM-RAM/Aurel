package com.medram.aurelserver.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppFonts
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.termux.R

/**
 * The design kit of every Compose screen: the colours of [AppTheme] as Compose colours, one text face, and the few
 * pieces a screen is built from (card, section label, status dot, progress line, list row, tabs). The rest is in Kit.kt.
 *
 * Type scale: screen title 26 (the header), section 16, row title 15, body 14, small 13, minimum 12.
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
    /** The accent for text, icons and progress. */
    val accent get() = Color(AppTheme.accent())
    val onAccent get() = Color(AppTheme.onAccent())
    /** The accent as a filled area: the lit sign and the one main button of a screen. */
    val fill get() = Color(AppTheme.fill())
    val onFill get() = Color(AppTheme.onFill())
    val accentSoft get() = Color(AppTheme.accentContainer())
    val onAccentSoft get() = Color(AppTheme.onAccentContainer())
    val ok get() = Color(AppTheme.success())
    val warn get() = Color(AppTheme.warning())
    val bad get() = Color(AppTheme.danger())

    /** The fixed colour of a section ([AppTheme.MOVIES]...) and the card that belongs to it. */
    fun section(s: Int) = Color(AppTheme.section(s))
    fun sectionFill(s: Int) = Color(AppTheme.sectionFill(s))

    /** Card and row radii, scaled by the user's corner choice. */
    val R_CARD get() = AppTheme.radius(22f).dp
    val R_ROW get() = AppTheme.radius(16f).dp
}

private val ReadexPro = FontFamily(
    Font(R.font.readex_pro_regular, FontWeight.Normal), Font(R.font.readex_pro_medium, FontWeight.Medium),
    Font(R.font.readex_pro_semibold, FontWeight.SemiBold), Font(R.font.readex_pro_bold, FontWeight.Bold),
)

/** The app's face, or the system's for languages it has no letters for ([AppFonts]). */
val JxFont: FontFamily get() = if (AppFonts.ownFace()) ReadexPro else FontFamily.Default

/** Material's roles in the app's face. No letter spacing (it pulls Arabic letters apart) and lines that follow the size. */
private fun jxTypography(): Typography {
    val face = JxFont
    val line = if (AppFonts.ownFace()) 1.4.em else 1.5.em
    fun TextStyle.own() = copy(fontFamily = face, letterSpacing = 0.sp, lineHeight = line)
    val t = Typography()
    return Typography(
        t.displayLarge.own(), t.displayMedium.own(), t.displaySmall.own(), t.headlineLarge.own(), t.headlineMedium.own(),
        t.headlineSmall.own(), t.titleLarge.own(), t.titleMedium.own(), t.titleSmall.own(), t.bodyLarge.own(), t.bodyMedium.own(),
        t.bodySmall.own(), t.labelLarge.own(), t.labelMedium.own(), t.labelSmall.own(),
    )
}

/** A rounded shape of [designedDp], scaled by Settings > Appearance > Corners. */
fun jxShape(designedDp: Int): RoundedCornerShape = RoundedCornerShape(AppTheme.radius(designedDp.toFloat()).dp)

/** Material 3 shape scale following the corner choice. */
fun jxShapes(): Shapes = Shapes(
    extraSmall = jxShape(6), small = jxShape(10), medium = jxShape(14), large = jxShape(22), extraLarge = jxShape(28),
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
        secondary = c(accent), onSecondary = c(onAccent), secondaryContainer = c(inner), onSecondaryContainer = c(text),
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

/** Material 3 colours, shapes and type taken from [AppTheme], so Compose screens match the View screens. */
@Composable
fun JxTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = jxColorScheme(), shapes = jxShapes(), typography = jxTypography(), content = content)

/** Paints a card the way the chosen surface does: filled, outlined, or not at all. */
fun Modifier.jxSurface(shape: Shape, fill: Color = Color(AppTheme.cardFill())): Modifier {
    val stroke = AppTheme.cardStroke()
    val m = clip(shape).background(fill)
    return if (stroke == 0) m else m.border(1.dp, Color(stroke), shape)
}

/** The one container of the app. An open surface has no edge, so its content lines up with the page. */
@Composable
fun JxCard(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    onClick: (() -> Unit)? = null,
    fill: Color = Color(AppTheme.cardFill()),
    content: @Composable ColumnScope.() -> Unit,
) {
    var m = modifier.jxSurface(RoundedCornerShape(Jx.R_CARD), fill)
    if (onClick != null) m = m.clickable(role = Role.Button, onClick = onClick)
    val side = if (AppTheme.getSurface() == AppTheme.SURFACE_OPEN && padding > 4.dp) 4.dp else padding
    Column(m.padding(horizontal = side, vertical = padding), content = content)
}

/** The heading of a group. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null) {
    val button = action != null && onAction != null   // its 48dp stand in for the space above and below
    Row(modifier.fillMaxWidth().padding(top = if (button) 8.dp else 20.dp, bottom = if (button) 0.dp else 8.dp, start = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) Box(
            Modifier.heightIn(min = 48.dp).clip(jxShape(24)).clickable(role = Role.Button, onClick = onAction).padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) { Text(action, color = Jx.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
    }
}

@Composable
fun StatusDot(color: Color, size: Dp = 8.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color))
}

/** A thin rounded progress line; [fraction] 0..1. */
@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, height: Dp = 6.dp, color: Color = Jx.accent) {
    val f = fraction.coerceIn(0f, 1f)
    Box(modifier.fillMaxWidth().height(height).clip(CircleShape).background(color.copy(alpha = 0.18f))) {
        if (f > 0f) Box(Modifier.fillMaxWidth(f).height(height).clip(CircleShape).background(color))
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

/** The arrow at the end of a row that opens something; it points the other way in right-to-left languages. */
@Composable
fun Chevron(tint: Color = Jx.muted) = Glyph(R.drawable.ic_chevron_end, tint, 20.dp)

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
    if (selected) m = m.background(Jx.inner)
    if (onClick != null) m = m.clickable(role = Role.Button, onClick = onClick)
    Row(m.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title, color = Jx.text, fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(subtitle, color = Jx.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!trailing.isNullOrEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(trailing, color = Jx.muted, fontSize = 13.sp)
        }
        if (chevron) {
            Spacer(Modifier.width(6.dp))
            Chevron()
        }
    }
}

@Composable
fun JxDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Jx.line))
}

@Composable
fun Caption(text: String, color: Color = Jx.muted, size: TextUnit = 13.sp, modifier: Modifier = Modifier, maxLines: Int = 2) {
    Text(text, color = color, fontSize = size, modifier = modifier, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/** Tabs of a screen: one bar, the chosen tab in the inverse colours. */
@Composable
fun SegmentedTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clip(jxShape(28)).background(Jx.card).then(
            if (AppTheme.cardStroke() == 0) Modifier else Modifier.border(1.dp, Jx.line, jxShape(28))).padding(4.dp),
    ) {
        labels.forEachIndexed { i, l ->
            val sel = i == selected
            Box(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(jxShape(24)).background(if (sel) Jx.text else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(i) }.semantics { this.selected = sel }.padding(horizontal = 4.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    l, color = if (sel) Jx.bg else Jx.text2, fontSize = 14.sp,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
