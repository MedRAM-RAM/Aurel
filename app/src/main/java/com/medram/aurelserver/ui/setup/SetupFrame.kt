package com.medram.aurelserver.ui.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxFont
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.ui.home.Bulbs
import com.termux.R

/** The sign on top of a setup screen, the same one as on Home. [title] and [note] are shown as they are (translated). */
internal class SetupSign(
    val title: String,
    val note: String,
    val tone: Tone = Tone.LIT,
    /** Step [step] of [steps]: the bulbs stand in as many groups, lit up to this step. */
    val step: Int = 0,
    val steps: Int = 0,
    /** How far something is, 0..1: its bulbs light up one after the other. Null: no bulbs, unless there are [steps]. */
    val progress: Float? = null,
    val onBack: (() -> Unit)? = null,
    val onClose: (() -> Unit)? = null,
) {
    /** Lit in the accent colour, dark while something is still being done, or dark with the title in red. */
    enum class Tone { LIT, DARK, FAILED }
}

/**
 * Every screen of the setup: the sign says what it is about, [body] holds what it needs, [buttons] stay in sight below.
 * Nothing has to be scrolled on a phone: when the body does not fit, the sign first gives up its own room, and only then
 * does the body scroll (very large text, a keyboard over a small screen). A wide screen has the sign beside the rest.
 * [page]: a new one starts at its top.
 */
@Composable
internal fun SetupFrame(
    sign: SetupSign, top: Dp, bottom: Dp, page: Any, centered: Boolean,
    buttons: @Composable ColumnScope.() -> Unit,
    body: @Composable ColumnScope.() -> Unit,
) {
    val keyboard = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }
    val low = maxOf(keyboard, bottom) + 16.dp
    BoxWithConstraints(Modifier.fillMaxSize().background(Jx.bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        contentAlignment = Alignment.TopCenter) {
        // Without the keyboard: it must not turn the layout around under the field that opened it.
        val wide = maxWidth >= 600.dp && maxWidth > maxHeight
        val room = maxHeight - top - low
        val buttonsFit = room >= 300.dp
        val scroll = rememberScrollState()
        LaunchedEffect(page) { scroll.scrollTo(0) }
        var squeeze by remember(page) { mutableIntStateOf(0) }
        LaunchedEffect(page, scroll.maxValue) { if (scroll.maxValue in 1 until Int.MAX_VALUE && squeeze < 2) squeeze++ }
        val rest: @Composable ColumnScope.() -> Unit = {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(vertical = 16.dp),
                verticalArrangement = if (centered) Arrangement.Center else Arrangement.Top) {
                body()
                if (!buttonsFit) Buttons(buttons)
            }
            if (buttonsFit) Buttons(buttons)
        }
        val sides = if (maxWidth < 360.dp) 16.dp else 20.dp
        if (wide) Row(Modifier.widthIn(max = 1040.dp).fillMaxHeight().padding(start = 20.dp, end = 20.dp, top = top + 16.dp, bottom = low),
            horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Sign(sign, SignSize.TALL, Modifier.weight(0.42f).fillMaxHeight())
            Column(Modifier.weight(0.58f).fillMaxHeight(), content = rest)
        } else Column(Modifier.widthIn(max = 600.dp).fillMaxHeight().padding(start = sides, end = sides, top = top + 12.dp, bottom = low)) {
            val size = if (room < 500.dp) SignSize.BAR else if (room < 640.dp) SignSize.SMALL else SignSize.FULL
            Sign(sign, SignSize.entries[minOf(size.ordinal + squeeze, SignSize.BAR.ordinal)], Modifier.fillMaxWidth())
            rest()
        }
    }
}

@Composable
private fun Buttons(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)

/** From large to one line (BAR: while the keyboard is open). TALL: the whole height, beside the rest. */
private enum class SignSize { FULL, SMALL, BAR, TALL }

@Composable
private fun Sign(s: SetupSign, size: SignSize, modifier: Modifier) {
    val lit = s.tone == SetupSign.Tone.LIT
    val failed = s.tone == SetupSign.Tone.FAILED
    val ink = if (lit) Jx.onFill else Jx.text
    val shape = jxShape(28)
    val stroke = AppTheme.cardStroke()
    Column(modifier.clip(shape).background(if (lit) Jx.fill else Jx.card)
        .then(if (!lit && stroke != 0) Modifier.border(1.dp, Color(stroke), shape) else Modifier)
        .padding(horizontal = 20.dp, vertical = if (size == SignSize.BAR) 12.dp else if (size == SignSize.SMALL) 16.dp else 20.dp)) {
        val bar = size == SignSize.BAR
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (s.onBack != null) Box(Modifier.offset((-12).dp)) { RoundIconButton(R.drawable.ic_back, tr("Back"), s.onBack, tint = ink) }
            else if (!bar) Glyph(R.drawable.ic_aurel_logo, ink, 28.dp)
            Text(if (bar) s.title else if (s.steps > 0 && s.onBack != null) F.tf("Step {0} of {1}", s.step, s.steps) else "Aurel Server",
                color = ink, fontSize = if (bar) 17.sp else 15.sp, fontWeight = if (bar) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = if (s.onBack == null && !bar) 12.dp else 0.dp))
            if (s.onClose != null) RoundIconButton(R.drawable.ic_close, tr("Close"), s.onClose, tint = ink)
        }
        if (size == SignSize.TALL) Spacer(Modifier.weight(1f))
        if (!bar) Column(Modifier.fillMaxWidth().padding(top = if (size == SignSize.SMALL) 4.dp else 12.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            BasicText(s.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = if (failed) Jx.bad else ink, fontFamily = JxFont, fontWeight = FontWeight.Bold, lineHeight = 1.25.em),
                autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = if (size == SignSize.SMALL) 26.sp else 32.sp))
            if (s.note.isNotEmpty()) Text(s.note, color = if (lit) ink.copy(alpha = 0.82f) else Jx.text2, fontSize = if (size == SignSize.SMALL) 14.sp else 15.sp,
                maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        }
        val part = s.progress ?: if (s.steps > 0) s.step / s.steps.toFloat() else null
        if (part != null) {
            Spacer(Modifier.height(if (bar) 8.dp else if (size == SignSize.SMALL) 12.dp else 16.dp))
            Bulbs(if (failed) 1f else part, if (failed) Jx.bad else if (lit) ink else Jx.fill,
                if (lit) ink.copy(alpha = 0.25f) else Jx.lineStrong, busy = false, groups = s.steps.coerceAtLeast(1))
        }
    }
}
