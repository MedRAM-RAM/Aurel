package com.jellyarr.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.jellyarr.app.services.AutoImport
import com.jellyarr.app.services.JellyfinLibraryClient
import com.jellyarr.app.services.MediaNameParser
import com.jellyarr.app.services.OrganizeExecutor
import com.jellyarr.app.services.OrganizeJournal
import com.jellyarr.app.services.OrganizePlanner
import com.jellyarr.app.services.RadarrApi
import com.jellyarr.app.services.SonarrApi
import com.jellyarr.app.util.Fmt
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen file organizer (Media tab > Organize). Lists every finished video file in the download folders (and an
 * optional extra source folder), shows what each one is, where it will go and whether something is already there,
 * and moves or copies the selection: through Radarr / Sonarr first (they stay aware of the file), or directly like
 * the old shell script. Every operation is journaled and can be undone from History.
 */
class OrganizeScreen(private val act: Activity) {

    private class Item(val file: File, val size: Long, val parentName: String?, val root: File) {
        var override: MediaNameParser.Parsed? = null
        lateinit var plan: OrganizePlanner.Plan
        var selected = false
    }

    private val prefs = act.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val journal = OrganizeJournal(File(act.filesDir, "organize_journal.json"))
    private val bg = Executors.newSingleThreadExecutor()
    private val items = ArrayList<Item>()
    private val ignored = HashSet<String>()
    private var dialog: Dialog? = null
    private var list: LinearLayout? = null
    private lateinit var summary: TextView
    private lateinit var engineBtn: Button
    private lateinit var conflictBtn: Button
    private lateinit var moveBtn: Button
    private lateinit var copyBtn: Button
    private var filter = "all" // all | movies | tv
    @Volatile private var busy = false

    private fun dp(v: Float): Int = UiKit.dp(act, v)
    private fun tr(s: String): String = I18n.tr(s)

    // ------------------------------------------------------------------ screen

    fun show() {
        val dlg = Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar)
        dialog = dlg
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = UiKit.column(act)
        root.setBackgroundColor(AppTheme.bg())
        root.setPadding(dp(14f), dp(14f), dp(14f), dp(10f))

        val head = UiKit.row(act)
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(UiKit.text(act, tr("Organize files"), 20f, AppTheme.text(), UiKit.BOLD), LinearLayout.LayoutParams(0, -2, 1.0f))
        val history = UiKit.outline(act, tr("History")) { showHistory() }
        history.textSize = 12f
        head.addView(history, LinearLayout.LayoutParams(-2, dp(36f)))
        val close = UiKit.outline(act, tr("Close")) { dlg.dismiss() }
        close.textSize = 12f
        head.addView(close, LinearLayout.LayoutParams(-2, dp(36f)).also { it.marginStart = dp(6f) })
        root.addView(head)

        summary = UiKit.caption(act, "")
        summary.setPadding(0, dp(6f), 0, dp(6f))
        root.addView(summary)

        val filters = UiKit.row(act)
        filters.addView(filterButton("All", "all"), LinearLayout.LayoutParams(0, dp(36f), 1.0f))
        filters.addView(filterButton("Movies", "movies"), LinearLayout.LayoutParams(0, dp(36f), 1.0f))
        filters.addView(filterButton("TV", "tv"), LinearLayout.LayoutParams(0, dp(36f), 1.0f))
        val all = UiKit.outline(act, tr("Select all")) { selectAll() }
        all.textSize = 11.5f
        filters.addView(all, LinearLayout.LayoutParams(0, dp(36f), 1.3f))
        val refresh = UiKit.outline(act, tr("Refresh")) { load() }
        refresh.textSize = 11.5f
        filters.addView(refresh, LinearLayout.LayoutParams(0, dp(36f), 1.1f))
        root.addView(filters)

        val scroll = ScrollView(act)
        val l = UiKit.column(act)
        list = l
        scroll.addView(l)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1.0f).also { it.topMargin = dp(8f) })

        // options
        val opts = UiKit.row(act)
        engineBtn = UiKit.outline(act, "") { cycleEngine() }
        conflictBtn = UiKit.outline(act, "") { cycleConflict() }
        engineBtn.textSize = 11f
        conflictBtn.textSize = 11f
        opts.addView(engineBtn, LinearLayout.LayoutParams(0, dp(40f), 1.0f).also { it.marginEnd = dp(6f) })
        opts.addView(conflictBtn, LinearLayout.LayoutParams(0, dp(40f), 1.0f))
        root.addView(opts, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(8f) })
        val source = UiKit.outline(act, tr("Extra source folder…")) { editSource() }
        source.textSize = 11f
        root.addView(source, LinearLayout.LayoutParams(-1, dp(36f)).also { it.topMargin = dp(6f) })

        val actions = UiKit.row(act)
        moveBtn = UiKit.primary(act, tr("Move")) { run(true) }
        copyBtn = UiKit.tonal(act, tr("Copy")) { run(false) }
        actions.addView(moveBtn, LinearLayout.LayoutParams(0, dp(46f), 1.0f).also { it.marginEnd = dp(8f) })
        actions.addView(copyBtn, LinearLayout.LayoutParams(0, dp(46f), 1.0f))
        root.addView(actions, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(8f) })

        dlg.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        dlg.window?.setLayout(-1, -1)
        dlg.show()
        refreshOptions()
        load()
    }

    private fun filterButton(label: String, key: String): Button {
        val b = UiKit.outline(act, tr(label)) {
            filter = key
            render()
        }
        b.textSize = 11.5f
        return b
    }

    // ------------------------------------------------------------------ options

    private fun engine(): String = prefs.getString(K_ENGINE, "managers") ?: "managers"

    private fun conflict(): OrganizeExecutor.Conflict = try {
        OrganizeExecutor.Conflict.valueOf(prefs.getString(K_CONFLICT, "SKIP") ?: "SKIP")
    } catch (_: Throwable) {
        OrganizeExecutor.Conflict.SKIP
    }

    private fun refreshOptions() {
        engineBtn.text = tr(if (engine() == "direct") "Engine: direct (like the old script)" else "Engine: Radarr / Sonarr first")
        conflictBtn.text = tr(
            when (conflict()) {
                OrganizeExecutor.Conflict.SKIP -> "If it exists: skip"
                OrganizeExecutor.Conflict.REPLACE -> "If it exists: replace"
                else -> "If it exists: keep both"
            },
        )
    }

    private fun cycleEngine() {
        prefs.edit().putString(K_ENGINE, if (engine() == "direct") "managers" else "direct").apply()
        refreshOptions()
    }

    private fun cycleConflict() {
        val n = when (conflict()) {
            OrganizeExecutor.Conflict.SKIP -> OrganizeExecutor.Conflict.REPLACE
            OrganizeExecutor.Conflict.REPLACE -> OrganizeExecutor.Conflict.KEEP_BOTH
            else -> OrganizeExecutor.Conflict.SKIP
        }
        prefs.edit().putString(K_CONFLICT, n.name).apply()
        refreshOptions()
    }

    private fun editSource() {
        val e = UiKit.input(act, "/storage/emulated/0/…")
        e.setText(prefs.getString(K_SOURCE, ""))
        val box = UiKit.column(act)
        box.setPadding(dp(20f), dp(8f), dp(20f), 0)
        box.addView(UiKit.caption(act, tr("A folder with finished downloads from anywhere else (leave empty for none).")))
        box.addView(e)
        AlertDialog.Builder(act)
            .setTitle(tr("Extra source folder"))
            .setView(box)
            .setPositiveButton(tr("Save")) { _, _ ->
                prefs.edit().putString(K_SOURCE, e.text.toString().trim()).apply()
                load()
            }
            .setNegativeButton(tr("Cancel"), null)
            .show()
    }

    // ------------------------------------------------------------------ scanning

    private fun load() {
        summary.text = tr("Looking for files…")
        try {
            bg.execute {
                val found = scan()
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    items.clear()
                    items.addAll(found)
                    replan()
                    for (it in items) it.selected = !it.plan.exists && !it.plan.needsReview()
                    render()
                }
            }
        } catch (_: RejectedExecutionException) {
            // shutting down
        }
    }

    private fun scan(): List<Item> {
        val sm = MediaStorageManager.getInstance(act)
        val roots = ArrayList<File>()
        roots.add(sm.radarrDownloadsDir)
        roots.add(sm.sonarrDownloadsDir)
        roots.add(File(sm.downloadsDir, "torrents/radarr"))
        roots.add(File(sm.downloadsDir, "torrents/sonarr"))
        roots.add(sm.torrents)
        // Transmission's own download folder (whatever was set in its settings) and the old default: Downloads itself
        roots.add(sm.transmissionDownloadsDir)
        roots.add(sm.downloadsDir)
        val extra = prefs.getString(K_SOURCE, "") ?: ""
        if (extra.isNotEmpty()) roots.add(File(extra))
        val busyPaths = AutoImport.unfinishedPaths(act)
        val imported = AutoImport.importedPaths(act)
        val out = ArrayList<Item>()
        val seen = HashSet<String>()
        for (r in roots) collect(r, r, 0, busyPaths, imported, seen, out)
        out.sortWith { a, b -> a.file.name.compareTo(b.file.name, ignoreCase = true) }
        return out
    }

    private fun collect(root: File, dir: File, depth: Int, busy: List<String>, imported: Map<String, Long>, seen: MutableSet<String>, out: MutableList<Item>) {
        val files = dir.listFiles()
        if (files == null || depth > 4) return
        for (f in files) {
            if (f.name.startsWith(".")) continue
            if (f.isDirectory) {
                collect(root, f, depth + 1, busy, imported, seen, out)
                continue
            }
            val path = f.absolutePath
            if (!VIDEO.matches(f.name) || f.length() < MIN_VIDEO_BYTES) continue
            if (SAMPLE.matches(f.name.lowercase(Locale.ROOT))) continue
            if (imported.containsKey(path) || ignored.contains(path) || !seen.add(path)) continue
            if (busy.any { path == it || path.startsWith("$it/") }) continue
            val parent = f.parentFile
            out.add(Item(f, f.length(), if (parent != null && parent != root) parent.name else null, root))
        }
    }

    /** Plans every item together (the season rule needs the whole batch). */
    private fun replan() {
        val sm = MediaStorageManager.getInstance(act)
        val input = items.map { OrganizePlanner.Input(it.file, it.parentName, it.override, it.root) }
        val plans = OrganizePlanner.plan(input, sm.moviesDir, sm.tvDir)
        for (i in items.indices) items[i].plan = plans[i]
    }

    // ------------------------------------------------------------------ list

    private fun selectAll() {
        val any = items.any { visible(it) && !it.selected }
        for (it in items) if (visible(it)) it.selected = any
        render()
    }

    private fun visible(it: Item): Boolean = when (filter) {
        "movies" -> !it.plan.episode
        "tv" -> it.plan.episode
        else -> true
    }

    private fun render() {
        val l = list ?: return
        l.removeAllViews()
        var shown = 0
        var selected = 0
        var selectedBytes = 0L
        var conflicts = 0
        for (it in items) {
            if (it.selected) {
                selected++
                selectedBytes += it.size
            }
            if (it.plan.exists) conflicts++
            if (!visible(it)) continue
            if (shown++ > 0) l.addView(UiKit.divider(act))
            l.addView(row(it))
        }
        if (shown == 0) {
            l.addView(UiKit.caption(act, tr(if (items.isEmpty()) "No finished video files found in the download folders." else "Nothing in this filter.")))
        }
        summary.text = items.size.toString() + " " + tr("files") + " · " + selected + " " + tr("selected") +
            (if (selected > 0) " (" + Fmt.bytes(selectedBytes) + ")" else "") +
            (if (conflicts > 0) " · $conflicts " + tr("already there") else "")
        val can = selected > 0 && !busy
        moveBtn.isEnabled = can
        copyBtn.isEnabled = can
    }

    private fun row(item: Item): View {
        val it = item
        val row = UiKit.row(act)
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(8f), 0, dp(8f))
        val cb = CheckBox(act)
        cb.isChecked = it.selected
        cb.setOnCheckedChangeListener { _, checked ->
            it.selected = checked
            updateSummaryOnly()
        }
        row.addView(cb)

        val col = UiKit.column(act)
        val p = it.plan
        val what = if (p.episode) p.title + String.format(Locale.ROOT, "  S%02dE%02d", maxOf(p.season, 0), maxOf(p.episodeNum, 0))
        else p.title + if (p.year > 0) " (${p.year})" else ""
        col.addView(UiKit.text(act, what, 14f, AppTheme.text(), UiKit.BOLD))
        val file = UiKit.caption(act, it.file.name)
        file.textDirection = View.TEXT_DIRECTION_LTR
        col.addView(file)
        val sm = MediaStorageManager.getInstance(act)
        val libRoot = if (p.episode) sm.tvDir else sm.moviesDir
        val dest = UiKit.mono(act, "→ " + (if (p.episode) "TV/" else "Movies/") + p.relativeTo(libRoot))
        dest.textSize = 10.5f
        dest.textDirection = View.TEXT_DIRECTION_LTR
        col.addView(dest)
        val state: String
        val color: Int
        if (p.needsReview()) {
            state = tr(p.doubt ?: "") + " · " + tr("Check the match")
            color = AppTheme.warning()
        } else if (p.sameFile) {
            state = tr("The same file is already in the library")
            color = AppTheme.warning()
        } else if (p.exists) {
            state = tr("A file with that name is in the library")
            color = AppTheme.warning()
        } else {
            state = tr(if (p.episode) "Episode" else "Movie") + " · " + Fmt.bytes(it.size) + " · " + tr("Ready") +
                (if (p.sidecars.isEmpty()) "" else " · " + p.sidecars.size + " " + tr("subtitles"))
            color = AppTheme.accent()
        }
        val st = UiKit.caption(act, state)
        st.setTextColor(color)
        col.addView(st)
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1.0f))
        col.setOnClickListener { details(item) }
        return row
    }

    private fun updateSummaryOnly() {
        val chosen = items.filter { it.selected }
        val bytes = chosen.sumOf { it.size }
        summary.text = items.size.toString() + " " + tr("files") + " · " + chosen.size + " " + tr("selected") +
            (if (chosen.isNotEmpty()) " (" + Fmt.bytes(bytes) + ")" else "")
        moveBtn.isEnabled = chosen.isNotEmpty() && !busy
        copyBtn.isEnabled = chosen.isNotEmpty() && !busy
    }

    // ------------------------------------------------------------------ one file

    private fun details(it: Item) {
        val p = it.plan
        val msg = it.file.absolutePath + "\n" + Fmt.bytes(it.size) +
            "\n\n" + tr("Will go to:") + "\n" + p.destination.absolutePath +
            (if (p.exists) "\n\n" + tr(if (p.sameFile) "The same file is already there." else "A file with that name is already there.") else "")
        AlertDialog.Builder(act)
            .setTitle(if (p.episode) p.title + String.format(Locale.ROOT, " S%02dE%02d", maxOf(p.season, 0), maxOf(p.episodeNum, 0)) else p.title)
            .setMessage(msg)
            .setPositiveButton(tr("Change match…")) { _, _ -> editMatch(it) }
            .setNeutralButton(tr("Ignore")) { _, _ ->
                ignored.add(it.file.absolutePath)
                items.remove(it)
                replan()
                render()
            }
            .setNegativeButton(tr("Close"), null)
            .show()
    }

    /** Title, year, and for a series the season and episode: the destination is recomputed. */
    private fun editMatch(it: Item) {
        val p = it.plan
        val box = UiKit.column(act)
        box.setPadding(dp(20f), dp(8f), dp(20f), 0)
        val title = UiKit.input(act, tr("Title"))
        title.setText(p.title)
        val year = UiKit.input(act, tr("Year (movies)"))
        year.inputType = InputType.TYPE_CLASS_NUMBER
        if (p.year > 0) year.setText(p.year.toString())
        val season = UiKit.input(act, tr("Season (series only)"))
        season.inputType = InputType.TYPE_CLASS_NUMBER
        val ep = UiKit.input(act, tr("Episode (series only)"))
        ep.inputType = InputType.TYPE_CLASS_NUMBER
        if (p.episode) {
            season.setText(maxOf(p.season, 1).toString())
            if (p.episodeNum > 0) ep.setText(p.episodeNum.toString())
        }
        for (v in arrayOf<EditText>(title, year, season, ep)) {
            box.addView(v, LinearLayout.LayoutParams(-1, -2).also { lp -> lp.topMargin = dp(6f) })
        }
        box.addView(UiKit.caption(act, tr("Fill season and episode to make it an episode of a series; leave them empty for a movie.")))
        AlertDialog.Builder(act)
            .setTitle(tr("Change match"))
            .setView(box)
            .setPositiveButton(tr("Save")) { _, _ ->
                val episode = season.text.toString().trim().isNotEmpty() && ep.text.toString().trim().isNotEmpty()
                it.override = MediaNameParser.Parsed.of(
                    episode, title.text.toString(), num(year.text.toString()), num(season.text.toString()), num(ep.text.toString()),
                )
                replan()
                render()
            }
            .setNegativeButton(tr("Cancel"), null)
            .show()
    }

    private fun num(s: String): Int = s.trim().toIntOrNull() ?: 0

    // ------------------------------------------------------------------ running

    private fun run(moveRequested: Boolean) {
        val chosen = items.filter { it.selected }
        if (chosen.isEmpty() || busy) return
        val managers = engine() == "managers"
        // Radarr / Sonarr never move a download (it stays for seeding): with them it is always a copy.
        val move = moveRequested && !managers
        val how = if (managers) "Radarr / Sonarr copy each file (and are told about it). When they cannot, the file is copied directly."
        else if (move) "Each file is moved into the Movies / TV folders and the libraries are scanned. Radarr / Sonarr do not track files placed this way."
        else "Each file is copied into the Movies / TV folders and the libraries are scanned. Radarr / Sonarr do not track files placed this way."
        AlertDialog.Builder(act)
            .setTitle(tr(if (move) "Move files" else "Copy files"))
            .setMessage(chosen.size.toString() + " " + tr("files") + "\n" + tr(how) + "\n\n" + tr("Everything can be undone from History."))
            .setPositiveButton(tr(if (move) "Move" else "Copy")) { _, _ -> execute(chosen, move, managers) }
            .setNegativeButton(tr("Cancel"), null)
            .show()
    }

    private fun execute(chosen: List<Item>, move: Boolean, managers: Boolean) {
        busy = true
        render()
        val cancel = AtomicBoolean()
        val box = UiKit.column(act)
        box.setPadding(dp(20f), dp(12f), dp(20f), 0)
        val now = UiKit.caption(act, "")
        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = chosen.size
        box.addView(now)
        box.addView(bar, LinearLayout.LayoutParams(-1, -2))
        val progress = AlertDialog.Builder(act)
            .setTitle(tr(if (move) "Moving…" else "Copying…"))
            .setView(box)
            .setCancelable(false)
            .setNegativeButton(tr("Stop")) { _, _ -> cancel.set(true) }
            .show()
        val conflict = conflict()
        try {
            bg.execute {
                val report = ArrayList<String>()
                var ok = 0
                var fail = 0
                var i = 0
                while (i < chosen.size && !cancel.get()) {
                    val it = chosen[i]
                    val idx = i
                    i++
                    act.runOnUiThread {
                        now.text = "${idx + 1}/${chosen.size}  ${it.file.name}"
                        bar.progress = idx
                    }
                    var error: String? = null
                    var done = false
                    if (managers) {
                        error = AutoImport.organizeOne(act, it.file, it.plan.episode)
                        done = error == null
                    }
                    // fallback: when Radarr / Sonarr cannot, the file is placed directly
                    if (!done) {
                        val r = OrganizeExecutor.run(listOf(it.plan), move, conflict, journal, null, null)[0]
                        if (r.ok()) {
                            done = true
                            error = null
                        } else if ("skipped" != r.status || error == null) {
                            error = (if (error != null) "$error · " else "") + tr(r.message)
                        }
                        if ("skipped" == r.status) {
                            report.add("= ${it.file.name} — " + tr(r.message))
                            continue
                        }
                    }
                    if (done) {
                        ok++
                        report.add("✓ ${it.file.name}")
                    } else {
                        fail++
                        report.add("✗ ${it.file.name} — $error")
                    }
                }
                rescan()
                act.runOnUiThread {
                    progress.dismiss()
                    busy = false
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    showReport(ok, fail, report)
                    load()
                }
            }
        } catch (_: RejectedExecutionException) {
            busy = false
            progress.dismiss()
        }
    }

    /** Radarr / Sonarr re-read their folders and Jellyfin scans its libraries. */
    private fun rescan() {
        try { if (RadarrApi.isPortOpen()) RadarrApi.get(act).simpleCommand("RescanMovie") } catch (_: Throwable) { /* not running */ }
        try { SonarrApi.get(act).simpleCommand("RescanSeries") } catch (_: Throwable) { /* not running */ }
        try { JellyfinLibraryClient.refreshLibraries(act) } catch (_: Throwable) { /* not running */ }
    }

    private fun showReport(ok: Int, fail: Int, lines: List<String>) {
        val sv = ScrollView(act)
        val t = UiKit.mono(act, lines.joinToString("\n").trim())
        t.textSize = 11f
        t.setPadding(dp(20f), dp(8f), dp(20f), 0)
        t.textDirection = View.TEXT_DIRECTION_LTR
        sv.addView(t)
        AlertDialog.Builder(act)
            .setTitle(ok.toString() + " " + tr("done") + if (fail > 0) " · $fail " + tr("failed") else "")
            .setView(sv)
            .setPositiveButton(tr("OK"), null)
            .show()
    }

    // ------------------------------------------------------------------ history

    private fun showHistory() {
        val all = journal.list()
        val col = UiKit.column(act)
        col.setPadding(dp(16f), dp(8f), dp(16f), 0)
        if (all.isEmpty()) col.addView(UiKit.caption(act, tr("Nothing yet.")))
        val df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        for (e in all.take(60)) {
            val r = UiKit.column(act)
            r.setPadding(0, dp(6f), 0, dp(6f))
            val name = UiKit.text(act, (if (e.move) "↦ " else "⧉ ") + e.name(), 13f, AppTheme.text(), UiKit.MEDIUM)
            name.textDirection = View.TEXT_DIRECTION_LTR
            r.addView(name)
            r.addView(UiKit.caption(act, df.format(Date(e.time)) + " · " + tr(if (e.move) "Moved" else "Copied") + if (e.undone) " · " + tr("Undone") else ""))
            if (!e.undone) {
                val undo = UiKit.outline(act, tr("Undo")) { v ->
                    val err = journal.undo(e)
                    Toast.makeText(act, if (err == null) tr("Undone.") else tr(err), Toast.LENGTH_LONG).show()
                    v.isEnabled = false
                    if (err == null) load()
                }
                undo.textSize = 11.5f
                r.addView(undo, LinearLayout.LayoutParams(-2, dp(34f)))
            }
            col.addView(r)
            col.addView(UiKit.divider(act))
        }
        val sv = ScrollView(act)
        sv.addView(col)
        val b = AlertDialog.Builder(act).setTitle(tr("History")).setView(sv).setPositiveButton(tr("Close"), null)
        if (all.isNotEmpty()) {
            b.setNeutralButton(tr("Undo last batch")) { _, _ ->
                val batch = all[0].batch
                val undone = all.count { it.batch == batch && !it.undone && journal.undo(it) == null }
                Toast.makeText(act, undone.toString() + " " + tr("undone"), Toast.LENGTH_LONG).show()
                load()
            }
        }
        b.show()
    }

    private companion object {
        const val PREFS = "jellyarr_organize"
        const val K_ENGINE = "engine" // managers | direct
        const val K_CONFLICT = "conflict" // SKIP | REPLACE | KEEP_BOTH
        const val K_SOURCE = "extra_source"
        const val MIN_VIDEO_BYTES = 20L * 1024 * 1024
        val VIDEO = Regex("(?i).+\\.(mkv|mp4|avi|mov|webm|m4v|ts|m2ts|wmv|mpg|mpeg)$")
        val SAMPLE = Regex("(?:.*[^a-z])?sample(?:[^a-z].*)?")
    }
}
