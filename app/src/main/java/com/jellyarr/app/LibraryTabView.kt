package com.jellyarr.app

import com.jellyarr.app.ui.shell.HeaderAction
import com.termux.R
import android.app.Activity
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.jellyarr.app.services.JellyfinLibraryClient
import com.jellyarr.app.services.JellyfinLibraryClient.LibItem
import com.jellyarr.app.services.LibraryAutoDelete
import com.jellyarr.app.services.LibraryPrefs
import com.jellyarr.app.ui.F
import com.jellyarr.app.ui.ServiceScreen
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Library" tab: browse Jellyfin movies / series / seasons / episodes (watched filter, delete from a row menu),
 * the "recently watched" list and the auto-delete-after-watching settings. Sign-in is automatic (saved token,
 * the unified app account, API key); the form only appears when all of them fail.
 */
class LibraryTabView(activity: Activity) : ServiceScreen<Context>(
    activity, "Library", "Jellyfin movies and series", arrayOf("Movies", "Series", "Recently watched", "Auto-delete"),
    primaryCount = 3,
) {

    private companion object {
        const val MODE_MOVIES = 0
        const val MODE_SERIES = 1
        const val MODE_RECENT = 2
        const val MODE_AUTO = 3
        const val LIST_CHUNK = 60
        val WATCH_FILTERS = arrayOf("All", "Not watched", "Watched")
    }

    private var level = 0 // series: 0 = series list, 1 = seasons, 2 = episodes
    private var seriesId: String? = null
    private var seriesName: String? = null
    private var seasonId: String? = null
    private var seasonName: String? = null
    private var listLimit = LIST_CHUNK
    private var filterText = ""
    private var watchFilter = 0
    private var items: List<LibItem>? = null
    private var lastCount: String? = null
    private var autoSignInTried = false

    private var rowsBox: LinearLayout? = null
    private var countView: TextView? = null

    private val gridPrefs = act.getSharedPreferences("library_tab", Activity.MODE_PRIVATE)
    private var grid = gridPrefs.getBoolean("grid", false)
    private var summaryBox: LinearLayout? = null

    init {
        updateHeader()
    }

    override fun headerActions(): List<HeaderAction> {
        val scan = HeaderAction(R.drawable.ic_sync, "Scan library", Runnable {
            async({ c -> JellyfinLibraryClient.refreshLibraries(c) }, { t -> toast(F.firstLine(t)) }) {
                toast("Library scan started. New files appear in a few minutes.")
            }
        })
        val all = super.headerActions()
        return listOf(all[0], scan) + all.drop(1)
    }

    override fun sectionIcon(i: Int): Int = R.drawable.ic_trash

    override fun api(): Context = act

    override fun inDetail() = section == MODE_SERIES && level > 0

    override fun onLeaveSection() {
        level = 0
        listLimit = LIST_CHUNK
        filterText = ""
        watchFilter = 0
    }

    override fun clearRefs() {
        rowsBox = null
        countView = null
        summaryBox = null
    }

    override fun onBack(): Boolean {
        if (section == MODE_SERIES && level > 0) {
            level--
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
        renderNav()
        updateHeader()
        when (section) {
            MODE_AUTO -> renderAutoDelete()
            MODE_RECENT -> loadRecent()
            else -> loadBrowse()
        }
    }

    private fun updateHeader() {
        val user = JellyfinLibraryClient.currentUserName()
        setSubtitle(when {
            lastCount != null && !user.isNullOrEmpty() -> F.tf("{0} · signed in as {1}", lastCount, user)
            lastCount != null -> lastCount
            !user.isNullOrEmpty() -> F.tf("Jellyfin · signed in as {0}", user)
            else -> null
        })
    }

    // ================================================================== errors and sign-in

    private fun showError(err: Throwable) {
        when (err) {
            is JellyfinLibraryClient.UnreachableException ->
                showState(offlineCard("jellyfin", "Jellyfin", { portOpen(8096) && JellyfinLibraryClient.isReachable() }, 180_000L))
            is JellyfinLibraryClient.AuthException -> handleAuthError(err)
            else -> showState(errorCard("Could not load the library", F.firstLine(err)))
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

    private fun renderSignIn(err: Throwable, lastError: String?) {
        val card = card()
        card.addView(overline("Sign in to Jellyfin"))
        val refused = UnifiedAccount.isConfigured(act) && JellyfinLibraryClient.hasUnifiedLoginFailed(act)
        card.addView(UiKit.body(act, F.tr(if (refused)
            "Jellyfin did not accept the app account. Sign in once with a Jellyfin administrator account; the password stays on this device."
        else "Sign in once with a Jellyfin administrator account. The password stays on this device.")))

        val user = UiKit.input(act, F.tr("Username"))
        var pre = if (UnifiedAccount.isConfigured(act)) UnifiedAccount.getUsername(act).trim() else ""
        if (pre.isEmpty()) pre = JellyfinLibraryClient.suggestedUsername(act) ?: ""
        user.setText(pre)
        user.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        card.addView(user, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        val pass = UiKit.input(act, F.tr("Password (leave empty if none)"))
        pass.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        pass.imeOptions = EditorInfo.IME_ACTION_DONE
        card.addView(pass, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val errView = UiKit.caption(act, lastError ?: "")
        errView.setTextColor(AppTheme.danger())
        errView.setPadding(0, dp(8), 0, 0)
        errView.visibility = if (lastError == null) View.GONE else View.VISIBLE
        card.addView(errView)

        val signIn = UiKit.primary(act, F.tr("Sign in"), null)
        signIn.setOnClickListener {
            val u = user.text.toString().trim()
            val pw = pass.text.toString()
            if (u.isEmpty()) {
                errView.text = F.tr("Enter a username.")
                errView.visibility = View.VISIBLE
                return@setOnClickListener
            }
            if (!signIn.isEnabled) return@setOnClickListener
            setBusy(signIn, true)
            signIn.text = F.tr("Signing in…")
            errView.visibility = View.GONE
            val done = {
                setBusy(signIn, false)
                signIn.text = F.tr("Sign in")
            }
            async({ c -> JellyfinLibraryClient.loginAndStore(c, u, pw) }, { t ->
                done()
                errView.text = F.firstLine(t)
                errView.visibility = View.VISIBLE
            }) { res ->
                done()
                if (res == null) {
                    toast("Signed in")
                    refresh()
                } else {
                    errView.text = F.tr(res)
                    errView.visibility = View.VISIBLE
                }
            }
        }
        pass.setOnEditorActionListener { _, _, _ ->
            signIn.performClick()
            true
        }
        card.addView(UiKit.buttonRow(act, signIn))

        val diag = F.details(err)
        if (diag.isNotEmpty()) {
            val toggle = UiKit.caption(act, F.tr("Show details"))
            toggle.setTextColor(AppTheme.accent())
            toggle.setPadding(0, dp(12), 0, dp(4))
            val detail = UiKit.mono(act, diag)
            detail.setTextColor(AppTheme.textSecondary())
            detail.visibility = View.GONE
            toggle.setOnClickListener {
                val show = detail.visibility != View.VISIBLE
                detail.visibility = if (show) View.VISIBLE else View.GONE
                toggle.text = F.tr(if (show) "Hide details" else "Show details")
            }
            card.addView(toggle)
            card.addView(detail)
        }
        showState(card)
    }

    private fun portOpen(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 700) }
        true
    } catch (t: Throwable) {
        false
    }

    // ================================================================== browse

    private fun loadBrowse() {
        val g = gen
        val m = section
        val lv = level
        val sid = seriesId
        val seid = seasonId
        showLoading(when {
            m == MODE_MOVIES -> "Loading movies…"
            lv == 0 -> "Loading series…"
            lv == 1 -> "Loading seasons…"
            else -> "Loading episodes…"
        })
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
            if (lv == 0) lastCount = F.tf(if (m == MODE_MOVIES) "{0} movies" else "{0} series", list.size)
            updateHeader()
            renderBrowse()
        }
    }

    private fun renderBrowse() {
        val shell = UiKit.column(act)
        if (section == MODE_SERIES && level > 0) {
            val crumbs = UiKit.row(act)
            crumbs.setPadding(0, 0, 0, dp(10))
            val back = UiKit.chip(act, "‹  " + F.tr("Back"), false)
            back.setOnClickListener { onBack() }
            crumbs.addView(back, UiKit.chipLp(act))
            val path = if (level == 2 && seasonName != null) "$seriesName › $seasonName" else seriesName
            crumbs.addView(UiKit.singleLine(UiKit.subtitle(act, path ?: "")), LinearLayout.LayoutParams(0, -2, 1f))
            shell.addView(crumbs, LinearLayout.LayoutParams(-1, -2))
        }
        val hasWatchState = section == MODE_MOVIES || level == 2
        var summary: LinearLayout? = null
        if (level == 0) {
            summary = UiKit.column(act)
            shell.addView(summary, LinearLayout.LayoutParams(-1, -2))
        }
        if (level == 2) {
            filterChips(shell, WATCH_FILTERS, { watchFilter }) {
                watchFilter = it
                listLimit = LIST_CHUNK
                fillRows()
            }
        }
        val count = UiKit.caption(act, "")
        count.setPadding(dp(2), dp(10), dp(2), dp(8))
        shell.addView(count)
        val rows = UiKit.column(act)
        shell.addView(rows, LinearLayout.LayoutParams(-1, -2))
        showState(shell)
        if (level == 0) {
            val movies = section == MODE_MOVIES
            val tb = listToolbar(if (movies) "Search movies" else "Search series", filterText, {
                filterText = it
                listLimit = LIST_CHUNK
                fillRows()
            }, null, grid, {
                grid = !grid
                gridPrefs.edit().putBoolean("grid", grid).apply()
                listLimit = LIST_CHUNK
                renderBrowse()
            }, if (movies) WATCH_FILTERS else emptyArray(), { watchFilter }) {
                watchFilter = it
                listLimit = LIST_CHUNK
                scroll.scrollTo(0, 0)
                fillRows()
            }
            setToolbar(tb.view)
        }
        summaryBox = summary
        countView = count
        rowsBox = rows
        fillRows()
    }

    private fun fillSummary(all: List<LibItem>) {
        val box = summaryBox ?: return
        box.removeAllViews()
        if (all.isEmpty()) return
        val movies = section == MODE_MOVIES
        val unwatched = all.count { !it.played }
        val user = JellyfinLibraryClient.currentUserName()
        box.addView(summaryCard(R.drawable.ic_service_jellyfin,
            F.tf(if (movies) "{0} movies" else "{0} series", all.size),
            if (movies) F.tf("{0} not watched", unwatched) else "",
            F.joinDot("Jellyfin", user ?: "")))
    }

    private fun fillRows() {
        val rows = rowsBox ?: return
        val count = countView ?: return
        val all = items ?: return
        rows.removeAllViews()
        val f = if (level == 0) filterText.trim().lowercase(Locale.ROOT) else ""
        val hasWatchState = section == MODE_MOVIES || level == 2
        val list = all.filter { it ->
            (f.isEmpty() || (it.name ?: "").lowercase(Locale.ROOT).contains(f)) &&
                (!hasWatchState || watchFilter == 0 || (watchFilter == 2) == it.played)
        }
        val noun = when {
            section == MODE_MOVIES -> "movies"
            level == 0 -> "series"
            level == 1 -> "seasons"
            else -> "episodes"
        }
        if (level == 0) fillSummary(all)
        count.text = if (list.size == all.size) F.tf("{0} $noun", all.size) else F.tf("{0} of {1} $noun", list.size, all.size)
        if (list.isEmpty()) {
            rows.addView(if (all.isEmpty())
                UiKit.empty(act, F.tr("Nothing here yet"), F.tr("Items appear once Jellyfin has scanned them into its library."))
            else UiKit.empty(act, F.tr("No matches"), F.tr("Try another search or filter.")))
            return
        }
        val n = minOf(list.size, listLimit)
        val posters = !(section == MODE_SERIES && level == 2)
        if (grid && level == 0) {
            rows.addView(gridOf(list.take(n).map { libCell(it) }))
        } else {
            val card = listCard()
            for (i in 0 until n) {
                if (i > 0) card.addView(separator(if (posters) 64 else 12))
                card.addView(browseRow(list[i], posters))
            }
            rows.addView(card)
        }
        if (list.size > n) {
            rows.addView(UiKit.outline(act, F.tf("Show {0} more", minOf(list.size - n, LIST_CHUNK))) {
                listLimit += LIST_CHUNK
                fillRows()
            }, LinearLayout.LayoutParams(-1, dp(42)))
        }
    }

    private fun libCell(item: LibItem): View {
        val w = gridCellDp()
        val key = if (item.imageTag.isNullOrEmpty()) null else "jf:${item.id}:${item.imageTag}"
        val img = poster(key, w) { px -> JellyfinLibraryClient.loadPrimaryImage(act, item.id, item.imageTag, px) }
        val year = if (item.year > 0) item.year.toString() else ""
        val sub = if (item.type == "Series") F.joinDot(year, if (item.childCount > 0) F.tf("{0} seasons", item.childCount) else "") else year
        val badge = if (item.played && item.type != "Series") UiKit.badge(act, "✓", AppTheme.success()) else null
        var cell: View? = null
        val c = gridCell(img, w, item.displayTitle(), sub, badge) {
            if (item.type == "Series") {
                seriesId = item.id
                seriesName = item.name
                level = 1
                scroll.scrollTo(0, 0)
                refresh()
            } else cell?.let { v -> rowMenu(item, v) }
        }
        cell = c
        c.setOnLongClickListener {
            rowMenu(item, c)
            true
        }
        return c
    }

    private fun browseRow(it: LibItem, withPoster: Boolean): View {
        var open: (() -> Unit)? = null
        val title: String
        val meta: String
        when (it.type) {
            "Series" -> {
                title = it.name ?: ""
                meta = F.joinDot(if (it.childCount > 0) F.tf("{0} seasons", it.childCount) else "",
                    if (it.year > 0) it.year.toString() else "")
                open = {
                    seriesId = it.id
                    seriesName = it.name
                    level = 1
                    scroll.scrollTo(0, 0)
                    refresh()
                }
            }
            "Season" -> {
                title = it.name ?: ""
                meta = if (it.childCount > 0) F.tf("{0} episodes", it.childCount) else F.tr("Season")
                open = {
                    seasonId = it.id
                    seasonName = it.name
                    level = 2
                    scroll.scrollTo(0, 0)
                    refresh()
                }
            }
            "Episode" -> {
                title = (if (it.episodeNumber >= 0) F.tf("Episode {0}", it.episodeNumber) + " · " else "") + (it.name ?: "")
                meta = F.tr(if (it.played) "Watched" else "Not watched")
            }
            else -> {
                title = it.displayTitle()
                meta = F.tr(if (it.played) "Watched" else "Not watched")
            }
        }
        return itemRow(it, title, meta, if (withPoster) it.id else null, if (withPoster) it.imageTag else null, open,
            it.played && it.type != "Series" && it.type != "Season")
    }

    // ================================================================== recently watched

    private fun loadRecent() {
        val g = gen
        showLoading("Loading watch history…")
        async({ c -> JellyfinLibraryClient.recentlyWatched(c, 100) }, { t -> if (g == gen) showError(t) }) { list ->
            if (g != gen) return@async
            autoSignInTried = false
            updateHeader()
            if (list.isEmpty()) {
                showEmpty("Nothing watched yet", "Movies and episodes appear here after someone watches them.")
                return@async
            }
            val shell = UiKit.column(act)
            val c = UiKit.caption(act, F.tf("{0} watched items · latest first", list.size))
            c.setPadding(dp(2), 0, 0, dp(8))
            shell.addView(c)
            val card = listCard()
            for (it in list) {
                if (card.childCount > 0) card.addView(separator(64))
                val ep = it.type == "Episode" && it.seriesId != null
                val meta = F.joinDot(F.tf("Watched {0}", F.relTime(it.lastPlayedMs)), it.playedBy)
                card.addView(itemRow(it, it.displayTitle(), meta, if (ep) it.seriesId else it.id,
                    if (ep) it.seriesImageTag else it.imageTag, null, false))
            }
            shell.addView(card)
            showState(shell)
        }
    }

    // ================================================================== rows and deletion

    private fun itemRow(item: LibItem, title: String, meta: String, imageItemId: String?, imageTag: String?,
                        open: (() -> Unit)?, watchedBadge: Boolean): View {
        val row = listRow()
        if (imageItemId != null) {
            val key = if (imageTag.isNullOrEmpty()) null else "jf:$imageItemId:$imageTag"
            row.addView(poster(key, 40) { px -> JellyfinLibraryClient.loadPrimaryImage(act, imageItemId, imageTag, px) }, posterLp(40))
        }
        val tx = UiKit.column(act)
        tx.addView(rowTitle(title))
        tx.addView(rowMeta(meta))
        row.addView(tx, textLp(if (imageItemId != null) 12 else 0, 8))
        if (watchedBadge) {
            row.addView(UiKit.badge(act, F.tr("Watched"), AppTheme.success()),
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        val menu = iconButton("⋮", F.tr("More")) { rowMenu(item, row) }
        row.addView(menu, LinearLayout.LayoutParams(dp(34), dp(34)))
        if (open != null) row.setOnClickListener { open() } else row.setOnClickListener { rowMenu(item, row) }
        row.setOnLongClickListener {
            rowMenu(item, row)
            true
        }
        return row
    }

    private fun rowMenu(item: LibItem, row: View) {
        if (debounce()) return
        actions(item.displayTitle(), null, listOf(Triple("Delete from disk…", true) { confirmDelete(item, row) }))
    }

    private fun confirmDelete(item: LibItem, row: View) {
        if (dead() || !row.isEnabled) return
        val what = when (item.type) {
            "Series" -> "The whole series and all of its episode files are deleted from disk."
            "Season" -> "This season and all of its episode files are deleted from disk."
            else -> "The file is deleted from disk."
        }
        val s = Sheet("Delete from Jellyfin?", item.displayTitle())
        s.add(UiKit.body(act, F.tr(what) + "\n\n" +
            F.tr("This cannot be undone. Radarr or Sonarr may download it again unless it is unmonitored there.")))
        s.buttons("Delete", destructive = true) {
            s.dismiss()
            setBusy(row, true)
            async({ c -> JellyfinLibraryClient.deleteItemOrThrow(c, item.id) }, { t ->
                setBusy(row, false)
                toast(F.firstLine(t))
            }, slow = true) {
                toast("Deleted")
                if (item.type == "Series") level = 0
                if (item.type == "Season") level = 1
                refresh()
            }
        }
        s.show()
    }

    // ================================================================== auto-delete settings

    private fun renderAutoDelete() {
        val shell = UiKit.column(act)
        shell.addView(autoSection("Movies", "Delete a movie this many hours after it was last watched.",
            LibraryPrefs.isMoviesEnabled(act), { LibraryPrefs.setMoviesEnabled(act, it) },
            { LibraryPrefs.setMoviesHours(act, it) }, { LibraryPrefs.getMoviesHours(act) }))
        shell.addView(autoSection("Episodes", "Delete an episode this many hours after it was last watched.",
            LibraryPrefs.isSeriesEnabled(act), { LibraryPrefs.setSeriesEnabled(act, it) },
            { LibraryPrefs.setSeriesHours(act, it) }, { LibraryPrefs.getSeriesHours(act) }))

        val run = card()
        run.addView(overline("Last run"))
        val status = UiKit.body(act, "")
        val last = LibraryPrefs.getLastRun(act)
        val summary = LibraryPrefs.getLastSummary(act)
        status.text = if (last > 0) {
            val d = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(last))
            if (summary.isNullOrBlank()) d else d + "\n" + summary.trim()
        } else F.tr("Checks every 30 minutes while Jellyfin is running. It has not run yet.")
        run.addView(status)
        val preview = UiKit.outline(act, F.tr("Preview"), null)
        val runNow = UiKit.danger(act, F.tr("Run now"), null)
        preview.setOnClickListener { runAuto(true, status, preview, runNow) }
        runNow.setOnClickListener {
            confirm("Delete watched items now?",
                "Every watched movie or episode past its time limit is deleted from disk now. Use Preview to see the list first.",
                "Delete now", true) { runAuto(false, status, preview, runNow) }
        }
        run.addView(UiKit.buttonRow(act, preview, runNow))
        shell.addView(run)

        val note = UiKit.caption(act, F.tr("Time is counted from the most recent watch by any Jellyfin user, so an item another user has not seen yet can still be deleted. Radarr or Sonarr may download it again unless it is unmonitored there."))
        note.setPadding(dp(2), dp(4), dp(2), 0)
        shell.addView(note)
        showState(shell)
    }

    private fun autoSection(name: String, help: String, on: Boolean, setOn: (Boolean) -> Unit,
                            setHours: (Int) -> Unit, getHours: () -> Int): View {
        val card = card()
        val top = UiKit.row(act)
        val tx = UiKit.column(act)
        tx.addView(UiKit.subtitle(act, F.tr(name)))
        tx.addView(UiKit.caption(act, F.tr(help)).apply { setPadding(0, dp(2), 0, 0) })
        top.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) })
        val sw = UiStyle.newSwitch(act)
        sw.isChecked = on
        UiStyle.styleSwitch(act, sw)
        sw.setOnCheckedChangeListener { _, checked ->
            setOn(checked)
            toast(F.tf(if (checked) "Auto-delete on for {0}" else "Auto-delete off for {0}", F.tr(name)))
        }
        top.addView(sw)
        card.addView(top)

        val period = UiKit.row(act)
        period.setPadding(0, dp(12), 0, 0)
        period.addView(UiKit.text(act, F.tr("Delete after (hours)"), 13.5f, AppTheme.text(), null), LinearLayout.LayoutParams(0, -2, 1f))
        val input: EditText = UiKit.input(act, LibraryPrefs.DEFAULT_HOURS.toString())
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.setText(getHours().toString())
        input.gravity = Gravity.CENTER
        period.addView(input, LinearLayout.LayoutParams(dp(88), -2))
        val save: Button = UiKit.tonal(act, F.tr("Save"), null)
        period.addView(save, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        val dirty = UiStyle.bindDirty(save, input) { getHours().toString() }
        save.setOnClickListener {
            setHours(input.text.toString().trim().toIntOrNull() ?: LibraryPrefs.DEFAULT_HOURS)
            input.setText(getHours().toString())
            dirty.run()
            toast(F.tf("Saved: {0} h", getHours()))
        }
        card.addView(period)
        return card
    }

    private fun runAuto(dryRun: Boolean, status: TextView, a: Button, b: Button) {
        if (!a.isEnabled || !b.isEnabled) return
        setBusy(a, true)
        setBusy(b, true)
        status.text = F.tr(if (dryRun) "Checking…" else "Deleting…")
        async({ c -> LibraryAutoDelete.run(c, dryRun) }, { t ->
            setBusy(a, false)
            setBusy(b, false)
            status.text = F.tf("Failed: {0}", F.firstLine(t))
        }, slow = true) { msg ->
            setBusy(a, false)
            setBusy(b, false)
            status.text = if (msg.isNullOrEmpty()) F.tr("Done") else msg
        }
    }
}
