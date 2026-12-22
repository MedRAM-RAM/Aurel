package com.medram.aurelserver.discover

import androidx.compose.runtime.produceState
import com.medram.aurelserver.gateway.PlayerApp
import com.medram.aurelserver.services.JellyfinLibraryClient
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.semantics.stateDescription
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.figure
import com.medram.aurelserver.ui.design.SheetTitle
import com.medram.aurelserver.ui.design.SegmentedTabs
import com.medram.aurelserver.ui.design.SectionLabel
import com.medram.aurelserver.ui.design.SearchField
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.FoldArrow
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.FilterChip
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.settings.SwitchLine
import com.medram.aurelserver.settings.PickLine
import com.medram.aurelserver.settings.OpenLine
import com.medram.aurelserver.settings.Group
import com.medram.aurelserver.I18n
import com.medram.aurelserver.ui.design.EmptyCard
import com.medram.aurelserver.ui.design.FilterBar
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.dot
import com.termux.R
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
        setContent { JxTheme { DiscoverScreen(repo, tick, reloadRequest, settingsRequest, searchRequest, openTrakt, openPage) } }
    }

    /** Called when the tab is shown again: re-reads the library state. */
    fun refresh() { tick++ }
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
    var looking by remember { mutableStateOf(false) }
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
        looking = true
        val types = when (filter) { 1 -> listOf("movie"); 2 -> listOf("series"); else -> listOf("movie", "series") }
        val found = ArrayList<Title>()
        types.map { t -> launch { val r = withContext(Dispatchers.IO) { repo.search(t, submitted) }; found += r } }.forEach { it.join() }
        results = found.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 }
        looking = false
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
        if (err == null) {
            snackbar.showSnackbar(tr("Added. It will download automatically."))
            return
        }
        val off = isOff(err) && !com.medram.aurelserver.ui.setup.SetupTasks.autoRunning
        val tapped = snackbar.showSnackbar(tr(friendly(err, t.type)), if (off) tr("Turn on") else null, duration = SnackbarDuration.Long)
        if (tapped == SnackbarResult.ActionPerformed) {
            com.medram.aurelserver.services.MediaServiceManager.getInstance(appCtx).startService(if (t.type == "movie") "radarr" else "sonarr")
        }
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
            if (searchOpen) SearchField(
                query, { query = it; if (it.isEmpty()) submitted = "" }, tr("Search movies and series"),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).onFocusChanged { searchFocused = it.hasFocus },
                onSubmit = { search(query); focus.clearFocus() }, autoFocus = true,
            )
            // the last five searches, only while the field is focused; typing narrows them
            val suggestions = history.filter { query.isBlank() || (it.startsWith(query.trim(), true) && !it.equals(query.trim(), true)) }.take(5)
            if (searchOpen && searchFocused && suggestions.isNotEmpty()) {
                JxCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), padding = 8.dp) {
                    suggestions.forEach { q ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { query = q; search(q); focus.clearFocus() }.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) { Text(q, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    PillButton(tr("Clear history"), { DiscoverStore.clearHistory(appCtx); history = emptyList() }, style = PillStyle.TEXT, compact = true)
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterBar(listOf(tr("All"), tr("Movies"), tr("Series")), filter, { filter = it }, Modifier.weight(1f))
                RoundIconButton(R.drawable.ic_tune, tr("Filter and sort"), { showFilters = true }, selected = filters.active)
            }
            Spacer(Modifier.height(8.dp))
            }

            val searching = results != null
            if (searching) {
                val list = remember(results, library, hideLibrary, filters) { filters.apply(results.orEmpty().filter { !hideLibrary || library[it.imdb] == null }) }
                if (list.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = if (looking) Alignment.Center else Alignment.TopCenter) {
                        if (looking) CircularProgressIndicator()
                        else EmptyCard(tr("Nothing found"), tr("Check the spelling, or search for the title in English."), R.drawable.ic_search)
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
                    EmptyCard(tr("The lists did not load"), tr("Check the internet connection, then try again."), R.drawable.ic_discover, tr("Try again"),
                        { shelfList.forEach { data.remove(it.key) }; reload++ })
                } else {
                    val first = data[shelfList[0].key]
                    val second = data[shelfList.getOrNull(1)?.key ?: ""]
                    val hero = remember(first, second) {
                        listOfNotNull(first, second).flatMap { it.take(4) }.filter { it.background != null }.distinctBy { it.imdb }.take(5)
                    }
                    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp + com.medram.aurelserver.ui.shell.NavReserve.dp()), modifier = Modifier.fillMaxSize()) {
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
                        // After the lists, and only without Trakt: it must not push the titles down on a first visit.
                        if ("trakt-promo" !in dismissed && !com.medram.aurelserver.services.TraktApi.isConnected(appCtx)) item(key = "msg-trakt", contentType = "msg") {
                            InfoBanner(
                                tr("More rows with Trakt"),
                                tr("Sign in to Trakt for suggestions made for you, the cast and similar titles. A Trakt list called Download adds what you put in it to your server by itself."),
                                tr("Open Trakt settings"), openTrakt, { DiscoverPrefs.dismiss(appCtx, "trakt-promo"); dismissed = DiscoverPrefs.dismissed(appCtx) },
                            )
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

/** The add failed because Radarr / Sonarr does not run. */
private fun isOff(err: String): Boolean = err.lowercase().let { "connect" in it || "refused" in it || "not running" in it || "offline" in it || " is off" in it }

private fun friendly(err: String, type: String): String {
    val e = err.lowercase()
    return when {
        "already" in e || "exists" in e -> "It is already in your library."
        // A new user opens Discover while the services are still being installed.
        com.medram.aurelserver.ui.setup.SetupTasks.autoRunning -> "The setup is still running. You can add titles when the bar at the top says it is ready."
        isOff(err) -> if (type == "movie") "The movies service is off, so nothing was added." else "The series service is off, so nothing was added."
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
    Column {
        SectionLabel(tr("Latest releases"), Modifier.padding(horizontal = 16.dp).semantics { heading() })
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.imdb }, contentType = { "latest" }) { t ->
                Column(Modifier.width(posterW)) {
                    PosterCard(t, library[t.imdb], Modifier.fillMaxWidth()) { onOpen(t) }
                    if (t.released.isNotEmpty()) Text(F.shortDay(t.released), color = Jx.muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 2.dp))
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
    Column {
        SectionLabel(title, Modifier.padding(horizontal = 16.dp))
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

/** Round button on a picture: add (it is downloaded by itself), adding, or the library state (a tap opens the title's page). */
@Composable
private fun AddButton(state: LibState?, busy: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(if (state == null) Jx.fill else Jx.card).clickable(enabled = !busy, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp, color = if (state == null) Jx.onFill else Jx.text)
        else if (state == null) Glyph(R.drawable.ic_add, Jx.onFill, 24.dp, tr("Add to library"))
        else StateGlyph(state, 24.dp)
    }
}

/** What the library has of a title: there, or on its way. */
@Composable
private fun StateGlyph(state: LibState, size: androidx.compose.ui.unit.Dp) =
    if (state == LibState.AVAILABLE) Glyph(R.drawable.ic_check, Jx.ok, size, tr("In your library"))
    else Glyph(R.drawable.ic_downloads, Jx.accent, size, tr("Added, downloading"))

@Composable
private fun MetaLine(t: Title, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(dot(t.year, if (t.type == "movie") tr("Movie") else tr("TV series")), color = color, fontSize = 13.sp)
        if (t.rating.isNotEmpty()) {
            Text("  ·  ", color = color, fontSize = 13.sp)
            Icon(Icons.Filled.Star, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
            Text(" " + t.rating, color = color, fontSize = 13.sp)
        }
    }
}

@Composable
private fun ShelfRow(
    title: String, items: List<Title>, library: Library, posterW: androidx.compose.ui.unit.Dp,
    onViewAll: (() -> Unit)? = null, onOpen: (Title) -> Unit,
) {
    Column {
        SectionLabel(title, Modifier.padding(horizontal = 16.dp).semantics { heading() }, if (onViewAll == null) null else tr("View all"), onViewAll)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.imdb }, contentType = { "poster" }) { t -> PosterCard(t, library[t.imdb], Modifier.width(posterW)) { onOpen(t) } }
        }
    }
}

@Composable
private fun PosterCard(t: Title, state: LibState?, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clip(jxShape(12)).semantics { contentDescription = t.name }.clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(jxShape(12)).background(Jx.inner)) {
            AsyncImage(model = rememberImage(t.poster), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (state != null) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(28.dp).clip(CircleShape).background(Jx.card), contentAlignment = Alignment.Center) {
                StateGlyph(state, 18.dp)
            }
        }
        Text(t.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp, bottom = 2.dp))
    }
}

@Composable
internal fun DetailSheet(
    t: Title, state: LibState?, canOpen: Boolean, busy: Boolean, repo: DiscoverRepository,
    opts: AddOptions, onOpts: (AddOptions) -> Unit, onOpenTitle: (Title) -> Unit, onPerson: (TraktDiscover.Person) -> Unit, saved: Boolean, onSave: () -> Unit, onAction: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    var meta by remember(t.imdb) { mutableStateOf<TitleMeta?>(null) }
    LaunchedEffect(t.imdb) { meta = withContext(Dispatchers.IO) { repo.meta(t) } }
    val scope = rememberCoroutineScope()
    val item by produceState<String?>(null, t.imdb, state) {
        if (state == LibState.AVAILABLE && PlayerApp.canOpen(ctx)) value = withContext(Dispatchers.IO) { runCatching { JellyfinLibraryClient.byImdb(ctx)[t.imdb] }.getOrNull() }
    }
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
                modifier = Modifier.width(92.dp).aspectRatio(2f / 3f).clip(jxShape(12)).background(Jx.inner),
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(t.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                MetaLine(t, Jx.text2)
                meta?.runtime?.takeIf { it.isNotEmpty() }?.let { Text(figure(tr(it)), color = Jx.text2, fontSize = 13.sp) }
                if (state != null) Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    StateGlyph(state, 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(tr(if (state == LibState.AVAILABLE) "In your library" else "Added, downloading"), color = Jx.text2, fontSize = 13.sp)
                }
            }
        }
        // The button comes first: what follows is long, and a new user looked for it at the end of it.
        PillButton(
            tr(if (state == null) "Add" else "Open its page"), onAction, Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp).fillMaxWidth(),
            style = PillStyle.PRIMARY, icon = if (state == null) R.drawable.ic_add else 0, enabled = state == null || canOpen, busy = busy,
        )
        if (state == null) Text(
            tr(if (t.type == "movie") "It is downloaded by itself in the quality you chose, then it is in your library."
                else "The episodes you pick are downloaded by themselves, then they are in your library."),
            color = Jx.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        androidx.compose.foundation.layout.FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state == null) PillButton(tr(if (saved) "Remove from watch later" else "Save for later"), onSave, compact = true)
            item?.let { id -> PillButton(tr("Open in Aurel Player"), { scope.launch(Dispatchers.IO) { PlayerApp.open(ctx, id) } }, icon = R.drawable.ic_play, compact = true) }
            meta?.trailer?.let { yt ->
                PillButton(tr("Watch trailer"), {
                    try {
                        ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=$yt")))
                    } catch (_: Throwable) {}
                }, icon = R.drawable.ic_play, compact = true)
            }
        }
        if (state == null) AddOptionsPanel(t.type, repo, opts, onOpts)
        if (t.description.isNotEmpty()) Text(
            t.description, color = Jx.text2, fontSize = 14.sp, maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        if (t.genres.isNotEmpty()) Text(dot(*t.genres.map { tr(it) }.toTypedArray()), color = Jx.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp))
        credits?.let { c ->
            if (c.directors.isNotEmpty()) {
                SectionLabel(tr("Directed by"), Modifier.padding(horizontal = 16.dp))
                PeopleRow(c.directors, onPerson)
            }
            if (c.cast.isNotEmpty()) {
                SectionLabel(tr("Cast"), Modifier.padding(horizontal = 16.dp))
                PeopleRow(c.cast, onPerson)
            }
        }
        if (related.isNotEmpty()) {
            SectionLabel(tr("Similar titles"), Modifier.padding(horizontal = 16.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(related, key = { it.imdb }) { r -> PosterCard(r, null, Modifier.width(96.dp)) { onOpenTitle(r) } }
            }
        }
    }
}


/** Which of the user's Trakt lists show as rows in Discover. */
@Composable
private fun TraktListsSetting(ctx: android.content.Context, onChange: () -> Unit) {
    var lists by remember { mutableStateOf<List<DiscoverStore.ListRef>?>(null) }
    var on by remember { mutableStateOf(DiscoverStore.traktLists(ctx).map { it.key }.toSet()) }
    LaunchedEffect(Unit) { lists = withContext(Dispatchers.IO) { TraktDiscover.availableLists(ctx) } }
    SectionLabel(tr("Trakt lists as rows"))
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf<String?>(null) }
    val all = lists
    if (all == null) Text(tr("Loading…"), color = Jx.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
    else Group {
        for (l in all) SwitchLine(l.name, null, l.key in on) {
            on = DiscoverStore.toggleTraktList(ctx, l).map { it.key }.toSet()
            onChange()
        }
        OpenLine("Create the Download list", note ?: "What you put in it on Trakt is added to your server by itself.") {
            scope.launch {
                note = withContext(Dispatchers.IO) {
                    try { if (com.medram.aurelserver.services.TraktLists.createDownloadList(ctx) == "ALREADY") "The Download list already exists." else "The Download list was created on Trakt and added here." }
                    catch (t: Throwable) { t.message ?: "Could not create the list." }
                }
                lists = withContext(Dispatchers.IO) { TraktDiscover.availableLists(ctx) }
            }
        }
    }
}

/** A message in Discover; the close button hides it for good. */
@Composable
private fun InfoBanner(title: String, body: String, action: String, onAction: () -> Unit, onClose: () -> Unit) {
    JxCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            RoundIconButton(R.drawable.ic_close, tr("Close"), onClose, tint = Jx.muted)
        }
        Text(body, color = Jx.text2, fontSize = 14.sp)
        PillButton(action, onAction, Modifier.padding(top = 12.dp), compact = true)
    }
}

@Composable
private fun PeopleRow(people: List<TraktDiscover.Person>, onPerson: (TraktDiscover.Person) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(people, key = { it.slug }) { p ->
            Column(
                Modifier.clip(jxShape(16)).background(Jx.inner)
                    .clickable(onClickLabel = p.name) { onPerson(p) }.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(p.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                if (p.role.isNotEmpty()) Text(p.role, color = Jx.muted, fontSize = 13.sp, maxLines = 1)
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
        Box(Modifier.padding(horizontal = 16.dp)) { SheetTitle(p.name) }
        val list = works
        if (list == null) Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else if (list.isEmpty()) Text(tr("Nothing found"), color = Jx.muted, modifier = Modifier.padding(20.dp))
        else LazyVerticalGrid(
            columns = GridCells.Adaptive(posterW - 4.dp), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp + com.medram.aurelserver.ui.shell.NavReserve.dp()),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.weight(1f),
        ) {
            items(list, key = { it.type + it.imdb }) { t -> PosterCard(t, library[t.imdb], Modifier.fillMaxWidth()) { onOpen(t) } }
        }
    }
}

/** Sort and filter for every list. */
@Composable
internal fun FilterSheet(f: Filters, genres: List<String>, onChange: (Filters) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        SheetTitle(tr("Filter and sort"))
        Choices("Sort by", listOf(Sort.DEFAULT to tr("As in the list"), Sort.RATING to tr("Rating"), Sort.YEAR to tr("Newest")), f.sort) { onChange(f.copy(sort = it)) }
        Choices("Rating", listOf(0.0 to tr("Any"), 6.0 to ltr("6+"), 7.0 to ltr("7+"), 8.0 to ltr("8+")), f.minRating) { onChange(f.copy(minRating = it)) }
        Choices("Year", listOf(0 to tr("Any"), 2020 to ltr("2020+"), 2010 to ltr("2010–2019"), 2000 to ltr("2000–2009"), 1990 to ltr("1990–1999")), f.decade) { onChange(f.copy(decade = it)) }
        if (genres.isNotEmpty()) Choices("Genre", listOf("" to tr("Any")) + genres.map { it to tr(it) }, f.genre) { onChange(f.copy(genre = it)) }
        if (f.active) PillButton(tr("Reset"), { onChange(Filters()) }, Modifier.padding(top = 16.dp))
    }
}

/** One of several short values, as chips under a heading. */
@Composable
private fun <T> Choices(title: String, values: List<Pair<T, String>>, current: T, onPick: (T) -> Unit) {
    SectionLabel(tr(title))
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((v, label) in values) FilterChip(label, v == current) { onPick(v) }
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
        Box(Modifier.padding(horizontal = 16.dp)) { SheetTitle(sh.title) }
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
    val state = tr(if (open) "Expanded" else "Collapsed")
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.semantics { stateDescription = state }.heightIn(min = 48.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr("Quality and folder"), fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        FoldArrow(open)
    }
    if (!open) return
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
        val c = choices
        if (c == null) Text(tr("Loading…"), color = Jx.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
        else {
            if (c.profiles.isNotEmpty()) Choices("Quality", c.profiles, if (opts.profileId > 0) opts.profileId else c.defaultProfile) { onOpts(opts.copy(profileId = it)) }
            if (c.roots.size > 1) Choices("Save to folder", c.roots.map { it to ltr(it.removePrefix("/storage/emulated/0/")) }, opts.root ?: c.roots.first()) { onOpts(opts.copy(root = it)) }
        }
        if (type == "movie") Choices("Start looking for it", listOf("announced" to tr("Now"), "inCinemas" to tr("From its day in cinemas"), "released" to tr("When it is out for home")),
            opts.minAvailability) { onOpts(opts.copy(minAvailability = it)) }
        Spacer(Modifier.height(8.dp))
        SwitchLine("Search for it right after adding", null, opts.searchNow) { onOpts(opts.copy(searchNow = it)) }
    }
}

/** Which episodes of a series to download. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun EpisodePicker(t: Title, lookup: JSONObject, onAdd: (Monitor, List<Int>) -> Unit) {
    val seasons = remember(lookup) {
        val a = lookup.optJSONArray("seasons")
        (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it)?.optInt("seasonNumber", -1) }.filter { it >= 0 }.sorted()
    }
    var choice by remember { mutableStateOf(Monitor.ALL) }
    var picked by remember { mutableStateOf(seasons.filter { it > 0 }.maxOrNull()?.let { setOf(it) } ?: emptySet()) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        SheetTitle(tr("Which episodes?"), t.name)
        Group {
            PickLine("Whole series", "Every season, past and future.", choice == Monitor.ALL) { choice = Monitor.ALL }
            PickLine("Latest season", "Only the most recent season.", choice == Monitor.LATEST) { choice = Monitor.LATEST }
            PickLine("Future episodes", "Nothing now; new episodes as they air.", choice == Monitor.FUTURE) { choice = Monitor.FUTURE }
            PickLine("Missing episodes", "Episodes you do not have yet.", choice == Monitor.MISSING) { choice = Monitor.MISSING }
            PickLine("First season", "Start from the beginning.", choice == Monitor.FIRST) { choice = Monitor.FIRST }
            PickLine("Choose seasons", "Pick the seasons to download.", choice == Monitor.PICKED) { choice = Monitor.PICKED }
        }
        if (choice == Monitor.PICKED) androidx.compose.foundation.layout.FlowRow(
            Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (n in seasons) FilterChip(if (n == 0) tr("Specials") else F.tf("Season {0}", n), n in picked) { picked = if (n in picked) picked - n else picked + n }
        }
        PillButton(tr("Add"), { onAdd(choice, picked.sorted()) }, Modifier.fillMaxWidth().padding(top = 16.dp), style = PillStyle.PRIMARY,
            icon = R.drawable.ic_add, enabled = choice != Monitor.PICKED || picked.isNotEmpty())
    }
}

/** Discover's options: what happens when a series is added, what is shown, and the size of the posters. */
@Composable
internal fun DiscoverSettings(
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
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        SheetTitle(tr("Discover settings"))
        Group {
            SwitchLine("Ask which episodes when adding a series", null, ask) { ask = it; DiscoverPrefs.setAskEpisodes(ctx, it) }
            SwitchLine("Hide titles already in my library", null, hide) { hide = it; DiscoverPrefs.setHideLibrary(ctx, it); onHide(it) }
        }
        if (!ask) {
            SectionLabel(tr("Episodes of a new series"))
            Group {
                listOf("Whole series", "Latest season", "Future episodes", "Missing episodes", "First season").forEachIndexed { i, label ->
                    PickLine(label, null, default == i) { default = i; DiscoverPrefs.setDefaultMonitor(ctx, i) }
                }
            }
        }
        SectionLabel(tr("Poster size"))
        val sizes = listOf("s", "m", "l")
        SegmentedTabs(listOf(tr("Small"), tr("Medium"), tr("Large")), sizes.indexOf(size).coerceAtLeast(0), { size = sizes[it]; DiscoverPrefs.setPosterSize(ctx, size); onPoster(size) })
        if (com.medram.aurelserver.services.TraktApi.isConnected(ctx)) TraktListsSetting(ctx, onLists)
        PillButton(tr("Load the lists again"), onClearCache, Modifier.padding(top = 20.dp))
    }
}
