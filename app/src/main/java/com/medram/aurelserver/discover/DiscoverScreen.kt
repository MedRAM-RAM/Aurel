package com.medram.aurelserver.discover

import com.medram.aurelserver.ui.design.collapseHost
import com.medram.aurelserver.ui.design.collapsing
import com.medram.aurelserver.ui.design.jxShape
import android.app.Activity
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.FilterChip
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Calendar

private fun tr(s: String): String = I18n.displayText(I18n.tr(s))

/** The Discover screen, hosted in the main activity as a plain View. */
class DiscoverView(private val act: Activity) {
    private val repo = DiscoverRepository(act.applicationContext)
    private var tick by mutableIntStateOf(0)

    /** Bumped by the app header's buttons: reload the lists, open the settings sheet. */
    private var reloadRequest by mutableIntStateOf(0)
    private var settingsRequest by mutableIntStateOf(0)
    private var searchRequest by mutableIntStateOf(0)
    fun reload() { reloadRequest++ }
    /** The header's search button: shows or hides the search field. */
    fun toggleSearch() { searchRequest++ }
    fun openSettings() { settingsRequest++ }

    /** Opens the Radarr movie / Sonarr series page (the same page as for titles added earlier). */
    private val openTrakt: () -> Unit = { (act as? com.medram.aurelserver.AurelActivity)?.openTraktSettings() }

    private val openPage: (Boolean, Int) -> Unit = { movie, id ->
        (act as? com.medram.aurelserver.AurelActivity)?.openFromDiscover(movie, id)
    }

    val view: ComposeView = ComposeView(act).apply {
        setContent { DiscoverTheme { DiscoverScreen(repo, tick, reloadRequest, settingsRequest, searchRequest, openTrakt, openPage) } }
    }

    /** Called when the tab is shown again: re-reads the library state. */
    fun refresh() { tick++ }
}

@Composable
private fun DiscoverTheme(content: @Composable () -> Unit) {
    val themeVersion = com.medram.aurelserver.Retheme.version.intValue
    androidx.compose.runtime.key(themeVersion) {
    val scheme = com.medram.aurelserver.ui.design.jxColorScheme()
    MaterialTheme(colorScheme = scheme, shapes = com.medram.aurelserver.ui.design.jxShapes(), content = content)
    }
}

@Immutable
private class Shelf(val title: String, val type: String, val catalog: String, val extra: String? = null) {
    val key: String get() = "$type/$catalog/${extra ?: ""}"
}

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
private fun DiscoverScreen(repo: DiscoverRepository, tick: Int, reloadRequest: Int, settingsRequest: Int, searchRequest: Int, openTrakt: () -> Unit, openPage: (Boolean, Int) -> Unit) {
    val scope = rememberCoroutineScope()
    val appCtxEarly = LocalContext.current.applicationContext
    val snackbar = remember { SnackbarHostState() }
    val haptic = LocalHapticFeedback.current
    var filter by remember { mutableIntStateOf(0) } // 0 all, 1 movies, 2 series
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    // Lists by shelf key: absent = not loaded yet (skeleton), empty = nothing came back (row hidden).
    val data = remember { mutableStateMapOf<String, List<Title>>() }
    var results by remember { mutableStateOf<List<Title>?>(null) }
    var latest by remember { mutableStateOf<List<Title>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var library by remember { mutableStateOf(repo.library) }
    var selected by remember { mutableStateOf<Title?>(null) }
    var adding by remember { mutableStateOf<String?>(null) }
    var addOpts by remember { mutableStateOf(AddOptions()) }
    var filters by remember { mutableStateOf(Filters()) }
    var showFilters by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }
    var listsVersion by remember { mutableIntStateOf(0) }
    var dismissed by remember { mutableStateOf(DiscoverPrefs.dismissed(appCtxEarly)) }
    var openShelf by remember { mutableStateOf<Shelf?>(null) }
    var person by remember { mutableStateOf<TraktDiscover.Person?>(null) }
    val traktDefs = remember(reload, listsVersion) { if (TraktDiscover.available(appCtxEarly)) TraktDiscover.defs(appCtxEarly) else emptyList() }
    val trakt = remember { mutableStateMapOf<String, List<Title>>() }
    val appCtx = LocalContext.current.applicationContext
    var history by remember { mutableStateOf(DiscoverStore.history(appCtx)) }
    var saved by remember { mutableStateOf(DiscoverStore.saved(appCtx)) }
    LaunchedEffect(searchRequest) {
        if (searchRequest > 0) { searchOpen = !searchOpen; if (!searchOpen) { query = ""; submitted = "" } }
    }
    LaunchedEffect(searchOpen) { if (searchOpen) searchFocus.requestFocus() }
    val search: (String) -> Unit = { q -> if (q.isNotBlank()) { history = DiscoverStore.pushHistory(appCtx, q) }; submitted = q }
    LaunchedEffect(Unit) { addOpts = AddOptions(minAvailability = DiscoverPrefs.minAvailability(appCtx), searchNow = DiscoverPrefs.searchNow(appCtx)) }
    var hideLibrary by remember { mutableStateOf(DiscoverPrefs.hideLibrary(appCtx)) }
    var posterSize by remember { mutableStateOf(DiscoverPrefs.posterSize(appCtx)) }
    var showSettings by remember { mutableStateOf(false) }
    LaunchedEffect(settingsRequest) { if (settingsRequest > 0) showSettings = true }
    LaunchedEffect(reloadRequest) {
        if (reloadRequest > 0) {
            reload++
            withContext(Dispatchers.IO) { repo.refreshLibrary() }
            library = repo.library
        }
    }
    val collapse = com.medram.aurelserver.ui.design.rememberCollapseState()
    LaunchedEffect(submitted, filter) { collapse.show() }
    var picker by remember { mutableStateOf<Pair<Title, JSONObject>?>(null) }
    val posterW = when (posterSize) { "s" -> 96.dp; "l" -> 136.dp; else -> 112.dp }
    val shelfList = remember(filter) { shelves(filter) }

    LaunchedEffect(tick) {
        withContext(Dispatchers.IO) { repo.refreshLibrary() }
        library = repo.library
    }
    LaunchedEffect(filter, reload) {
        // 1) the saved copies, at once (no network): the screen is full the moment it opens
        val saved = withContext(Dispatchers.IO) { shelfList.associate { it.key to repo.cached(it.type, it.catalog, it.extra) } }
        saved.forEach { (k, v) -> if (v != null && data[k] == null) data[k] = v }
        // 2) fresh lists, top rows first and three at a time, each shown as soon as it arrives
        val gate = Semaphore(2)
        shelfList.forEach { s ->
            if (repo.isFresh(s.type, s.catalog, s.extra) && data[s.key] != null) return@forEach
            launch {
                gate.withPermit {
                    val list = withContext(Dispatchers.IO) { repo.catalog(s.type, s.catalog, s.extra) }
                    if (list.isNotEmpty() || data[s.key] == null) data[s.key] = list
                }
            }
        }
    }
    LaunchedEffect(reload) {
        latest = withContext(Dispatchers.IO) { repo.latestReleases() }
    }
    // Trakt shelves: each shows as soon as it arrives; "Similar to your library" waits until the library is read.
    LaunchedEffect(traktDefs, library.items.size) {
        val lib = library.typed()
        val gate = Semaphore(2)
        traktDefs.forEach { d ->
            if (d.key == "trakt-similar" && lib.isEmpty()) return@forEach
            launch { gate.withPermit { trakt[d.key] = withContext(Dispatchers.IO) { d.load(appCtxEarly, lib) } } }
        }
    }
    LaunchedEffect(submitted, filter) {
        if (submitted.isBlank()) { results = null; return@LaunchedEffect }
        results = emptyList()
        val types = when (filter) { 1 -> listOf("movie"); 2 -> listOf("series"); else -> listOf("movie", "series") }
        val found = ArrayList<Title>()
        types.map { t -> launch { val r = withContext(Dispatchers.IO) { repo.search(t, submitted) }; found += r } }.forEach { it.join() }
        results = found.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 }
    }

    /** After an add: open the title's page in Radarr / Sonarr, or say what went wrong. */
    suspend fun done(err: String?, t: Title, id: Int) {
        library = repo.library
        if (err == null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            selected = null
            if (id > 0) {
                android.widget.Toast.makeText(appCtx, tr("Added. It will download automatically."), android.widget.Toast.LENGTH_SHORT).show()
                openPage(t.type == "movie", id)
                return
            }
        }
        snackbar.showSnackbar(if (err == null) tr("Added. It will download automatically.") else tr(friendly(err, t.type)))
    }

    val addTitle: (Title) -> Unit = { t ->
        if (adding == null) {
            adding = t.imdb
            scope.launch {
                if (t.type == "series" && DiscoverPrefs.askEpisodes(appCtx)) {
                    // find the series in Sonarr first, then ask which episodes
                    val found = withContext(Dispatchers.IO) {
                        try { repo.lookupSeries(t) to null } catch (e: Throwable) { null to (e.message ?: e.javaClass.simpleName) }
                    }
                    adding = null
                    val lookup = found.first
                    if (lookup != null) picker = t to lookup else done(found.second, t, 0)
                } else {
                    var id = 0
                    val err = withContext(Dispatchers.IO) {
                        try { id = repo.add(t, addOpts); null } catch (e: Throwable) { e.message ?: e.javaClass.simpleName }
                    }
                    adding = null
                    done(err, t, id)
                }
            }
        }
    }

    val addPicked: (Title, JSONObject, Monitor, List<Int>) -> Unit = { t, lookup, monitor, seasons ->
        picker = null
        adding = t.imdb
        scope.launch {
            var id = 0
            val err = withContext(Dispatchers.IO) {
                try { id = repo.addSeries(lookup, monitor, seasons, addOpts); repo.markWanted(t.imdb, id); null } catch (e: Throwable) { e.message ?: e.javaClass.simpleName }
            }
            adding = null
            done(err, t, id)
        }
    }

    /** A title already added: open its page; otherwise add it. */
    val primaryAction: (Title) -> Unit = { t ->
        val id = library.id(t.imdb)
        if (library[t.imdb] != null && id > 0) { selected = null; openPage(t.type == "movie", id) } else if (library[t.imdb] == null) addTitle(t)
    }

    val focus = LocalFocusManager.current
    Box(Modifier.fillMaxSize()) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().collapseHost(collapse)) {
            // ---- search and type filter (they slide away while a list scrolls down); the title, refresh and
            // settings buttons are in the app header
            Column(Modifier.collapsing(collapse)) {
            if (searchOpen) TextField(
                value = query,
                onValueChange = { query = it; if (it.isEmpty()) submitted = "" },
                placeholder = { Text(tr("Search movies and series")) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = ""; submitted = "" }) {
                        Icon(Icons.Filled.Clear, contentDescription = tr("Clear"))
                    }
                },
                singleLine = true,
                shape = jxShape(28),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search(query); focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    .focusRequester(searchFocus).onFocusChanged { searchFocused = it.isFocused },
            )
            // the last five searches, only while the field is focused; typing narrows them
            val suggestions = history.filter { query.isBlank() || (it.startsWith(query.trim(), true) && !it.equals(query.trim(), true)) }.take(5)
            if (searchOpen && searchFocused && suggestions.isNotEmpty()) {
                Surface(
                    shape = jxShape(16), tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
                ) {
                    Column {
                        suggestions.forEach { q ->
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { query = q; search(q); focus.clearFocus() }.padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) { Text(q, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        TextButton(onClick = { DiscoverStore.clearHistory(appCtx); history = emptyList() }, modifier = Modifier.padding(start = 8.dp)) { Text(tr("Clear history")) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                    listOf(tr("All"), tr("Movies"), tr("Series")).forEachIndexed { i, label ->
                        SegmentedButton(
                            selected = filter == i,
                            onClick = { filter = i },
                            shape = SegmentedButtonDefaults.itemShape(i, 3),
                        ) { Text(label, maxLines = 1) }
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (filters.active) FilledTonalButton(onClick = { showFilters = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr("Filter")) }
                else OutlinedButton(onClick = { showFilters = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr("Filter")) }
            }
            Spacer(Modifier.height(8.dp))
            }

            val searching = results != null
            if (searching) {
                val list = remember(results, library, hideLibrary, filters) { filters.apply(results.orEmpty().filter { !hideLibrary || library[it.imdb] == null }) }
                if (list.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (submitted.isNotBlank()) CircularProgressIndicator()
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(posterW - 4.dp),
                        contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp + com.medram.aurelserver.ui.shell.NavReserve.dp()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(list, key = { it.type + it.imdb }) { t ->
                            PosterCard(t, library[t.imdb], Modifier.fillMaxWidth()) { selected = t }
                        }
                    }
                }
            } else {
                val allFailed = shelfList.all { data[it.key]?.isEmpty() == true }
                if (allFailed) {
                    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(tr("Could not load the lists"), style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(tr("Check the internet connection and try again."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(16.dp))
                            FilledTonalButton(onClick = { shelfList.forEach { data.remove(it.key) }; reload++ }) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(tr("Retry"))
                            }
                        }
                    }
                } else {
                    val first = data[shelfList[0].key]
                    val second = data[shelfList.getOrNull(1)?.key ?: ""]
                    val hero = remember(first, second) {
                        listOfNotNull(first, second).flatMap { it.take(4) }.filter { it.background != null }.distinctBy { it.imdb }.take(5)
                    }
                    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp + com.medram.aurelserver.ui.shell.NavReserve.dp()), modifier = Modifier.fillMaxSize()) {
                        if ("whatsnew-5.0.20" !in dismissed) item(key = "msg-new", contentType = "msg") {
                            InfoBanner(
                                tr("What's new in Discover"),
                                tr("Add with the quality profile and folder you choose, filter and sort every list, View all, search history, Watch later, trailers, cast and similar titles, and rows from Trakt."),
                                null, {}, { DiscoverPrefs.dismiss(appCtx, "whatsnew-5.0.20"); dismissed = DiscoverPrefs.dismissed(appCtx) },
                            )
                        }
                        // only for people who have not connected Trakt
                        if ("trakt-promo" !in dismissed && (TRAKT_PROMO_FOR_ALL || !com.medram.aurelserver.services.TraktApi.isConnected(appCtx))) item(key = "msg-trakt", contentType = "msg") {
                            InfoBanner(
                                tr("Get more with Trakt"),
                                tr("Add your Trakt Client ID and sign in to get cast and similar titles, Coming soon and Trending rows, recommendations made for you, and your own Trakt lists as rows."),
                                tr("Open Trakt settings"), openTrakt, { DiscoverPrefs.dismiss(appCtx, "trakt-promo"); dismissed = DiscoverPrefs.dismissed(appCtx) },
                            )
                        }
                        // for people who closed both messages above: Trakt lists can replace Discover
                        if ("trakt-instead" !in dismissed && "whatsnew-5.0.20" in dismissed && "trakt-promo" in dismissed) item(key = "msg-instead", contentType = "msg") {
                            InfoBanner(
                                tr("You can do without Discover"),
                                tr("Trakt can replace this screen: create a private Trakt list called Download, add any movie or series to it on Trakt, and your server adds it by itself. Settings > Trakt > Lists has a button that sets it up."),
                                tr("Open Trakt settings"), openTrakt, { DiscoverPrefs.dismiss(appCtx, "trakt-instead"); dismissed = DiscoverPrefs.dismissed(appCtx) },
                            )
                        }
                        if (filter != 2) item(key = "latest", contentType = "latest") {
                            val fresh = latest
                            if (fresh == null) ShelfSkeleton(tr("Latest releases"), posterW)
                            else if (fresh.isNotEmpty()) LatestRow(fresh, library, posterW) { selected = it }
                        }
                        if (saved.isNotEmpty()) item(key = "later", contentType = "shelf") {
                            val mine = remember(saved, filter) { saved.filter { filter == 0 || (filter == 1) == (it.type == "movie") } }
                            if (mine.isNotEmpty()) ShelfRow(tr("Watch later"), mine, library, posterW) { selected = it }
                        }
                        item(key = "hero", contentType = "hero") {
                            if (hero.isNotEmpty()) Hero(hero, library, adding, primaryAction) { selected = it }
                            else if (first == null) HeroSkeleton()
                        }
                        items(traktDefs.filter { filter == 0 || it.type == "both" || (filter == 1) == (it.type == "movie") }, key = { it.key }, contentType = { "shelf" }) { d ->
                            val titles = trakt[d.key]
                            if (titles != null) {
                                val shown = remember(titles, library, hideLibrary, filters, filter) { filters.apply(titles.filter { (!hideLibrary || library[it.imdb] == null) && (filter == 0 || (filter == 1) == (it.type == "movie")) }) }
                                if (shown.isNotEmpty()) ShelfRow(if (d.key.startsWith("trakt-list-")) d.title else tr(d.title), shown, library, posterW) { selected = it }
                            }
                        }
                        items(shelfList, key = { it.key }, contentType = { "shelf" }) { shelf ->
                            val titles = data[shelf.key]
                            if (titles == null) {
                                ShelfSkeleton(shelf.title, posterW)
                            } else {
                                val shown = remember(titles, library, hideLibrary, filters) { filters.apply(titles.filter { !hideLibrary || library[it.imdb] == null }) }
                                if (shown.isNotEmpty()) ShelfRow(shelf.title, shown, library, posterW, onViewAll = { openShelf = shelf }) { selected = it }
                            }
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
            DetailSheet(
                t, library[t.imdb], library.id(t.imdb) > 0, adding == t.imdb, repo, addOpts,
                onOpts = { addOpts = it; DiscoverPrefs.setMinAvailability(appCtx, it.minAvailability); DiscoverPrefs.setSearchNow(appCtx, it.searchNow) },
                onOpenTitle = { selected = it }, onPerson = { person = it },
                saved = saved.any { it.imdb == t.imdb },
                onSave = { saved = DiscoverStore.toggleSaved(appCtx, t) },
            ) { primaryAction(t) }
        }
    }
    person?.let { p ->
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { person = null }, sheetState = sheet) {
            PersonWorks(p, library, posterW) { person = null; selected = it }
        }
    }
    openShelf?.let { sh ->
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { openShelf = null }, sheetState = sheet) {
            ViewAll(sh, repo, library, posterW, filters, hideLibrary) { selected = it }
        }
    }
    if (showFilters) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val genres = remember(data.size, showFilters) { data.values.flatten().flatMap { it.genres }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(14).map { it.key } }
        ModalBottomSheet(onDismissRequest = { showFilters = false }, sheetState = sheet) {
            FilterSheet(filters, genres) { filters = it }
        }
    }
    picker?.let { (t, lookup) ->
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { picker = null }, sheetState = sheet) {
            EpisodePicker(t, lookup) { monitor, seasons -> addPicked(t, lookup, monitor, seasons) }
        }
    }
    if (showSettings) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { showSettings = false }, sheetState = sheet) {
            DiscoverSettings(
                appCtx,
                onHide = { hideLibrary = it },
                onPoster = { posterSize = it },
                onClearCache = { repo.clearCache(); data.clear(); reload++ },
                onLists = { listsVersion++ },
            )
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

/** An image request with a fixed, small decode size and no fade: cheap to start, cheap to draw while scrolling. */
@Composable
private fun rememberImage(url: String?, w: Int = 360, h: Int = 540): ImageRequest? {
    val ctx = LocalContext.current
    return remember(url, w, h) {
        url?.let { ImageRequest.Builder(ctx).data(it).size(w, h).memoryCacheKey("$it@$w").crossfade(false).build() }
    }
}

@Composable
private fun Hero(items: List<Title>, library: Library, adding: String?, onAction: (Title) -> Unit, onOpen: (Title) -> Unit) {
    val pager = rememberPagerState { items.size }
    Column {
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = 16.dp),
            pageSpacing = 12.dp,
            key = { items[it].imdb },
            modifier = Modifier.padding(top = 8.dp),
        ) { page ->
            val t = items[page]
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(jxShape(20))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(onClickLabel = tr("Details")) { onOpen(t) },
            ) {
                // one backdrop only (the 480 px one is enough for a phone card): half the work of two stacked images
                AsyncImage(model = rememberImage(t.backgroundSmall ?: t.background, 640, 360), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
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
                    AddButton(library[t.imdb], adding == t.imdb) { onAction(t) }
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

/** The top section: movies that came out most recently, newest first, each with its release date. */
@Composable
private fun LatestRow(items: List<Title>, library: Library, posterW: androidx.compose.ui.unit.Dp, onOpen: (Title) -> Unit) {
    Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Text(
            tr("Latest releases"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp).semantics { heading() },
        )
        Text(
            tr("Newest digital releases"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.imdb }, contentType = { "latest" }) { t ->
                Column(Modifier.width(posterW)) {
                    PosterCard(t, library[t.imdb], Modifier.fillMaxWidth()) { onOpen(t) }
                    if (t.released.isNotEmpty()) Text(
                        t.released, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroSkeleton() {
    Box(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp).fillMaxWidth().aspectRatio(16f / 9f)
            .clip(jxShape(20)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

/** Placeholder row while a list loads: same size as the real one, so nothing jumps when it arrives. */
@Composable
private fun ShelfSkeleton(title: String, posterW: androidx.compose.ui.unit.Dp) {
    Column(Modifier.padding(top = 20.dp)) {
        Text(
            title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(4) {
                Column(Modifier.width(posterW)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(jxShape(12)).background(MaterialTheme.colorScheme.surfaceContainerHigh))
                    Box(Modifier.padding(top = 8.dp).fillMaxWidth(0.7f).height(10.dp).clip(jxShape(5)).background(MaterialTheme.colorScheme.surfaceContainerHigh))
                }
            }
        }
    }
}

/** Round icon button: add (auto-download), adding, or the library state (tap opens the title's page). */
@Composable
private fun AddButton(state: LibState?, busy: Boolean, onClick: () -> Unit) {
    when {
        busy -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp, color = Color.White)
        }
        state == LibState.AVAILABLE -> FilledIconButton(
            onClick = onClick, modifier = Modifier.size(48.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(AppTheme.success()), contentColor = Color.White),
        ) { Icon(Icons.Filled.CheckCircle, contentDescription = tr("In your library")) }
        state == LibState.WANTED -> FilledIconButton(
            onClick = onClick, modifier = Modifier.size(48.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
        ) { Icon(Icons.Filled.Check, contentDescription = tr("Added, downloading")) }
        else -> FilledIconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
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
private fun ShelfRow(
    title: String, items: List<Title>, library: Library, posterW: androidx.compose.ui.unit.Dp,
    onViewAll: (() -> Unit)? = null, onOpen: (Title) -> Unit,
) {
    Column(Modifier.padding(top = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
            if (onViewAll != null) TextButton(onClick = onViewAll) { Text(tr("View all")) }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.imdb }, contentType = { "poster" }) { t -> PosterCard(t, library[t.imdb], Modifier.width(posterW)) { onOpen(t) } }
        }
    }
}

@Composable
private fun PosterCard(t: Title, state: LibState?, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clip(jxShape(12)).semantics { contentDescription = t.name }.clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(jxShape(12)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            AsyncImage(model = rememberImage(t.poster), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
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
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp, bottom = 2.dp),
        )
    }
}

@Composable
private fun DetailSheet(
    t: Title, state: LibState?, canOpen: Boolean, busy: Boolean, repo: DiscoverRepository,
    opts: AddOptions, onOpts: (AddOptions) -> Unit, onOpenTitle: (Title) -> Unit, onPerson: (TraktDiscover.Person) -> Unit, saved: Boolean, onSave: () -> Unit, onAction: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    var meta by remember(t.imdb) { mutableStateOf<TitleMeta?>(null) }
    LaunchedEffect(t.imdb) { meta = withContext(Dispatchers.IO) { repo.meta(t) } }
    val onTrakt = remember { TraktDiscover.available(ctx) }
    var credits by remember(t.imdb) { mutableStateOf<TraktDiscover.Credits?>(null) }
    var related by remember(t.imdb) { mutableStateOf<List<Title>>(emptyList()) }
    LaunchedEffect(t.imdb) {
        if (onTrakt) {
            credits = withContext(Dispatchers.IO) { TraktDiscover.people(ctx, t) }
            related = withContext(Dispatchers.IO) { TraktDiscover.related(ctx, t) }
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            AsyncImage(model = rememberImage(t.background ?: t.poster, 960, 540), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to MaterialTheme.colorScheme.surfaceContainerLow)))
        }
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.Bottom) {
            AsyncImage(
                model = rememberImage(t.poster), contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.width(92.dp).aspectRatio(2f / 3f).clip(jxShape(12)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(t.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                MetaLine(t, MaterialTheme.colorScheme.onSurfaceVariant)
                meta?.runtime?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        meta?.trailer?.let { yt ->
            OutlinedButton(
                onClick = {
                    try {
                        ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=$yt")))
                    } catch (_: Throwable) {}
                },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).heightIn(min = 48.dp),
            ) { Text(tr("Watch trailer")) }
        }
        if (t.genres.isNotEmpty()) {
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(t.genres) { g ->
                    Text(
                        tr(g), style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.clip(jxShape(8)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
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
        credits?.let { c ->
            if (c.directors.isNotEmpty()) {
                Text(tr("Directed by"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 12.dp))
                PeopleRow(c.directors, onPerson)
            }
            if (c.cast.isNotEmpty()) {
                Text(tr("Cast"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 8.dp))
                PeopleRow(c.cast, onPerson)
            }
        }
        if (related.isNotEmpty()) {
            Text(tr("Similar titles"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(related, key = { it.imdb }) { r -> PosterCard(r, null, Modifier.width(96.dp)) { onOpenTitle(r) } }
            }
        }
        Spacer(Modifier.height(20.dp))
        if (state == null) AddOptionsPanel(t.type, repo, opts, onOpts)
        if (state != null) {
            // already added: its state, and a button to its full page (seasons, episodes, files)
            Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (state == LibState.AVAILABLE) Icons.Filled.CheckCircle else Icons.Filled.Check, contentDescription = null,
                    tint = if (state == LibState.AVAILABLE) Color(AppTheme.success()) else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (state == LibState.AVAILABLE) tr("In your library") else tr("Added, downloading"),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Button(
            onClick = onAction, enabled = !busy && (state == null || canOpen),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(min = 52.dp),
            shape = jxShape(16),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Icon(if (state == null) Icons.Filled.Add else Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (state == null) tr("Add") else tr("Details"), fontWeight = FontWeight.SemiBold)
        }
        if (state == null) {
            TextButton(onClick = onSave, modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp)) {
                Text(if (saved) tr("Remove from watch later") else tr("Save for later"))
            }
            Text(
                if (t.type == "movie") tr("Radarr adds it and downloads the best release automatically.")
                else tr("Sonarr adds it and downloads the episodes you pick."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}


/** Which of the user's Trakt lists show as rows in Discover. */
@Composable
private fun TraktListsSetting(ctx: android.content.Context, onChange: () -> Unit) {
    var lists by remember { mutableStateOf<List<DiscoverStore.ListRef>?>(null) }
    var on by remember { mutableStateOf(DiscoverStore.traktLists(ctx).map { it.key }.toSet()) }
    LaunchedEffect(Unit) { lists = withContext(Dispatchers.IO) { TraktDiscover.availableLists(ctx) } }
    Text(tr("Trakt lists as rows"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf<String?>(null) }
    OutlinedButton(
        onClick = {
            scope.launch {
                note = withContext(Dispatchers.IO) {
                    try { if (com.medram.aurelserver.services.TraktLists.createDownloadList(ctx) == "ALREADY") "The Download list already exists." else "The Download list was created on Trakt and added here." }
                    catch (t: Throwable) { t.message ?: "Could not create the list." }
                }
                lists = withContext(Dispatchers.IO) { TraktDiscover.availableLists(ctx) }
            }
        },
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(tr("Create the Download list")) }
    note?.let { Text(tr(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    val all = lists
    if (all == null) Text(tr("Loading..."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    else if (all.isEmpty()) Text(tr("No Trakt lists found."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    else all.forEach { l ->
        SwitchRow(l.name, l.key in on) {
            on = DiscoverStore.toggleTraktList(ctx, l).map { it.key }.toSet()
            onChange()
        }
    }
}

/** A message at the top of Discover; the close button hides it for good. */
@Composable
private fun InfoBanner(title: String, body: String, action: String?, onAction: () -> Unit, onClose: () -> Unit) {
    Surface(
        shape = jxShape(16), color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(body, style = MaterialTheme.typography.bodySmall)
                if (action != null) TextButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) { Text(action) }
            }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = tr("Close")) }
        }
    }
}

private const val TRAKT_PROMO_FOR_ALL = false

@Composable
private fun PeopleRow(people: List<TraktDiscover.Person>, onPerson: (TraktDiscover.Person) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(people, key = { it.slug }) { p ->
            Column(
                Modifier.clip(jxShape(12)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(onClickLabel = p.name) { onPerson(p) }.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(p.name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                if (p.role.isNotEmpty()) Text(p.role, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

/** Everything else the person acted in or directed, from Trakt. */
@Composable
private fun PersonWorks(p: TraktDiscover.Person, library: Library, posterW: androidx.compose.ui.unit.Dp, onOpen: (Title) -> Unit) {
    val ctx = LocalContext.current
    var works by remember(p.slug) { mutableStateOf<List<Title>?>(null) }
    LaunchedEffect(p.slug) { works = withContext(Dispatchers.IO) { TraktDiscover.personWorks(ctx, p.slug) } }
    Column(Modifier.fillMaxSize()) {
        Text(p.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        val list = works
        if (list == null) Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else if (list.isEmpty()) Text(tr("Nothing found."), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
        else LazyVerticalGrid(
            columns = GridCells.Adaptive(posterW - 4.dp), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp + com.medram.aurelserver.ui.shell.NavReserve.dp()),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.weight(1f),
        ) {
            items(list, key = { it.type + it.imdb }) { t -> PosterCard(t, library[t.imdb], Modifier.fillMaxWidth()) { onOpen(t) } }
        }
    }
}

/** Sort and filter for every list. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FilterSheet(f: Filters, genres: List<String>, onChange: (Filters) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
        Text(tr("Filter and sort"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        @Composable fun group(title: String, content: @Composable () -> Unit) {
            Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        }
        group(tr("Sort by")) {
            listOf(Sort.DEFAULT to tr("Default"), Sort.RATING to tr("Rating"), Sort.YEAR to tr("Newest")).forEach { (v, l) ->
                FilterChip(selected = f.sort == v, onClick = { onChange(f.copy(sort = v)) }, label = { Text(l) })
            }
        }
        group(tr("Rating")) {
            listOf(0.0 to tr("Any"), 6.0 to "6+", 7.0 to "7+", 8.0 to "8+").forEach { (v, l) ->
                FilterChip(selected = f.minRating == v, onClick = { onChange(f.copy(minRating = v)) }, label = { Text(l) })
            }
        }
        group(tr("Year")) {
            listOf(0 to tr("Any"), 2020 to "2020s", 2010 to "2010s", 2000 to "2000s", 1990 to "1990s").forEach { (v, l) ->
                FilterChip(selected = f.decade == v, onClick = { onChange(f.copy(decade = v)) }, label = { Text(l) })
            }
        }
        if (genres.isNotEmpty()) group(tr("Genre")) {
            FilterChip(selected = f.genre.isEmpty(), onClick = { onChange(f.copy(genre = "")) }, label = { Text(tr("Any")) })
            genres.forEach { g -> FilterChip(selected = f.genre == g, onClick = { onChange(f.copy(genre = g)) }, label = { Text(tr(g)) }) }
        }
        if (f.active) TextButton(onClick = { onChange(Filters()) }, modifier = Modifier.padding(top = 12.dp)) { Text(tr("Reset")) }
    }
}

/** A whole list as a grid; the next page loads when the end comes near. */
@Composable
private fun ViewAll(sh: Shelf, repo: DiscoverRepository, library: Library, posterW: androidx.compose.ui.unit.Dp, filters: Filters, hideLibrary: Boolean, onOpen: (Title) -> Unit) {
    val all = remember(sh.key) { mutableStateListOf<Title>() }
    var loading by remember(sh.key) { mutableStateOf(false) }
    var end by remember(sh.key) { mutableStateOf(false) }
    // The server's offset: pages can hold entries that are dropped (no IMDb id) or already shown.
    var offset by remember(sh.key) { mutableStateOf(0) }
    val grid = rememberLazyGridState()
    suspend fun more() {
        if (loading || end) return
        loading = true
        try {
            // A page made only of repeats moves on to the next one (a few at most) instead of ending the list.
            repeat(3) {
                val page = withContext(Dispatchers.IO) { repo.catalogPage(sh.type, sh.catalog, sh.extra, offset) }
                    ?: return // network failure: not the end, the next scroll tries again
                if (page.rawCount == 0) { end = true; return }
                offset += page.rawCount
                val fresh = page.titles.filter { p -> all.none { it.imdb == p.imdb } }
                if (fresh.isNotEmpty()) { all.addAll(fresh); return }
            }
        } finally {
            loading = false
        }
    }
    LaunchedEffect(sh.key) { more() }
    LaunchedEffect(sh.key) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.distinctUntilChanged().collect { last ->
            if (last >= all.size - 8 && all.isNotEmpty()) more()
        }
    }
    val shown = filters.apply(all.filter { !hideLibrary || library[it.imdb] == null })
    Column(Modifier.fillMaxSize()) {
        Text(sh.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        LazyVerticalGrid(
            state = grid, columns = GridCells.Adaptive(posterW - 4.dp),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp + com.medram.aurelserver.ui.shell.NavReserve.dp()),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.weight(1f),
        ) {
            items(shown, key = { it.type + it.imdb }) { t -> PosterCard(t, library[t.imdb], Modifier.fillMaxWidth()) { onOpen(t) } }
            if (loading) item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
            }
        }
    }
}

/** Quality profile, folder, availability and "search now" for the title about to be added. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AddOptionsPanel(type: String, repo: DiscoverRepository, opts: AddOptions, onOpts: (AddOptions) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var choices by remember(type) { mutableStateOf<AddChoices?>(null) }
    LaunchedEffect(open, type) {
        if (open && choices == null) choices = withContext(Dispatchers.IO) { try { repo.choices(type) } catch (_: Throwable) { null } }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = !open }.padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr("Advanced options"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Text(if (open) "−" else "+", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (!open) return
    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
        val c = choices
        if (c == null) {
            Text(tr("Loading..."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            if (c.profiles.isNotEmpty()) {
                Text(tr("Quality profile"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val current = if (opts.profileId > 0) opts.profileId else c.defaultProfile
                    c.profiles.forEach { (id, name) ->
                        FilterChip(selected = id == current, onClick = { onOpts(opts.copy(profileId = id)) }, label = { Text(name) })
                    }
                }
            }
            if (c.roots.size > 1) {
                Text(tr("Save to folder"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val current = opts.root ?: c.roots.first()
                    c.roots.forEach { path ->
                        FilterChip(selected = path == current, onClick = { onOpts(opts.copy(root = path)) }, label = { Text(path) })
                    }
                }
            }
        }
        if (type == "movie") {
            Text(tr("Minimum availability"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("announced" to tr("Announced"), "inCinemas" to tr("In cinemas"), "released" to tr("Released")).forEach { (v, label) ->
                    FilterChip(selected = opts.minAvailability == v, onClick = { onOpts(opts.copy(minAvailability = v)) }, label = { Text(label) })
                }
            }
        }
        SwitchRow(tr("Search for it right after adding"), opts.searchNow) { onOpts(opts.copy(searchNow = it)) }
    }
}

/** Which episodes of a series to download. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun EpisodePicker(t: Title, lookup: JSONObject, onAdd: (Monitor, List<Int>) -> Unit) {
    val seasons = remember(lookup) {
        val a = lookup.optJSONArray("seasons")
        (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it)?.optInt("seasonNumber", -1) }.filter { it >= 0 }.sorted()
    }
    var choice by remember { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf(seasons.filter { it > 0 }.maxOrNull()?.let { setOf(it) } ?: emptySet()) }
    val options = listOf(
        Triple(Monitor.ALL, tr("Whole series"), tr("Every season, past and future.")),
        Triple(Monitor.LATEST, tr("Latest season"), tr("Only the most recent season.")),
        Triple(Monitor.FUTURE, tr("Future episodes"), tr("Nothing now; new episodes as they air.")),
        Triple(Monitor.MISSING, tr("Missing episodes"), tr("Episodes you do not have yet.")),
        Triple(Monitor.FIRST, tr("First season"), tr("Start from the beginning.")),
        Triple(Monitor.PICKED, tr("Choose seasons"), tr("Pick the seasons to download.")),
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
        Text(tr("Which episodes?"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(t.name, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp, bottom = 12.dp))
        options.forEachIndexed { i, (_, label, help) ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(jxShape(14))
                    .background(if (choice == i) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                    .selectable(selected = choice == i, role = Role.RadioButton, onClick = { choice = i })
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = choice == i, onClick = null)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(label, fontWeight = FontWeight.SemiBold)
                    Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (options[choice].first == Monitor.PICKED) {
            androidx.compose.foundation.layout.FlowRow(
                Modifier.padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                seasons.forEach { n ->
                    FilterChip(
                        selected = n in picked,
                        onClick = { picked = if (n in picked) picked - n else picked + n },
                        label = { Text(if (n == 0) tr("Specials") else tr("Season") + " " + n) },
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { onAdd(options[choice].first, picked.sorted()) },
            enabled = options[choice].first != Monitor.PICKED || picked.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            shape = jxShape(16),
        ) {
            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("Add series"), fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Discover's options: what happens when a series is added, what is shown, and the size of the posters. */
@Composable
private fun DiscoverSettings(
    ctx: android.content.Context,
    onHide: (Boolean) -> Unit,
    onPoster: (String) -> Unit,
    onClearCache: () -> Unit,
    onLists: () -> Unit,
) {
    var ask by remember { mutableStateOf(DiscoverPrefs.askEpisodes(ctx)) }
    var default by remember { mutableIntStateOf(DiscoverPrefs.defaultMonitor(ctx)) }
    var hide by remember { mutableStateOf(DiscoverPrefs.hideLibrary(ctx)) }
    var size by remember { mutableStateOf(DiscoverPrefs.posterSize(ctx)) }
    val choices = listOf(tr("Whole series"), tr("Latest season"), tr("Future episodes"), tr("Missing episodes"), tr("First season"))
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
        Text(tr("Discover settings"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        SwitchRow(tr("Ask which episodes when adding a series"), ask) { ask = it; DiscoverPrefs.setAskEpisodes(ctx, it) }
        if (!ask) {
            Text(tr("Default choice"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
            choices.forEachIndexed { i, label ->
                Row(
                    Modifier.fillMaxWidth().selectable(selected = default == i, role = Role.RadioButton, onClick = { default = i; DiscoverPrefs.setDefaultMonitor(ctx, i) })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = default == i, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(label)
                }
            }
        }
        SwitchRow(tr("Hide titles already in my library"), hide) { hide = it; DiscoverPrefs.setHideLibrary(ctx, it); onHide(it) }
        Text(tr("Poster size"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("s" to tr("Small"), "m" to tr("Medium"), "l" to tr("Large")).forEachIndexed { i, (v, label) ->
                SegmentedButton(
                    selected = size == v,
                    onClick = { size = v; DiscoverPrefs.setPosterSize(ctx, v); onPoster(v) },
                    shape = SegmentedButtonDefaults.itemShape(i, 3),
                ) { Text(label) }
            }
        }
        if (com.medram.aurelserver.services.TraktApi.isConnected(ctx)) TraktListsSetting(ctx, onLists)
        FilledTonalButton(onClick = onClearCache, modifier = Modifier.padding(top = 16.dp)) { Text(tr("Clear cache")) }
    }
}

@Composable
private fun SwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = onChange).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked = on, onCheckedChange = null)
    }
}
