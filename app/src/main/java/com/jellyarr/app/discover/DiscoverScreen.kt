package com.jellyarr.app.discover

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

private fun tr(s: String): String = I18n.tr(s)

/** The Discover screen, hosted in the main activity as a plain View. */
class DiscoverView(private val act: Activity) {
    private val repo = DiscoverRepository(act.applicationContext)
    private var tick by mutableIntStateOf(0)

    val view: ComposeView = ComposeView(act).apply {
        setContent { DiscoverTheme { DiscoverScreen(repo, tick) } }
    }

    /** Called when the tab is shown again: re-reads the library state. */
    fun refresh() { tick++ }
}

@Composable
private fun DiscoverTheme(content: @Composable () -> Unit) {
    val dark = AppTheme.isDark()
    val c = { v: Int -> Color(v) }
    val scheme = if (dark) darkColorScheme(
        primary = c(AppTheme.accent()), onPrimary = c(AppTheme.onAccent()),
        primaryContainer = c(AppTheme.accentContainer()), onPrimaryContainer = c(AppTheme.onAccentContainer()),
        secondaryContainer = c(AppTheme.accentContainer()), onSecondaryContainer = c(AppTheme.onAccentContainer()),
        background = c(AppTheme.bg()), surface = c(AppTheme.bg()), onBackground = c(AppTheme.text()), onSurface = c(AppTheme.text()),
        surfaceVariant = c(AppTheme.card()), surfaceContainer = c(AppTheme.card()), surfaceContainerHigh = c(AppTheme.inner()),
        surfaceContainerLow = c(AppTheme.card()), onSurfaceVariant = c(AppTheme.textSecondary()),
        outline = c(AppTheme.outlineStrong()), outlineVariant = c(AppTheme.outline()), error = c(AppTheme.danger()),
    ) else lightColorScheme(
        primary = c(AppTheme.accent()), onPrimary = c(AppTheme.onAccent()),
        primaryContainer = c(AppTheme.accentContainer()), onPrimaryContainer = c(AppTheme.onAccentContainer()),
        secondaryContainer = c(AppTheme.accentContainer()), onSecondaryContainer = c(AppTheme.onAccentContainer()),
        background = c(AppTheme.bg()), surface = c(AppTheme.bg()), onBackground = c(AppTheme.text()), onSurface = c(AppTheme.text()),
        surfaceVariant = c(AppTheme.card()), surfaceContainer = c(AppTheme.card()), surfaceContainerHigh = c(AppTheme.inner()),
        surfaceContainerLow = c(AppTheme.card()), onSurfaceVariant = c(AppTheme.textSecondary()),
        outline = c(AppTheme.outlineStrong()), outlineVariant = c(AppTheme.outline()), error = c(AppTheme.danger()),
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

private class Shelf(val title: String, val type: String, val catalog: String, val extra: String? = null)

private fun shelves(filter: Int): List<Shelf> {
    val year = Calendar.getInstance().get(Calendar.YEAR).toString()
    val movies = listOf(
        Shelf(tr("Popular movies"), "movie", "top"),
        Shelf(tr("New movies"), "movie", "year", "genre=$year"),
        Shelf(tr("Top rated movies"), "movie", "imdbRating"),
        Shelf(tr("Action"), "movie", "top", "genre=Action"),
        Shelf(tr("Comedy"), "movie", "top", "genre=Comedy"),
        Shelf(tr("Animation"), "movie", "top", "genre=Animation"),
        Shelf(tr("Sci-Fi"), "movie", "top", "genre=Sci-Fi"),
        Shelf(tr("Horror"), "movie", "top", "genre=Horror"),
    )
    val series = listOf(
        Shelf(tr("Popular series"), "series", "top"),
        Shelf(tr("New series"), "series", "year", "genre=$year"),
        Shelf(tr("Top rated series"), "series", "imdbRating"),
        Shelf(tr("Drama"), "series", "top", "genre=Drama"),
        Shelf(tr("Crime"), "series", "top", "genre=Crime"),
        Shelf(tr("Animation"), "series", "top", "genre=Animation"),
    )
    return when (filter) {
        1 -> movies
        2 -> series
        else -> listOf(movies[0], series[0], movies[1], series[1], movies[2], series[2], movies[3], series[3], movies[5], series[5])
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiscoverScreen(repo: DiscoverRepository, tick: Int) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val haptic = LocalHapticFeedback.current
    var filter by remember { mutableIntStateOf(0) } // 0 all, 1 movies, 2 series
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf<List<Pair<Shelf, List<Title>>>>(emptyList()) }
    var results by remember { mutableStateOf<List<Title>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }
    var library by remember { mutableStateOf(repo.library) }
    var selected by remember { mutableStateOf<Title?>(null) }
    var adding by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(tick) {
        withContext(Dispatchers.IO) { repo.refreshLibrary() }
        library = repo.library
    }
    LaunchedEffect(filter, reload) {
        loading = rows.isEmpty()
        val list = shelves(filter)
        val loaded = withContext(Dispatchers.IO) {
            coroutineScope { list.map { s -> async { s to repo.catalog(s.type, s.catalog, s.extra) } }.awaitAll() }
        }
        rows = loaded.filter { it.second.isNotEmpty() }
        loading = false
    }
    LaunchedEffect(submitted, filter) {
        if (submitted.isBlank()) { results = null; return@LaunchedEffect }
        results = emptyList()
        val types = when (filter) { 1 -> listOf("movie"); 2 -> listOf("series"); else -> listOf("movie", "series") }
        results = withContext(Dispatchers.IO) {
            coroutineScope { types.map { t -> async { repo.search(t, submitted) } }.awaitAll() }
        }.flatten().sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 }
    }

    val addTitle: (Title) -> Unit = { t ->
        if (adding == null) {
            adding = t.imdb
            scope.launch {
                val err = withContext(Dispatchers.IO) {
                    try { repo.add(t); null } catch (e: Throwable) { e.message ?: e.javaClass.simpleName }
                }
                adding = null
                library = repo.library
                if (err == null) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                snackbar.showSnackbar(if (err == null) tr("Added. It will download automatically.") else tr(friendly(err, t.type)))
            }
        }
    }

    val focus = LocalFocusManager.current
    Box(Modifier.fillMaxSize()) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // ---- header: title, search, type filter
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    tr("Discover"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { reload++; scope.launch { withContext(Dispatchers.IO) { repo.refreshLibrary() }; library = repo.library } }) {
                    Icon(Icons.Filled.Refresh, contentDescription = tr("Refresh"))
                }
            }
            TextField(
                value = query,
                onValueChange = { query = it; if (it.isEmpty()) submitted = "" },
                placeholder = { Text(tr("Search movies and series")) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = ""; submitted = ""; focus.clearFocus() }) {
                        Icon(Icons.Filled.Clear, contentDescription = tr("Clear"))
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submitted = query; focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                listOf(tr("All"), tr("Movies"), tr("Series")).forEachIndexed { i, label ->
                    SegmentedButton(
                        selected = filter == i,
                        onClick = { filter = i },
                        shape = SegmentedButtonDefaults.itemShape(i, 3),
                    ) { Text(label) }
                }
            }
            Spacer(Modifier.height(8.dp))

            Crossfade(targetState = results != null, label = "mode") { searching ->
                if (searching) {
                    val list = results.orEmpty()
                    if (list.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (submitted.isNotBlank() && results != null) CircularProgressIndicator()
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(108.dp),
                            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(list, key = { it.type + it.imdb }) { t ->
                                PosterCard(t, library[t.imdb], Modifier.fillMaxWidth()) { selected = t }
                            }
                        }
                    }
                } else if (loading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else if (rows.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(tr("Could not load the lists"), style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(tr("Check the internet connection and try again."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(16.dp))
                            FilledTonalButton(onClick = { reload++ }) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(tr("Retry"))
                            }
                        }
                    }
                } else {
                    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
                        item(key = "hero") {
                            val hero = rows.flatMap { it.second.take(4) }.filter { it.background != null }.distinctBy { it.imdb }.take(8)
                            if (hero.isNotEmpty()) Hero(hero, library, adding, addTitle) { selected = it }
                        }
                        items(rows, key = { it.first.type + it.first.catalog + it.first.extra }) { (shelf, titles) ->
                            ShelfRow(shelf.title, titles, library) { selected = it }
                        }
                    }
                }
            }
        }
    }

    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }

    selected?.let { t ->
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { selected = null }, sheetState = sheet) {
            DetailSheet(t, library[t.imdb], adding == t.imdb) { addTitle(t) }
        }
    }
}

private fun friendly(err: String, type: String): String {
    val e = err.lowercase()
    return when {
        "connect" in e || "refused" in e || "not running" in e || "offline" in e ->
            if (type == "movie") "Radarr is not running. Start it from the Services tab." else "Sonarr is not running. Start it from the Services tab."
        "already" in e || "exists" in e -> "It is already in your library."
        else -> err
    }
}

@Composable
private fun Hero(items: List<Title>, library: Map<String, LibState>, adding: String?, onAdd: (Title) -> Unit, onOpen: (Title) -> Unit) {
    val pager = rememberPagerState { items.size }
    LaunchedEffect(pager) {
        while (true) {
            delay(6000)
            if (!pager.isScrollInProgress) pager.animateScrollToPage((pager.currentPage + 1) % items.size)
        }
    }
    Column {
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = 16.dp),
            pageSpacing = 12.dp,
            modifier = Modifier.padding(top = 8.dp),
        ) { page ->
            val t = items[page]
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(onClickLabel = tr("Details")) { onOpen(t) },
            ) {
                AsyncImage(model = t.background, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f)),
                    ),
                )
                Row(Modifier.align(Alignment.BottomStart).padding(16.dp), verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f)) {
                        Text(t.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.dp))
                        MetaLine(t, Color.White.copy(alpha = 0.85f))
                    }
                    Spacer(Modifier.width(12.dp))
                    AddButton(library[t.imdb], adding == t.imdb) { onAdd(t) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.Center) {
            repeat(items.size) { i ->
                val on = pager.currentPage == i
                Box(
                    Modifier.padding(horizontal = 3.dp).size(width = if (on) 18.dp else 6.dp, height = 6.dp).clip(CircleShape)
                        .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                )
            }
        }
    }
}

/** Round icon button: add (auto-download), adding, or the library state. */
@Composable
private fun AddButton(state: LibState?, busy: Boolean, onAdd: () -> Unit) {
    when {
        busy -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp, color = Color.White)
        }
        state == LibState.AVAILABLE -> FilledIconButton(
            onClick = {}, enabled = false, modifier = Modifier.size(48.dp),
            colors = IconButtonDefaults.filledIconButtonColors(disabledContainerColor = Color(AppTheme.success()), disabledContentColor = Color.White),
        ) { Icon(Icons.Filled.CheckCircle, contentDescription = tr("In your library")) }
        state == LibState.WANTED -> FilledIconButton(
            onClick = {}, enabled = false, modifier = Modifier.size(48.dp),
            colors = IconButtonDefaults.filledIconButtonColors(disabledContainerColor = MaterialTheme.colorScheme.primaryContainer, disabledContentColor = MaterialTheme.colorScheme.onPrimaryContainer),
        ) { Icon(Icons.Filled.Check, contentDescription = tr("Added, downloading")) }
        else -> FilledIconButton(onClick = onAdd, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.Add, contentDescription = tr("Add to library"))
        }
    }
}

@Composable
private fun MetaLine(t: Title, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val parts = listOfNotNull(t.year.ifEmpty { null }, if (t.type == "movie") tr("Movie") else tr("Series"))
        Text(parts.joinToString(" · "), color = color, fontSize = 13.sp)
        if (t.rating.isNotEmpty()) {
            Text("  ·  ", color = color, fontSize = 13.sp)
            Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFF5C518), modifier = Modifier.size(14.dp))
            Text(" " + t.rating, color = color, fontSize = 13.sp)
        }
    }
}

@Composable
private fun ShelfRow(title: String, items: List<Title>, library: Map<String, LibState>, onOpen: (Title) -> Unit) {
    Column(Modifier.padding(top = 20.dp)) {
        Text(
            title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.imdb }) { t -> PosterCard(t, library[t.imdb], Modifier.width(112.dp)) { onOpen(t) } }
        }
    }
}

@Composable
private fun PosterCard(t: Title, state: LibState?, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.semantics { contentDescription = t.name }.clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            AsyncImage(model = t.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (state != null) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).clip(CircleShape)
                        .background(if (state == LibState.AVAILABLE) Color(AppTheme.success()) else MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (state == LibState.AVAILABLE) Icons.Filled.CheckCircle else Icons.Filled.Check,
                        contentDescription = if (state == LibState.AVAILABLE) tr("In your library") else tr("Added, downloading"),
                        tint = Color.White, modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Text(
            t.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
        )
    }
}

@Composable
private fun DetailSheet(t: Title, state: LibState?, busy: Boolean, onAdd: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            AsyncImage(model = t.background ?: t.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to MaterialTheme.colorScheme.surfaceContainerLow)))
        }
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.Bottom) {
            AsyncImage(
                model = t.poster, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.width(92.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(t.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                MetaLine(t, MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (t.genres.isNotEmpty()) {
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(t.genres) { g ->
                    Text(
                        tr(g), style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
        if (t.description.isNotEmpty()) {
            Text(
                t.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp).clickable { expanded = !expanded },
            )
        }
        Spacer(Modifier.height(20.dp))
        val label = when (state) {
            LibState.AVAILABLE -> tr("In your library")
            LibState.WANTED -> tr("Added, downloading")
            else -> tr("Add to library")
        }
        Button(
            onClick = onAdd, enabled = state == null && !busy,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(min = 52.dp),
            shape = RoundedCornerShape(16.dp),
        ) {
            AnimatedVisibility(busy, enter = fadeIn(), exit = fadeOut()) {
                CircularProgressIndicator(Modifier.size(18.dp).padding(end = 0.dp), strokeWidth = 2.dp)
            }
            if (!busy) Icon(if (state == null) Icons.Filled.Add else Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, fontWeight = FontWeight.SemiBold)
        }
        if (state == null) {
            Text(
                if (t.type == "movie") tr("Radarr adds it and downloads the best release automatically.")
                else tr("Sonarr adds every season and downloads the episodes automatically."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}
