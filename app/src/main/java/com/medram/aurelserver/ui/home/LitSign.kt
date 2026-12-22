package com.medram.aurelserver.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxFont
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/** What the sign says. [word] and [note] are shown translated; [progress] is how many bulbs are lit, 0..1. */
class SignState(val power: Power, val word: String, val note: String, val progress: Float) {
    enum class Power { OFF, STARTING, ON, STOPPING, FAILED, CRASH_LOOP }
}

/** The buttons of the sign and the texts that belong to them. */
class SignActions(
    val onStart: () -> Unit, val onStop: () -> Unit, val onRestart: () -> Unit, val onCopy: () -> Unit,
    /** The repair button after repeated crashes: its label, or null. */
    val repairLabel: String? = null, val onRepair: () -> Unit = {},
    val showReinstall: Boolean = false, val onReinstall: () -> Unit = {},
)

/**
 * The lit sign at the top of Home: lit in the accent colour while the server runs, dark while it is off. Its bulbs light
 * up one after the other while the server starts, so the same row is the progress bar. [address]: where other devices
 * find the server, or null without a network.
 */
@Composable
internal fun LitSign(s: SignState, address: String?, act: SignActions) {
    val on = s.power == SignState.Power.ON
    val failed = s.power == SignState.Power.FAILED || s.power == SignState.Power.CRASH_LOOP
    val busy = s.power == SignState.Power.STARTING || s.power == SignState.Power.STOPPING
    val board by animateColorAsState(if (on) Jx.fill else Jx.card, tween(400), label = "sign")
    val ink = if (on) Jx.onFill else Jx.text
    val shape = jxShape(28)
    val stroke = AppTheme.cardStroke()
    Column(
        Modifier.fillMaxWidth().clip(shape).background(board)
            .then(if (!on && stroke != 0) Modifier.border(1.dp, Color(stroke), shape) else Modifier).padding(20.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                BasicText(tr(s.word), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = if (failed) Jx.bad else ink, fontFamily = JxFont, fontWeight = FontWeight.Bold),
                    autoSize = TextAutoSize.StepBased(minFontSize = 22.sp, maxFontSize = 40.sp))
                Spacer(Modifier.height(4.dp))
                Text(tr(s.note), color = if (on) ink.copy(alpha = 0.82f) else Jx.muted, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (on) {
                Spacer(Modifier.width(12.dp))
                SignButton(R.drawable.ic_restart, tr("Restart server"), ink.copy(alpha = 0.12f), ink, act.onRestart)
                Spacer(Modifier.width(8.dp))
                SignButton(R.drawable.ic_power, tr("Stop server"), ink, board, act.onStop)
            }
        }
        Spacer(Modifier.height(16.dp))
        Bulbs(if (on || failed) 1f else s.progress, if (on) ink else if (failed) Jx.bad else Jx.fill,
            if (on) ink.copy(alpha = 0.25f) else Jx.lineStrong, busy)
        when {
            on -> {
                Spacer(Modifier.height(16.dp))
                Address(address, ink, act.onCopy)
            }
            !busy -> {
                Spacer(Modifier.height(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (act.repairLabel != null) PillButton(tr(act.repairLabel), act.onRepair, Modifier.fillMaxWidth(), style = PillStyle.PRIMARY)
                    else PillButton(tr(if (failed) "Try again" else "Start server"), act.onStart, Modifier.fillMaxWidth(), style = PillStyle.PRIMARY,
                        icon = if (failed) R.drawable.ic_restart else R.drawable.ic_power)
                    if (act.showReinstall) PillButton(tr("REINSTALL RUNTIME"), act.onReinstall, Modifier.fillMaxWidth(), style = PillStyle.OUTLINE)
                }
            }
        }
    }
}

@Composable
private fun SignButton(icon: Int, label: String, fill: Color, tint: Color, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).background(fill).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) { Glyph(icon, tint, 22.dp, label) }
}

/** The address other devices use, as one big copy button. */
@Composable
private fun Address(address: String?, ink: Color, onCopy: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(jxShape(20)).background(ink.copy(alpha = 0.12f))
            .then(if (address != null) Modifier.clickable(role = Role.Button, onClickLabel = tr("Copy"), onClick = onCopy) else Modifier)
            .heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr(if (address != null) "For your other devices, on the same Wi-Fi" else "Not on Wi-Fi"), color = ink.copy(alpha = 0.82f), fontSize = 12.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (address != null) ltr(address) else tr("Other devices cannot reach the server"), color = ink, fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold, maxLines = if (address != null) 1 else 2, overflow = TextOverflow.Ellipsis)
        }
        if (address != null) {
            Spacer(Modifier.width(12.dp))
            Glyph(R.drawable.ic_copy, ink, 20.dp)
        }
    }
}

/**
 * A row of bulbs, [progress] (0..1) of them lit; while [busy] the next one breathes. With more than one of [groups] there
 * is a wider gap after each part: the steps of something.
 */
@Composable
internal fun Bulbs(progress: Float, lit: Color, unlit: Color, busy: Boolean, groups: Int = 1) {
    val breath = if (!busy) 1f else {
        val t = rememberInfiniteTransition(label = "bulb")
        val v by t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse), label = "bulb")
        v
    }
    Canvas(Modifier.fillMaxWidth().height(6.dp)) {
        val r = size.height / 2
        val gap = if (groups > 1) 20.dp.toPx() else 0f
        val part = (size.width - gap * (groups - 1)) / groups
        val n = (part / 14.dp.toPx()).toInt().coerceAtLeast(2)
        val step = (part - 2 * r) / (n - 1)
        val on = (progress.coerceIn(0f, 1f) * n * groups + 0.01f).toInt()
        for (i in 0 until n * groups) {
            val x = r + i / n * (part + gap) + i % n * step
            val c = when {
                i < on -> lit
                busy && i == on -> lit.copy(alpha = breath)
                else -> unlit
            }
            drawCircle(c, r, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - x else x, r))
        }
    }
}
