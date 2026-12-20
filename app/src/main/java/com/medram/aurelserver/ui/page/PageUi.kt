package com.medram.aurelserver.ui.page

import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import com.medram.aurelserver.ui.ServiceLooks
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.ui.PosterCache
import com.medram.aurelserver.ui.design.Badge
import com.medram.aurelserver.ui.design.EmptyCard
import com.medram.aurelserver.ui.design.FilterBar
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.ProgressLine
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.SearchField
import com.medram.aurelserver.ui.design.SheetRow
import com.medram.aurelserver.ui.design.SheetTitle
import com.medram.aurelserver.ui.design.StatusDot
import com.medram.aurelserver.ui.design.SummaryCard
import com.medram.aurelserver.ui.design.SearchToggle
import com.medram.aurelserver.ui.design.collapseHost
import com.medram.aurelserver.ui.design.collapsing
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.rememberCollapseState
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/** Everything a screen shows: section bar or back bar, summary, toolbar, the blocks, then its sheets and dialog. */
@Composable
internal fun PageHost(s: PageScreen<*>) {
    // Titles and overviews from the services are often English: each paragraph takes the direction of its own text.
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.material3.LocalTextStyle provides androidx.compose.material3.LocalTextStyle.current.copy(
            textDirection = androidx.compose.ui.text.style.TextDirection.Content),
    ) {
        PageBody(s)
        // Apart from the page: a page refresh (the live queue) no longer redraws an open sheet.
        PageOverlays(s)
    }
}

@Composable
private fun PageOverlays(s: PageScreen<*>) {
    s.sheets.toList().forEach { SheetView(s, it) }
    s.dialog?.let { DialogView(s, it) }
}

@Composable
private fun PageBody(s: PageScreen<*>) {
    val page = s.screen
    val collapse = rememberCollapseState()
    val listState = remember(page.scrollKey) { LazyListState() }
    LaunchedEffect(page.scrollKey) { collapse.show() }
    val sections = s.primaryLabels()
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 6.dp).collapseHost(collapse)) {
        val back = page.back ?: s.backTitle()
        if (back != null) BackBar(tr(back)) { s.onBackBar() }
        page.summary?.let { SummaryCard(it.icon, it.value, it.second, tr(it.caption)) }
        val tb = page.toolbar
        val showSections = back == null && sections.size > 1
        // The search field stays hidden until the search button is tapped (or a search is in progress).
        var searchOpen by remember(s, s.section) { mutableStateOf(false) }
        if (showSections || tb != null) {
            Column(Modifier.collapsing(collapse)) {
                if (page.summary != null) Spacer(Modifier.height(10.dp))
                if (tb != null && !tb.collapsible) {
                    if (showSections) {
                        FilterBar(sections.map { tr(it) }, s.section, { s.pickSection(it) })
                        Spacer(Modifier.height(10.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SearchField(tb.query, tb.onQuery, tr(tb.hint), Modifier.weight(1f), tb.onSubmit)
                        tb.icons.forEach {
                            Spacer(Modifier.width(4.dp))
                            RoundIconButton(it.icon, tr(it.label), it.onClick, selected = it.selected)
                        }
                    }
                    if (tb.filters.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        FilterBar(tb.filters.map { tr(it) }, tb.filter, tb.onFilter)
                    }
                } else {
                    val shown = tb != null && (searchOpen || tb.query.isNotEmpty())
                    // One row: the sections (or the filters when there are no sections), then the screen's buttons.
                    val filtersOnTop = !showSections && tb != null && tb.filters.isNotEmpty()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        when {
                            showSections -> FilterBar(sections.map { tr(it) }, s.section, { s.pickSection(it) }, Modifier.weight(1f))
                            filtersOnTop -> FilterBar(tb!!.filters.map { tr(it) }, tb.filter, tb.onFilter, Modifier.weight(1f))
                            else -> Spacer(Modifier.weight(1f))
                        }
                        if (tb != null) {
                            tb.icons.forEach {
                                Spacer(Modifier.width(4.dp))
                                RoundIconButton(it.icon, tr(it.label), it.onClick, selected = it.selected)
                            }
                            Spacer(Modifier.width(4.dp))
                            SearchToggle(shown) {
                                if (shown) {
                                    tb.onQuery("")
                                    searchOpen = false
                                } else searchOpen = true
                            }
                        }
                    }
                    if (tb != null) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = shown,
                            enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
                            exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
                        ) {
                            Column {
                                Spacer(Modifier.height(10.dp))
                                SearchField(tb.query, tb.onQuery, tr(tb.hint), Modifier.fillMaxWidth(), tb.onSubmit,
                                    autoFocus = searchOpen && tb.query.isEmpty(),
                                    onClose = { tb.onQuery(""); searchOpen = false })
                            }
                        }
                        if (tb.filters.isNotEmpty() && !filtersOnTop) {
                            Spacer(Modifier.height(10.dp))
                            FilterBar(tb.filters.map { tr(it) }, tb.filter, tb.onFilter)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        BlockList(page.blocks, listState)
    }
}

@Composable
private fun BackBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(jxShape(12)).clickable(role = Role.Button, onClick = onBack)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // ic_back is drawn for left-to-right and is not auto-mirrored: flip it for Arabic.
        val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
        Box(Modifier.size(40.dp).mirrored(rtl), contentAlignment = Alignment.Center) {
            Glyph(R.drawable.ic_back, Jx.text, 22.dp, tr("Back"))
        }
        Spacer(Modifier.width(6.dp))
        Text(title, color = Jx.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun Modifier.mirrored(on: Boolean): Modifier = if (on) graphicsLayer(scaleX = -1f) else this

@Composable
private fun BlockList(blocks: List<Block>, state: LazyListState) {
    LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp + com.medram.aurelserver.ui.shell.NavReserve.dp()),
        modifier = Modifier.fillMaxSize()) {
        blocks.forEachIndexed { i, b ->
            when (b) {
                is Block.Grid -> {
                    val rows = b.cells.chunked(b.columns)
                    items(rows.size, key = { r -> "g$i-$r" }) { r -> GridRow(rows[r], b.columns) }
                }
                is Block.Item -> item(key = b.key ?: "b$i") { ItemCard(b) }
                else -> item(key = "b$i") { BlockView(b, top = true) }
            }
        }
    }
}

/** Draws one block; [top] blocks sit directly in the list (items get their own card). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BlockView(b: Block, top: Boolean = false) {
    when (b) {
        is Block.Summary -> SummaryCard(b.icon, b.value, b.second, tr(b.caption))
        is Block.Label -> LabelView(b, top)
        is Block.Item -> if (top) ItemCard(b) else ItemRow(b)
        is Block.Grid -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { b.cells.chunked(b.columns).forEach { GridRow(it, b.columns) } }
        is Block.Panel -> PanelView(b)
        is Block.KV -> KVView(b)
        is Block.Body -> Text(
            if (b.translate) tr(b.text) else b.text, color = b.color?.let { Color(it) } ?: if (b.small) Jx.muted else Jx.text2,
            fontSize = if (b.small) 12.sp else 14.sp, lineHeight = if (b.small) 17.sp else 20.sp,
            fontFamily = if (b.mono) FontFamily.Monospace else null, maxLines = b.maxLines, overflow = TextOverflow.Ellipsis,
        )
        is Block.Buttons -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            b.acts.forEach { ActButton(it) }
        }
        is Block.Toggle -> ToggleView(b)
        is Block.Meter -> Column {
            if (b.title != null) Text(ltr(b.title), color = Jx.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace, maxLines = 2)
            Spacer(Modifier.height(6.dp))
            ProgressLine(b.fraction, color = Color(b.color))
            if (b.caption != null) {
                Spacer(Modifier.height(4.dp))
                Text(b.caption, color = Jx.muted, fontSize = 12.sp)
            }
        }
        is Block.Pager -> PagerView(b)
        is Block.Empty -> EmptyCard(tr(b.title), b.text?.let { tr(it) }, if (b.icon != 0) b.icon else R.drawable.ic_info_outline,
            b.act?.let { tr(it.label) }, b.act?.onClick)
        is Block.Failure -> FailureView(b)
        is Block.Loading -> Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(Modifier.height(14.dp))
            Text(tr(b.text), color = Jx.muted, fontSize = 13.sp)
        }
        is Block.Field -> FieldView(b)
        is Block.Choice -> ChoiceView(b)
        is Block.Segments -> FilterBar(b.labels.map { tr(it) }, b.selected, b.onSelect)
        is Block.Hero -> HeroView(b)
        is Block.Option -> SheetRow(b.icon, tr(b.title) + if (b.selected) "  ✓" else "", b.note?.let { tr(it) }, b.danger, b.onClick)
        is Block.Custom -> b.content()
    }
}

@Composable
private fun LabelView(b: Block.Label, top: Boolean) {
    Row(Modifier.fillMaxWidth().padding(top = if (top) 8.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(tr(b.text), color = if (b.accent) Jx.accent else Jx.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        b.action?.let { ActButton(it, compact = true) }
    }
}

@Composable
private fun ActButton(a: Act, compact: Boolean = true) {
    val busy = PageScreen.busyKeys[a.key ?: ""] == true && a.key != null
    PillButton(tr(a.label), a.onClick, style = a.style, icon = a.icon, enabled = a.enabled, busy = busy, compact = compact)
}

@Composable
internal fun PosterImage(p: Poster?, w: Dp, modifier: Modifier = Modifier) {
    val px = with(LocalDensity.current) { (w * 1.5f).roundToPx() }
    val key = p?.key?.let { (if (px <= 400) "s:" else "l:") + it }
    var bmp by remember(key) { mutableStateOf(key?.let { PosterCache.peek(it) }) }
    LaunchedEffect(key) {
        if (bmp == null && key != null && p != null) PosterCache.get(key, { p.load(px) }) { bmp = it }
    }
    Box(modifier.clip(jxShape(8)).background(Jx.inner)) {
        bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
    }
}

@Composable
private fun ItemCard(b: Block.Item) {
    JxCard(padding = 12.dp, onClick = b.onClick) { ItemBody(b) }
}

@Composable
private fun ItemRow(b: Block.Item) {
    var m = Modifier.fillMaxWidth().clip(jxShape(12))
    if (b.onClick != null) m = m.clickable(role = Role.Button, onClick = b.onClick)
    Column(m.padding(vertical = 8.dp)) { ItemBody(b) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemBody(b: Block.Item) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (b.poster != null) {
            PosterImage(b.poster, b.posterW.dp, Modifier.width(b.posterW.dp).aspectRatio(2f / 3f))
            Spacer(Modifier.width(12.dp))
        } else if (b.icon != 0) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(Jx.accentSoft), contentAlignment = Alignment.Center) {
                if (ServiceLooks.isColorLogo(b.icon)) {
                    Image(painterResource(b.icon), null, Modifier.size(26.dp))
                } else {
                    Glyph(b.icon, Jx.onAccentSoft, 20.dp)
                }
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(b.title, color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = b.titleLines, overflow = TextOverflow.Ellipsis)
            val tag = b.tag
            if (tag != null || !b.subtitle.isNullOrEmpty()) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (tag != null) {
                        StatusDot(Color(tag.color))
                        Spacer(Modifier.width(6.dp))
                        Text(tr(tag.text), color = Color(tag.color), fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        if (!b.subtitle.isNullOrEmpty()) Text(" · ", color = Jx.muted, fontSize = 12.sp)
                    }
                    if (!b.subtitle.isNullOrEmpty()) Text(b.subtitle, color = Jx.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (b.poster != null || b.icon != 0) MetaLines(b)
        }
        b.trailing?.let { RoundIconButton(it.icon, tr(it.label), it.onClick, Jx.accent, it.selected) }
    }
    if (b.poster == null && b.icon == 0) MetaLines(b)
    if (b.acts.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp)) { b.acts.forEach { ActButton(it) } }
    }
}

@Composable
private fun MetaLines(b: Block.Item) {
    if (b.progress != null) {
        Spacer(Modifier.height(8.dp))
        ProgressLine(b.progress, color = b.progressColor?.let { Color(it) } ?: Jx.accent)
    }
    if (!b.meta.isNullOrEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text(b.meta, color = Jx.muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    if (!b.note.isNullOrEmpty()) {
        Spacer(Modifier.height(4.dp))
        Text(b.note, color = b.noteColor?.let { Color(it) } ?: Jx.warn, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 4,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GridRow(cells: List<Cell>, columns: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        cells.forEach { c ->
            Column(Modifier.weight(1f).clip(jxShape(10)).clickable(role = Role.Button, onClick = c.onClick)) {
                Box {
                    PosterImage(c.poster, 120.dp, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                    c.tag?.let { Box(Modifier.padding(6.dp)) { Badge(tr(it.text), Color(it.color)) } }
                }
                Spacer(Modifier.height(6.dp))
                Text(c.title, color = Jx.text, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    lineHeight = 16.sp)
                if (c.sub.isNotEmpty()) Text(c.sub, color = Jx.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        repeat(columns - cells.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun PanelView(b: Block.Panel) {
    JxCard(Modifier.fillMaxWidth(), padding = 14.dp) {
        if (b.title != null || b.action != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr(b.title ?: ""), color = Jx.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                b.action?.let { ActButton(it) }
            }
            Spacer(Modifier.height(8.dp))
        }
        b.rows.forEachIndexed { i, r ->
            if (i > 0) {
                if (r is Block.Item && b.rows[i - 1] is Block.Item) JxDivider() else Spacer(Modifier.height(8.dp))
            }
            BlockView(r)
        }
    }
}

@Composable
private fun KVView(b: Block.KV) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Text(tr(b.label), color = Jx.muted, fontSize = 13.sp, modifier = Modifier.weight(0.42f))
        Spacer(Modifier.width(10.dp))
        Text(if (b.mono) ltr(b.value.ifEmpty { "—" }) else b.value.ifEmpty { "—" }, color = Jx.text, fontSize = 13.sp,
            fontFamily = if (b.mono) FontFamily.Monospace else null, modifier = Modifier.weight(0.58f))
    }
}

@Composable
private fun ToggleView(b: Block.Toggle) {
    Row(
        Modifier.fillMaxWidth().clip(jxShape(12)).clickable(enabled = b.enabled, role = Role.Switch) {
            val v = !b.state.value
            b.state.value = v
            b.onChange?.invoke(v)
        }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr(b.title), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            if (!b.note.isNullOrEmpty()) Text(tr(b.note), color = Jx.muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = b.state.value, enabled = b.enabled,
            onCheckedChange = { v -> b.state.value = v; b.onChange?.invoke(v) },
            colors = SwitchDefaults.colors(checkedTrackColor = Jx.accent, checkedThumbColor = Jx.onAccent),
        )
    }
}

@Composable
private fun PagerView(b: Block.Pager) {
    val pages = maxOf(1, (b.total + b.size - 1) / b.size)
    if (pages <= 1) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        PillButton(tr("Previous"), { b.onPage(b.page - 1) }, style = PillStyle.OUTLINE, enabled = b.page > 1, compact = true)
        Text(ltr("${b.page} / $pages"), color = Jx.muted, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
        PillButton(tr("Next"), { b.onPage(b.page + 1) }, style = PillStyle.OUTLINE, enabled = b.page < pages, compact = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FailureView(b: Block.Failure) {
    JxCard(Modifier.fillMaxWidth(), padding = 24.dp) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(64.dp).clip(CircleShape).background(Jx.bad.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Glyph(R.drawable.ic_warning, Jx.bad, 30.dp)
            }
            Spacer(Modifier.height(14.dp))
            Text(tr(b.title), color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (!b.text.isNullOrEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(tr(b.text), color = Jx.muted, fontSize = 13.sp, lineHeight = 19.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            if (b.acts.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) { b.acts.forEach { ActButton(it, compact = false) } }
            }
        }
    }
}

@Composable
private fun FieldView(b: Block.Field) {
    OutlinedTextField(
        value = b.state.value, onValueChange = { b.state.value = it },
        label = { Text(tr(b.label)) },
        placeholder = if (b.hint.isNotEmpty()) ({ Text(b.hint, maxLines = 1) }) else null,
        singleLine = b.lines <= 1, minLines = b.lines.coerceAtLeast(1),
        isError = b.error != null,
        supportingText = b.error?.let { e -> { Text(tr(e)) } },
        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = if (b.mono) FontFamily.Monospace else null, fontSize = 14.sp),
        keyboardOptions = KeyboardOptions(keyboardType = when {
            b.password -> KeyboardType.Password
            b.number -> KeyboardType.Decimal
            else -> KeyboardType.Text
        }),
        visualTransformation = if (b.password) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ChoiceView(b: Block.Choice) {
    var open by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier.fillMaxWidth().clip(jxShape(12)).background(Jx.inner).clickable(role = Role.DropdownList) { open = true }
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(tr(b.label), color = Jx.muted, fontSize = 12.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(b.options.getOrNull(b.selected.value)?.let { tr(it) } ?: "—", color = Jx.text, fontSize = 14.sp,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Glyph(R.drawable.ic_chevron_down, Jx.muted, 18.dp)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            b.options.forEachIndexed { i, o ->
                DropdownMenuItem(text = { Text(tr(o), fontWeight = if (i == b.selected.value) FontWeight.SemiBold else null) }, onClick = {
                    open = false
                    b.selected.value = i
                    b.onPick?.invoke(i)
                })
            }
        }
    }
}

/** A field showing a multi-value [summary]; tapping it opens the caller's picker. */
@Composable
internal fun MultiChoiceView(label: String, summary: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(jxShape(12)).background(Jx.inner).clickable(role = Role.DropdownList, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(tr(label), color = Jx.muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(summary, color = Jx.text, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Glyph(R.drawable.ic_chevron_down, Jx.muted, 18.dp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroView(b: Block.Hero) {
    JxCard(Modifier.fillMaxWidth(), padding = 14.dp) {
        Row(verticalAlignment = Alignment.Top) {
            PosterImage(b.poster, 96.dp, Modifier.width(96.dp).aspectRatio(2f / 3f))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(b.title, color = Jx.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (b.caption.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(b.caption, color = Jx.muted, fontSize = 12.sp, lineHeight = 17.sp)
                }
                if (b.tags.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        b.tags.forEach { Badge(tr(it.text), Color(it.color)) }
                    }
                }
            }
        }
        if (!b.text.isNullOrEmpty()) {
            var open by remember(b.text) { mutableStateOf(false) }
            Spacer(Modifier.height(12.dp))
            Text(b.text, color = Jx.text2, fontSize = 13.sp, lineHeight = 19.sp, maxLines = if (open) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.clickable { open = !open })
        }
    }
}

/**
 * A sheet that stays put: dragging or scrolling never closes it, nor does a tap beside it; only Back or its own
 * buttons do. Its header stays on top while the blocks scroll.
 */
@Composable
private fun SheetView(@Suppress("UNUSED_PARAMETER") s: PageScreen<*>, sheet: PageScreen<*>.Sheet) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { sheet.dismiss() },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.BottomCenter) {
            androidx.compose.material3.Surface(
                Modifier.fillMaxWidth().padding(top = 48.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = Jx.card,
            ) { SheetBody(sheet) }
        }
    }
}

/** What a sheet shows: title and header fixed, the blocks in a lazy list, the buttons at the bottom. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SheetBody(sheet: PageScreen<*>.Sheet) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(top = 16.dp, bottom = 16.dp)) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            if (sheet.title != null) SheetTitle(tr(sheet.title), sheet.subtitle)
            sheet.header.forEach {
                Spacer(Modifier.height(8.dp))
                BlockView(it)
            }
            Spacer(Modifier.height(4.dp))
        }
        val blocks = sheet.blocks
        LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(horizontal = 20.dp)) {
            items(blocks.size, key = { i -> (blocks[i] as? Block.Item)?.key ?: "s$i" }) { i ->
                val b = blocks[i]
                if (i > 0) {
                    if (b is Block.Item && blocks[i - 1] is Block.Item) JxDivider() else if (b !is Block.Option) Spacer(Modifier.height(10.dp))
                }
                BlockView(b)
            }
        }
        if (sheet.buttons.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp)) { sheet.buttons.forEach { ActButton(it, compact = false) } }
        }
    }
}

@Composable
private fun DialogView(s: PageScreen<*>, d: PageScreen.Dialog) {
    AlertDialog(
        onDismissRequest = { s.dialog = null },
        containerColor = Jx.card,
        title = { Text(tr(d.title), color = Jx.text) },
        text = { Text(tr(d.message), color = Jx.text2, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = { s.dialog = null; d.onYes?.invoke() }) {
                Text(tr(d.positive), color = if (d.destructive) Jx.bad else Jx.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = if (d.onYes != null) ({ TextButton(onClick = { s.dialog = null }) { Text(tr("Cancel"), color = Jx.text2) } }) else null,
    )
}
