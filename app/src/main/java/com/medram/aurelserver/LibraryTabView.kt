package com.medram.aurelserver

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.medram.aurelserver.gateway.PlayerApp
import com.medram.aurelserver.services.JellyfinLibraryClient
import com.medram.aurelserver.services.JellyfinLibraryClient.LibItem
import com.medram.aurelserver.services.LibraryAutoDelete
import com.medram.aurelserver.services.LibraryPrefs
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.page.Act
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.page.Cell
import com.medram.aurelserver.ui.page.IconAct
import com.medram.aurelserver.ui.page.PageScreen
import com.medram.aurelserver.ui.page.Poster
import com.medram.aurelserver.ui.page.Tag
import com.medram.aurelserver.ui.page.Toolbar
import com.medram.aurelserver.ui.shell.HeaderAction
import com.termux.R
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

/**
 * "Library" tab: browse Jellyfin movies / series / seasons / episodes (watched filter, delete from a sheet),
 * the "recently watched" list and the auto-delete-after-watching settings. Sign-in is automatic (saved token,
 * the unified app account, API key); the form only appears when all of them fail.
 */
class LibraryTabView(activity: Activity) : PageScreen<Context>(
    activity, arrayOf("Movies", "Series", "Recently watched", "Auto-delete"), primaryCount = 2,
) {

    private companion object {
        const val MODE_MOVIES = 0
        const val MODE_SERIES = 1
        const val MODE_RECENT = 2
        const val MODE_AUTO = 3
        val WATCH_FILTERS = listOf("All", "Not watched", "Watched")
    }

    private var level = 0 // series: 0 = series list, 1 = seasons, 2 = episodes
    private var seriesId: String? = null
    private var seriesName: String? = null
    private var seasonId: String? = null
    private var seasonName: String? = null
    private var query = ""
    private var watchFilter = 0
    private var items: List<LibItem>? = null
    private var autoSignInTried = false
    private var autoStatus: String? = null

    private val prefs = act.getSharedPreferences("library_tab", Activity.MODE_PRIVATE)
    private var grid = prefs.getBoolean("grid", false)

    override fun headerActions(): List<HeaderAction> {
        val scan = HeaderAction(R.drawable.ic_sync, "Scan library", Runnable {
            async({ c -> JellyfinLibraryClient.refreshLibraries(c) }, { t -> toast(F.firstLine(t)) }) {
                toast("Library scan started. New files appear in a few minutes.")
            }
        })
        val all = super.headerActions()
        return listOf(all[0], scan) + all.drop(1)
    }

    override fun sectionIcon(i: Int): Int = if (i == MODE_RECENT) R.drawable.ic_history else R.drawable.ic_trash

    override fun api(): Context = act

    override fun inDetail() = section == MODE_SERIES && level > 0

    override fun onLeaveSection() {
        level = 0
        query = ""
        watchFilter = 0
        items = null
    }

    override fun onBack(): Boolean {
        if (section == MODE_SERIES && level > 0) {
            level--
            items = null
            refresh()
            return true
        }
        if (section != MODE_MOVIES) {
            go(MODE_MOVIES)
            return true
        }
        return false
    }

    override fun refresh() {
        gen++
        when (section) {
            MODE_AUTO -> renderAutoDelete()
            MODE_RECENT -> loadRecent()
            else -> loadBrowse()
        }
    }

    // ================================================================== errors and sign-in

    private fun showError(err: Throwable) {
        when (err) {
            is JellyfinLibraryClient.UnreachableException ->
                show(listOf(offlineBlock("jellyfin", { portOpen(com.medram.aurelserver.services.Ports.jellyfin) && JellyfinLibraryClient.isReachable() }, 180_000L)))
            is JellyfinLibraryClient.AuthException -> handleAuthError(err)
            else -> show(listOf(errorBlock("Could not load the library", F.firstLine(err))))
        }
    }

    /** No automatic sign-in worked: try the unified account once (unless Jellyfin refused it), else the form. */
    private fun handleAuthError(err: Throwable) {
        if (!autoSignInTried && UnifiedAccount.isConfigured(act) && !JellyfinLibraryClient.hasUnifiedLoginFailed(act)) {
            autoSignInTried = true
            showLoading("Signing in to Jellyfin…")
            val u = UnifiedAccount.getUsername(act).trim()
            val p = UnifiedAccount.getPassword(act)
            async({ c -> JellyfinLibraryClient.loginAndStore(c, u, p) }, { t -> renderSignIn(err, F.firstLine(t)) }) { res ->
                if (res == null) refresh() else renderSignIn(err, res)
            }
            return
        }
        renderSignIn(err, null)
    }

    private val signUser = mutableStateOf("")
    private val signPass = mutableStateOf("")

    private fun renderSignIn(err: Throwable, lastError: String?) {
        val refused = UnifiedAccount.isConfigured(act) && JellyfinLibraryClient.hasUnifiedLoginFailed(act)
        if (signUser.value.isEmpty()) {
            var pre = if (UnifiedAccount.isConfigured(act)) UnifiedAccount.getUsername(act).trim() else ""
            if (pre.isEmpty()) pre = JellyfinLibraryClient.suggestedUsername(act) ?: ""
            signUser.value = pre
        }
        val rows = listOf(
            Block.Body(if (refused)
                "Jellyfin did not accept the app account. Sign in once with a Jellyfin administrator account; the password stays on this device."
            else "Sign in once with a Jellyfin administrator account. The password stays on this device."),
            Block.Field("Username", signUser),
            Block.Field("Password (leave empty if none)", signPass, password = true, error = lastError?.let { F.tr(it) }),
            Block.Buttons(listOf(Act("Sign in", PillStyle.PRIMARY, key = "jf-signin") { signIn(err) })),
        )
        val blocks = arrayListOf<Block>(Block.Panel("Sign in to Jellyfin", rows))
        val diag = F.details(err)
        if (diag.isNotEmpty()) blocks.add(Block.Panel("Details", listOf(Block.Body(diag, mono = true, small = true))))
        show(blocks, key = "signin")
    }

    private fun signIn(err: Throwable) {
        val u = signUser.value.trim()
        val pw = signPass.value
        if (u.isEmpty()) {
            renderSignIn(err, "Enter a username.")
            return
        }
        if (isBusy("jf-signin")) return
        setBusy("jf-signin", true)
        async({ c -> JellyfinLibraryClient.loginAndStore(c, u, pw) }, { t ->
            setBusy("jf-signin", false)
            renderSignIn(err, F.firstLine(t))
        }, slow = true) { res ->
            setBusy("jf-signin", false)
            if (res == null) {
                signPass.value = ""
                toast("Signed in")
                refresh()
            } else renderSignIn(err, res)
        }
    }

    private fun portOpen(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 700) }
        true
    } catch (t: Throwable) {
        false
    }

    // ================================================================== browse

    private fun crumb(): String? = when {
        section != MODE_SERIES || level == 0 -> null
        level == 2 -> seasonName?.let { "${seriesName ?: ""} · $it" } ?: seriesName
        else -> seriesName ?: "Series"
    }

    private fun loadBrowse() {
        val g = gen
        val m = section
        val lv = level
        val sid = seriesId
        val seid = seasonId
        if (items == null) {
            show(listOf(Block.Loading(when {
                m == MODE_MOVIES -> "Loading movies…"
                lv == 0 -> "Loading series…"
                lv == 1 -> "Loading seasons…"
                else -> "Loading episodes…"
            })), back = crumb(), key = "b$m-$lv")
        }
        async({ c ->
            when {
                m == MODE_MOVIES -> JellyfinLibraryClient.movies(c)
                lv == 0 -> JellyfinLibraryClient.series(c)
                lv == 1 -> JellyfinLibraryClient.seasons(c, sid)
                else -> JellyfinLibraryClient.episodes(c, sid, seid)
            }
        }, { t -> if (g == gen) showError(t) }) { list ->
            if (g != gen) return@async
            autoSignInTried = false
            items = list
            renderBrowse()
        }
    }

    private fun noun(): String = when {
        section == MODE_MOVIES -> "movies"
        level == 0 -> "series"
        level == 1 -> "seasons"
        else -> "episodes"
    }

    private fun renderBrowse() {
        val all = items ?: return
        val movies = section == MODE_MOVIES
        val hasWatchState = movies || level == 2
        val f = if (level == 0) query.trim().lowercase(Locale.ROOT) else ""
        val list = all.filter {
            (f.isEmpty() || (it.name ?: "").lowercase(Locale.ROOT).contains(f)) &&
                (!hasWatchState || watchFilter == 0 || (watchFilter == 2) == it.played)
        }

        val summary = if (level == 0 && all.isNotEmpty()) {
            val user = JellyfinLibraryClient.currentUserName()
            val unwatched = all.count { !it.played }
            Block.Summary(0, F.tf(if (movies) "{0} movies" else "{0} series", all.size),
                if (movies) F.tf("{0} not watched", ltr(unwatched.toString())) else null,
                if (user.isNullOrEmpty()) "Jellyfin" else user)
        } else null

        val toolbar = if (level == 0) Toolbar(if (movies) "Search movies" else "Search series", query, { query = it; renderBrowse() },
            icons = listOf(IconAct(if (grid) R.drawable.ic_view_list else R.drawable.ic_view_grid, if (grid) "List view" else "Grid view") {
                grid = !grid
                prefs.edit().putBoolean("grid", grid).apply()
                renderBrowse()
            }),
            filters = if (movies) WATCH_FILTERS else emptyList(), filter = watchFilter,
            onFilter = { watchFilter = it; renderBrowse() }) else null

        val blocks = ArrayList<Block>()
        if (level == 2) blocks.add(Block.Segments(WATCH_FILTERS, watchFilter) { watchFilter = it; renderBrowse() })
        when {
            all.isEmpty() -> blocks.add(Block.Empty("Nothing here yet", "Items appear once Jellyfin has scanned them into its library.",
                R.drawable.ic_service_jellyfin))
            list.isEmpty() -> blocks.add(Block.Empty("No matches", "Try another search or filter.", R.drawable.ic_search))
            else -> {
                val n = noun()
                blocks.add(Block.Label(if (list.size == all.size) F.tf("{0} $n", all.size) else F.tf("{0} of {1} $n", list.size, all.size)))
                if (grid && level == 0) blocks.add(Block.Grid(list.map { cell(it) }))
                else list.forEach { blocks.add(browseItem(it)) }
            }
        }
        show(blocks, summary, toolbar, back = crumb(), key = "b$section-$level-${seriesId ?: ""}-${seasonId ?: ""}-$grid")
    }

    private fun posterOf(id: String?, tag: String?): Poster? {
        if (id.isNullOrEmpty() || tag.isNullOrEmpty()) return null
        return poster("jf:$id:$tag") { px -> JellyfinLibraryClient.loadPrimaryImage(act, id, tag, px) }
    }

    private fun watchedTag(it: LibItem): Tag? = when {
        it.type == "Series" || it.type == "Season" -> null
        it.played -> Tag("Watched", AppTheme.success())
        else -> Tag("Not watched", AppTheme.textMuted())
    }

    private fun openSeries(it: LibItem) {
        seriesId = it.id
        seriesName = it.name
        level = 1
        items = null
        gen++
        loadBrowse()
    }

    private fun openSeason(it: LibItem) {
        seasonId = it.id
        seasonName = it.name
        level = 2
        watchFilter = 0
        items = null
        gen++
        loadBrowse()
    }

    private fun cell(item: LibItem): Cell {
        val year = if (item.year > 0) item.year.toString() else ""
        val sub = if (item.type == "Series") F.joinDot(year, if (item.childCount > 0) F.tf("{0} seasons", item.childCount) else "") else year
        return Cell(item.displayTitle(), sub, posterOf(item.id, item.imageTag), watchedTag(item)?.takeIf { item.played }) {
            if (item.type == "Series") openSeries(item) else rowMenu(item)
        }
    }

    private fun browseItem(it: LibItem): Block.Item {
        val more = IconAct(R.drawable.ic_more_vert, "More") { rowMenu(it) }
        return when (it.type) {
            "Series" -> Block.Item(it.name ?: "", meta = F.joinDot(if (it.childCount > 0) F.tf("{0} seasons", it.childCount) else "",
                if (it.year > 0) it.year.toString() else ""), poster = posterOf(it.id, it.imageTag), trailing = more,
                onClick = { openSeries(it) }, key = it.id)
            "Season" -> Block.Item(it.name ?: "", meta = if (it.childCount > 0) F.tf("{0} episodes", it.childCount) else F.tr("Season"),
                poster = posterOf(it.id, it.imageTag), trailing = more, onClick = { openSeason(it) }, key = it.id)
            "Episode" -> Block.Item((if (it.episodeNumber >= 0) F.tf("Episode {0}", it.episodeNumber) + " · " else "") + (it.name ?: ""),
                tag = watchedTag(it), icon = R.drawable.ic_play,
                trailing = more, onClick = { rowMenu(it) }, key = it.id)
            else -> Block.Item(it.displayTitle(), tag = watchedTag(it),
                poster = posterOf(it.id, it.imageTag), trailing = more, onClick = { rowMenu(it) }, key = it.id)
        }
    }

    // ================================================================== recently watched

    private fun loadRecent() {
        val g = gen
        showLoading("Loading watch history…")
        async({ c -> JellyfinLibraryClient.recentlyWatched(c, 100) }, { t -> if (g == gen) showError(t) }) { list ->
            if (g != gen) return@async
            autoSignInTried = false
            if (list.isEmpty()) {
                showEmpty("Nothing watched yet", "Movies and episodes appear here after someone watches them.", R.drawable.ic_history)
                return@async
            }
            val blocks = ArrayList<Block>()
            blocks.add(Block.Label(F.tf("{0} watched items · latest first", list.size)))
            list.forEach {
                val ep = it.type == "Episode" && it.seriesId != null
                blocks.add(Block.Item(it.displayTitle(), meta = F.joinDot(F.tf("Watched {0}", F.relTime(it.lastPlayedMs)), it.playedBy),
                    poster = if (ep) posterOf(it.seriesId, it.seriesImageTag) else posterOf(it.id, it.imageTag),
                    onClick = { rowMenu(it) }, key = "r${it.id}"))
            }
            show(blocks)
        }
    }

    // ================================================================== deletion

    private fun rowMenu(item: LibItem) {
        if (debounce()) return
        val choices = ArrayList<Triple<String, Boolean, () -> Unit>>()
        if (PlayerApp.canOpen(act)) choices += Triple("Open in Aurel Player", false) { async({ c -> PlayerApp.open(c, item.id.orEmpty()) }) {} }
        choices += Triple("Delete from disk…", true) { confirmDelete(item) }
        actions(item.displayTitle(), null, choices)
    }

    private fun confirmDelete(item: LibItem) {
        val what = when (item.type) {
            "Series" -> "The whole series and all of its episode files are deleted from disk."
            "Season" -> "This season and all of its episode files are deleted from disk."
            else -> "The file is deleted from disk."
        }
        val s = Sheet("Delete from Jellyfin?", item.displayTitle())
        s.blocks = listOf(Block.Body(F.tr(what) + "\n\n" +
            F.tr("This cannot be undone. Radarr or Sonarr may download it again unless it is unmonitored there.")))
        s.confirmButtons("Delete", destructive = true, key = "jf-del") {
            action("jf-del", "Deleted", after = {
                s.dismiss()
                if (item.type == "Series") level = 0
                if (item.type == "Season") level = 1
                items = null
                refresh()
            }, slow = true) { c -> JellyfinLibraryClient.deleteItemOrThrow(c, item.id) }
        }
        s.show()
    }

    // ================================================================== auto-delete settings

    private val movieHours = mutableStateOf("")
    private val episodeHours = mutableStateOf("")

    private fun renderAutoDelete() {
        movieHours.value = LibraryPrefs.getMoviesHours(act).toString()
        episodeHours.value = LibraryPrefs.getSeriesHours(act).toString()
        val last = LibraryPrefs.getLastRun(act)
        val summary = LibraryPrefs.getLastSummary(act)
        val status = autoStatus ?: if (last > 0) {
            val d = F.dateTime(last)
            if (summary.isNullOrBlank()) d else d + "\n" + summary.trim()
        } else F.tr("Checks every 30 minutes while Jellyfin is running. It has not run yet.")
        val busy = isBusy("jf-auto")
        show(listOf(
            autoPanel("Movies", "Delete a movie this many hours after it was last watched.", LibraryPrefs.isMoviesEnabled(act),
                { LibraryPrefs.setMoviesEnabled(act, it) }, movieHours) { LibraryPrefs.setMoviesHours(act, it); LibraryPrefs.getMoviesHours(act) },
            autoPanel("Episodes", "Delete an episode this many hours after it was last watched.", LibraryPrefs.isSeriesEnabled(act),
                { LibraryPrefs.setSeriesEnabled(act, it) }, episodeHours) { LibraryPrefs.setSeriesHours(act, it); LibraryPrefs.getSeriesHours(act) },
            Block.Panel("Last run", listOf(
                Block.Body(status),
                Block.Buttons(listOf(
                    Act("Preview", PillStyle.OUTLINE, enabled = !busy) { runAuto(true) },
                    Act("Run now", PillStyle.DANGER, key = "jf-auto") {
                        confirm("Delete watched items now?",
                            "Every watched movie or episode past its time limit is deleted from disk now. Use Preview to see the list first.",
                            "Delete now", true) { runAuto(false) }
                    },
                )),
            )),
            Block.Body("Time is counted from the most recent watch by any Jellyfin user, so an item another user has not seen yet can still be deleted. Radarr or Sonarr may download it again unless it is unmonitored there.",
                small = true),
        ))
    }

    private fun autoPanel(name: String, help: String, on: Boolean, setOn: (Boolean) -> Unit,
                          hours: MutableState<String>, save: (Int) -> Int): Block.Panel {
        val state = mutableStateOf(on)
        return Block.Panel(name, listOf(
            Block.Toggle("Auto-delete", help, state) { checked ->
                setOn(checked)
                toast(F.tf(if (checked) "Auto-delete on for {0}" else "Auto-delete off for {0}", F.tr(name)))
            },
            Block.Field("Delete after (hours)", hours, LibraryPrefs.DEFAULT_HOURS.toString(), number = true),
            Block.Buttons(listOf(Act("Save", PillStyle.TONAL) {
                val v = save(hours.value.trim().toIntOrNull() ?: LibraryPrefs.DEFAULT_HOURS)
                hours.value = v.toString()
                toast(F.tf("Saved: {0} h", v))
            })),
        ))
    }

    private fun runAuto(dryRun: Boolean) {
        if (isBusy("jf-auto")) return
        setBusy("jf-auto", true)
        autoStatus = F.tr(if (dryRun) "Checking…" else "Deleting…")
        renderAutoDelete()
        async({ c -> LibraryAutoDelete.run(c, dryRun) }, { t ->
            setBusy("jf-auto", false)
            autoStatus = F.tf("Failed: {0}", F.firstLine(t))
            if (section == MODE_AUTO) renderAutoDelete()
        }, slow = true) { msg ->
            setBusy("jf-auto", false)
            autoStatus = if (msg.isNullOrEmpty()) F.tr("Done") else msg
            if (section == MODE_AUTO) renderAutoDelete()
        }
    }

    internal fun preview(list: List<LibItem>, gridView: Boolean) {
        grid = gridView
        items = list
        renderBrowse()
    }
}
