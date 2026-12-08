package com.jellyarr.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import com.jellyarr.app.permissions.AppPermissionManager
import com.jellyarr.app.services.JellyfinLibraryClient
import com.jellyarr.app.services.RadarrApi
import com.jellyarr.app.services.SonarrApi
import com.jellyarr.app.storage.MediaMover
import com.jellyarr.app.util.Fmt
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Media storage: the Movies and TV libraries exactly as Jellyfin sees them.
 *
 *  - Every drive (internal storage, SD card, USB) with its free space.
 *  - Every Jellyfin movie / TV library with each of its folders: size, file count, drive, and whether Radarr or
 *    Sonarr save into it.
 *  - Problems found automatically: missing or unreadable folders, and Radarr / Sonarr folders that no Jellyfin
 *    library shows (one tap adds them).
 *  - Move a library folder to another folder or drive. Files are moved safely (see [MediaMover]) and
 *    Jellyfin, Radarr and Sonarr are pointed to the new place afterwards.
 *  - Add a folder to a library, remove one (files stay), create a missing Movies / TV library.
 *
 * Network and disk work runs off the UI thread. Used in the Media tab and in [JellyfinStorageActivity].
 */
class MediaLibrariesView(private val act: Activity) {

    // ------------------------------------------------------------------ model

    private class Drive(val name: String, val root: String, val total: Long, val free: Long, val removable: Boolean)

    private class Loc(val library: String, val type: String, val path: String) {
        var bytes = 0L
        var files = 0L
        var truncated = false
        var missing = false
        var noAccess = false
        var drive: Drive? = null
        var radarr = false
        var sonarr = false
    }

    private class Lib(val name: String, val type: String) {
        val locs = ArrayList<Loc>()
    }

    /** A Radarr / Sonarr root folder that no Jellyfin library of the right type shows. */
    private class Orphan(val service: String, val type: String, val path: String)

    private class Snapshot {
        val drives = ArrayList<Drive>()
        val libs = ArrayList<Lib>()
        val orphans = ArrayList<Orphan>()
        var jellyfinError: String? = null
        var radarrUp = false
        var sonarrUp = false
    }

    private val root: LinearLayout = UiKit.card(act)
    private val body: LinearLayout
    private val refreshBtn: Button
    private val bg = Executors.newSingleThreadExecutor()
    private var loading = false
    private var lastLoad = 0L
    private var snap: Snapshot? = null

    val view: View get() = root

    init {
        val head = UiKit.row(act)
        head.addView(UiKit.overline(act, I18n.tr("Media storage")), LinearLayout.LayoutParams(0, -2, 1f))
        refreshBtn = UiKit.outline(act, I18n.tr("Refresh")) { refresh(true) }
        refreshBtn.textSize = 12.5f
        refreshBtn.setPadding(dp(12), 0, dp(12), 0)
        head.addView(refreshBtn, LinearLayout.LayoutParams(-2, dp(32)))
        root.addView(head)
        body = UiKit.column(act)
        root.addView(body, LinearLayout.LayoutParams(-1, -2))
        body.addView(UiKit.loading(act, I18n.tr("Reading libraries…")))
    }

    /** Reloads drives, libraries and folder sizes (at most every 30 s unless forced). */
    fun refresh(force: Boolean) {
        val now = System.currentTimeMillis()
        if (loading || (!force && snap != null && now - lastLoad < 30000)) return
        loading = true
        refreshBtn.isEnabled = false
        refreshBtn.alpha = 0.5f
        if (snap == null) {
            body.removeAllViews()
            body.addView(UiKit.loading(act, I18n.tr("Reading libraries…")))
        }
        try {
            bg.execute {
                val s = load()
                act.runOnUiThread {
                    loading = false
                    refreshBtn.isEnabled = true
                    refreshBtn.alpha = 1f
                    if (dead()) return@runOnUiThread
                    lastLoad = System.currentTimeMillis()
                    snap = s
                    render(s)
                }
            }
        } catch (e: RejectedExecutionException) {
            loading = false
        }
    }

    private fun dead() = act.isFinishing || act.isDestroyed

    // ------------------------------------------------------------------ loading (background)

    private fun rootPaths(a: org.json.JSONArray): List<String> =
        (0 until a.length()).map { trim(a.optJSONObject(it)?.optString("path", "")) }

    private fun load(): Snapshot {
        val s = Snapshot()
        try {
            for (d in StorageDriveHelper.getMountedDrives(act)) {
                val name = if (d.isPrimary) I18n.tr("Internal storage")
                else if (d.name.isNullOrEmpty()) d.rootPath else d.name
                s.drives.add(Drive(name, trim(d.rootPath), d.totalBytes, d.freeBytes, d.isRemovable))
            }
        } catch (ignored: Throwable) {
            // shown as "no drives"
        }

        var radarrRoots: List<String> = emptyList()
        var sonarrRoots: List<String> = emptyList()
        try {
            if (RadarrApi.isPortOpen()) {
                radarrRoots = rootPaths(RadarrApi.get(act).rootFolders())
                s.radarrUp = true
            }
        } catch (ignored: Throwable) {
            // Radarr not available
        }
        try {
            sonarrRoots = rootPaths(SonarrApi.get(act).rootFolders())
            s.sonarrUp = true
        } catch (ignored: Throwable) {
            // Sonarr not available
        }

        try {
            val vf = JellyfinLibraryClient.virtualFolders(act)
            for (i in 0 until vf.length()) {
                val o = vf.optJSONObject(i) ?: continue
                val type = o.optString("CollectionType", "").lowercase(Locale.ROOT)
                if (MOVIES != type && TV != type) continue
                val lib = Lib(o.optString("Name", ""), type)
                val locs = o.optJSONArray("Locations")
                for (j in 0 until (locs?.length() ?: 0)) {
                    val l = Loc(lib.name, type, trim(locs!!.optString(j)))
                    val dir = File(l.path)
                    if (!dir.isDirectory) {
                        l.missing = true
                    } else if (dir.listFiles() == null) {
                        l.noAccess = true
                    } else {
                        val st = MediaMover.measure(dir, MAX_COUNT)
                        l.bytes = st.bytes
                        l.files = st.files
                        l.truncated = st.truncated
                    }
                    l.drive = driveOf(s.drives, l.path)
                    l.radarr = MOVIES == type && radarrRoots.contains(l.path)
                    l.sonarr = TV == type && sonarrRoots.contains(l.path)
                    lib.locs.add(l)
                }
                s.libs.add(lib)
            }
        } catch (t: Throwable) {
            s.jellyfinError = t.message ?: t.javaClass.simpleName
        }

        if (s.jellyfinError == null) {
            for (r in radarrRoots) if (r.isNotEmpty() && !shownBy(s, MOVIES, r)) s.orphans.add(Orphan("Radarr", MOVIES, r))
            for (r in sonarrRoots) if (r.isNotEmpty() && !shownBy(s, TV, r)) s.orphans.add(Orphan("Sonarr", TV, r))
        }
        return s
    }

    /** True when a library of [type] contains [path] (or a parent of it). */
    private fun shownBy(s: Snapshot, type: String, path: String): Boolean {
        for (lib in s.libs) {
            if (lib.type != type) continue
            for (l in lib.locs) if (path == l.path || path.startsWith(l.path + "/")) return true
        }
        return false
    }

    private fun driveOf(drives: List<Drive>, path: String): Drive? {
        var best: Drive? = null
        for (d in drives) {
            if ((path == d.root || path.startsWith(d.root + "/")) && (best == null || d.root.length > best.root.length)) best = d
        }
        return best
    }

    // ------------------------------------------------------------------ rendering

    private fun render(s: Snapshot) {
        body.removeAllViews()

        val perm = try { AppPermissionManager.isStorageGranted(act) } catch (ignored: Throwable) { true }
        if (!perm) {
            body.addView(UiKit.error(act, I18n.tr("Storage access is off"),
                I18n.tr("Jellyarr needs All files access to measure and move media."),
                I18n.tr("Allow Access")) {
                try { AppPermissionManager.requestStorage(act) } catch (t: Throwable) { toast(t.message.toString()) }
            })
        }

        for (d in s.drives) {
            val row = UiKit.column(act)
            row.setPadding(0, dp(10), 0, dp(4))
            val line = UiKit.row(act)
            line.addView(UiKit.text(act, d.name, 14f, AppTheme.text(), UiKit.MEDIUM), LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(UiKit.caption(act, tf("{0} free of {1}", fmt(d.free), fmt(d.total))))
            row.addView(line)
            val used = if (d.total > 0) maxOf(0L, minOf(100L, 100 * (d.total - d.free) / d.total)).toInt() else 0
            row.addView(UiKit.progress(act, used, if (used >= 95) AppTheme.danger() else if (used >= 85) AppTheme.warning() else AppTheme.accent()))
            body.addView(row)
        }

        if (s.jellyfinError != null) {
            val t = UiKit.caption(act, I18n.tr("Start Jellyfin to see its libraries.") + "\n" + s.jellyfinError)
            t.setTextColor(AppTheme.warning())
            t.setPadding(0, dp(12), 0, 0)
            body.addView(t)
            return
        }

        renderCategory(s, MOVIES, I18n.tr("Movies"))
        renderCategory(s, TV, I18n.tr("TV Shows"))
    }

    private fun renderCategory(s: Snapshot, type: String, title: String) {
        val h = UiKit.subtitle(act, title)
        h.setPadding(0, dp(18), 0, dp(2))
        body.addView(h)

        val libs = s.libs.filter { it.type == type }
        val total = libs.sumOf { l -> l.locs.sumOf { it.bytes } }
        if (libs.isEmpty()) {
            body.addView(UiKit.caption(act, I18n.tr("No Jellyfin library of this type yet.")))
            val def = defaultFolder(type, null)
            body.addView(UiKit.buttonRow(act, UiKit.tonal(act, I18n.tr(if (MOVIES == type) "Create Movies library" else "Create TV library")) {
                confirmCreateLibrary(type, def)
            }))
        } else {
            body.addView(UiKit.caption(act, tf("{0} in {1} libraries", fmt(total), libs.size)))
        }

        for (lib in libs) {
            val libHead = UiKit.row(act)
            libHead.setPadding(0, dp(12), 0, dp(2))
            libHead.addView(UiKit.text(act, lib.name, 15f, AppTheme.text(), UiKit.BOLD), LinearLayout.LayoutParams(0, -2, 1f))
            val add = UiKit.outline(act, I18n.tr("Add folder")) { showAddFolderDialog(lib) }
            add.textSize = 12f
            add.setPadding(dp(10), 0, dp(10), 0)
            libHead.addView(add, LinearLayout.LayoutParams(-2, dp(30)))
            body.addView(libHead)
            if (lib.locs.isEmpty()) body.addView(UiKit.caption(act, I18n.tr("This library has no folder.")))
            for (l in lib.locs) body.addView(locRow(lib, l))
        }

        for (o in s.orphans) {
            if (o.type != type) continue
            val warn = UiKit.inset(act)
            warn.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
            val t = UiKit.caption(act, tf("{0} saves into {1}, but no Jellyfin library shows this folder.", o.service, o.path))
            t.setTextColor(AppTheme.warning())
            warn.addView(t)
            val target = libs.firstOrNull()
            val label = if (target == null) I18n.tr(if (MOVIES == type) "Create Movies library" else "Create TV library")
            else tf("Add to {0}", target.name)
            warn.addView(UiKit.buttonRow(act, UiKit.tonal(act, label) {
                if (target == null) confirmCreateLibrary(type, o.path)
                else libraryCall(I18n.tr("Folder added")) {
                    JellyfinLibraryClient.addLibraryPath(act, target.name, o.path)
                    JellyfinLibraryClient.refreshLibraries(act)
                }
            }))
            body.addView(warn)
        }
    }

    private fun locRow(lib: Lib, l: Loc): View {
        val row = UiKit.column(act)
        row.setPadding(dp(8), dp(10), dp(8), dp(10))
        row.background = UiKit.rowRipple(act)
        row.isClickable = true
        row.isFocusable = true

        val path = UiKit.mono(act, l.path)
        path.textSize = 12f
        row.addView(path)

        val meta = StringBuilder()
        var color = AppTheme.textMuted()
        if (l.missing) {
            meta.append(I18n.tr("Folder missing"))
            color = AppTheme.danger()
        } else if (l.noAccess) {
            meta.append(I18n.tr("No access"))
            color = AppTheme.warning()
        } else {
            meta.append(fmt(l.bytes)).append(" · ")
                .append(if (l.truncated) "$MAX_COUNT+" else l.files.toString()).append(' ').append(I18n.tr("files"))
        }
        l.drive?.let { meta.append(" · ").append(it.name) }
        if (l.radarr) meta.append(" · Radarr")
        if (l.sonarr) meta.append(" · Sonarr")
        val m = UiKit.caption(act, meta.toString())
        m.setTextColor(color)
        m.setPadding(0, dp(3), 0, 0)
        row.addView(m)

        snap?.takeIf { it.libs.isNotEmpty() }?.let { sn ->
            val max = maxOf(1L, sn.libs.maxOf { x -> x.locs.maxOfOrNull { it.bytes } ?: 0L })
            row.addView(UiKit.progress(act, (100 * l.bytes / max).toInt(), AppTheme.accent()))
        }

        val move = UiKit.tonal(act, I18n.tr("Move…")) { showMoveDialog(l) }
        move.isEnabled = !l.missing && !l.noAccess
        move.alpha = if (move.isEnabled) 1f else 0.5f
        val more = UiKit.outline(act, I18n.tr("More")) { showLocMenu(lib, l) }
        row.addView(UiKit.buttonRow(act, move, more))
        row.setOnClickListener { copy(l.path) }
        return row
    }

    // ------------------------------------------------------------------ library actions

    private fun libraryCall(ok: String, call: () -> Unit) {
        try {
            bg.execute {
                var err: String? = null
                try {
                    call()
                } catch (t: Throwable) {
                    err = t.message ?: t.javaClass.simpleName
                }
                act.runOnUiThread {
                    if (dead()) return@runOnUiThread
                    toast(err ?: ok)
                    refresh(true)
                }
            }
        } catch (ignored: RejectedExecutionException) {
            // shutting down
        }
    }

    private fun confirmCreateLibrary(type: String, folder: String) {
        val name = I18n.tr(if (MOVIES == type) "Movies" else "TV Shows")
        AlertDialog.Builder(act)
            .setTitle(I18n.tr("Create library"))
            .setMessage(tf("Create the Jellyfin library \"{0}\" for:\n{1}", name, folder))
            .setPositiveButton(I18n.tr("Create")) { _, _ ->
                libraryCall(I18n.tr("Library created")) {
                    val f = File(folder)
                    if (!f.isDirectory) f.mkdirs()
                    JellyfinLibraryClient.createLibrary(act, name, type, folder)
                }
            }
            .setNegativeButton(I18n.tr("Cancel"), null)
            .show()
    }

    private fun showAddFolderDialog(lib: Lib) {
        val box = dialogBox()
        box.addView(UiKit.caption(act, I18n.tr("Folder to add to this library")))
        val input = UiKit.input(act, defaultFolder(lib.type, null))
        input.setText(defaultFolder(lib.type, null))
        box.addView(input, topMargin(6))
        AlertDialog.Builder(act)
            .setTitle(lib.name)
            .setView(box)
            .setPositiveButton(I18n.tr("Add")) { _, _ ->
                val p = trim(input.text.toString())
                if (p.isEmpty()) return@setPositiveButton
                libraryCall(I18n.tr("Folder added")) {
                    val f = File(p)
                    if (!f.isDirectory && !f.mkdirs()) throw Exception(I18n.tr("Cannot create the folder"))
                    JellyfinLibraryClient.addLibraryPath(act, lib.name, p)
                    JellyfinLibraryClient.refreshLibraries(act)
                }
            }
            .setNegativeButton(I18n.tr("Cancel"), null)
            .show()
    }

    private fun showLocMenu(lib: Lib, l: Loc) {
        val items = arrayOf(I18n.tr("Copy path"), I18n.tr("Remove from library (files stay)"))
        AlertDialog.Builder(act)
            .setTitle(l.path)
            .setItems(items) { _, which ->
                if (which == 0) {
                    copy(l.path)
                } else {
                    AlertDialog.Builder(act)
                        .setTitle(I18n.tr("Remove from library"))
                        .setMessage(tf("Jellyfin stops showing this folder in \"{0}\". The files are not deleted.", lib.name))
                        .setPositiveButton(I18n.tr("Remove")) { _, _ ->
                            libraryCall(I18n.tr("Folder removed")) {
                                JellyfinLibraryClient.removeLibraryPath(act, lib.name, l.path)
                                JellyfinLibraryClient.refreshLibraries(act)
                            }
                        }
                        .setNegativeButton(I18n.tr("Cancel"), null)
                        .show()
                }
            }
            .show()
    }

    /** {drive}/JellyarrMedia/Movies or /TV; the internal drive when [drive] is null. */
    private fun defaultFolder(type: String, drive: Drive?): String {
        val sub = if (MOVIES == type) MediaStorageManager.SUB_MOVIES else MediaStorageManager.SUB_TV
        if (drive == null) {
            val m = MediaStorageManager.getInstance(act)
            return trim((if (MOVIES == type) m.moviesDir else m.tvDir).absolutePath)
        }
        return drive.root + "/JellyarrMedia/" + sub
    }

    // ------------------------------------------------------------------ move

    private fun showMoveDialog(src: Loc) {
        val s = snap ?: return
        val dests = ArrayList<String>()
        val labels = ArrayList<String>()
        for (lib in s.libs) {
            if (lib.type != src.type) continue
            for (l in lib.locs) {
                if (l.path == src.path || l.missing || dests.contains(l.path)) continue
                dests.add(l.path)
                labels.add(lib.name + " · " + l.path)
            }
        }
        for (d in s.drives) {
            val p = defaultFolder(src.type, d)
            if (p == src.path || dests.contains(p)) continue
            dests.add(p)
            labels.add(d.name + " · " + p)
        }

        val box = dialogBox()
        box.addView(UiKit.caption(act, tf("Move {0} ({1}) to:", src.path, fmt(src.bytes))))
        val group = RadioGroup(act)
        val buttons = ArrayList<RadioButton>()
        for (label in labels) {
            val rb = RadioButton(act)
            rb.text = label
            rb.setTextColor(AppTheme.text())
            rb.id = View.generateViewId()
            group.addView(rb)
            buttons.add(rb)
        }
        val other = RadioButton(act)
        other.text = I18n.tr("Another folder")
        other.setTextColor(AppTheme.text())
        other.id = View.generateViewId()
        group.addView(other)
        box.addView(group, topMargin(6))
        val custom = UiKit.input(act, "/storage/XXXX-XXXX/JellyarrMedia/" + (if (MOVIES == src.type) "Movies" else "TV"))
        custom.visibility = View.GONE
        box.addView(custom, topMargin(4))
        val info = UiKit.caption(act, "")
        info.setPadding(0, dp(8), 0, 0)
        box.addView(info)
        val update: CheckBox = UiStyle.newCheckBox(act)
        update.text = I18n.tr("Update Jellyfin, Radarr and Sonarr to the new folder")
        update.setTextColor(AppTheme.text())
        update.isChecked = true
        box.addView(update, topMargin(6))

        group.setOnCheckedChangeListener { _, id ->
            custom.visibility = if (id == other.id) View.VISIBLE else View.GONE
            info.text = spaceInfo(s, src, destOf(group, buttons, dests, other, custom))
        }
        group.check(if (buttons.isNotEmpty()) buttons[0].id else other.id)

        AlertDialog.Builder(act)
            .setTitle(I18n.tr("Move media"))
            .setView(box)
            .setPositiveButton(I18n.tr("Move")) { _, _ ->
                val dest = trim(destOf(group, buttons, dests, other, custom))
                if (dest.isEmpty()) return@setPositiveButton
                val problem = checkMove(s, src, dest)
                if (problem != null) {
                    AlertDialog.Builder(act).setTitle(I18n.tr("Cannot move")).setMessage(problem)
                        .setPositiveButton(I18n.tr("OK"), null).show()
                    return@setPositiveButton
                }
                runMove(src, dest, update.isChecked)
            }
            .setNegativeButton(I18n.tr("Cancel"), null)
            .show()
    }

    private fun destOf(g: RadioGroup, buttons: List<RadioButton>, dests: List<String>, other: RadioButton, custom: EditText): String {
        val id = g.checkedRadioButtonId
        if (id == other.id) return custom.text.toString()
        for (i in buttons.indices) if (buttons[i].id == id) return dests[i]
        return ""
    }

    private fun spaceInfo(s: Snapshot, src: Loc, dest: String): String {
        val dd = driveOf(s.drives, trim(dest)) ?: return ""
        if (src.drive != null && dd.root == src.drive!!.root) return I18n.tr("Same drive: the move is instant and needs no extra space.")
        return tf("Needs {0}; {1} free on {2}.", fmt(src.bytes), fmt(dd.free), dd.name)
    }

    private fun checkMove(s: Snapshot, src: Loc, dest: String): String? {
        if (!dest.startsWith("/")) return I18n.tr("Enter a full path starting with /")
        val sf = File(src.path)
        val df = File(dest)
        if (MediaMover.isInside(df, sf) || MediaMover.isInside(sf, df)) {
            return I18n.tr("The destination must not be inside the source folder (or the other way round).")
        }
        val dd = driveOf(s.drives, dest)
        val sameDrive = dd != null && src.drive != null && dd.root == src.drive!!.root
        if (!sameDrive && dd != null && dd.free < src.bytes + 200L * 1024 * 1024) {
            return tf("Not enough space on {0}: {1} needed, {2} free.", dd.name, fmt(src.bytes), fmt(dd.free))
        }
        return null
    }

    private fun runMove(src: Loc, dest: String, updateRefs: Boolean) {
        val box = dialogBox()
        val status = UiKit.body(act, I18n.tr("Preparing…"))
        box.addView(status)
        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 1000
        box.addView(bar, topMargin(10))
        val current = UiKit.caption(act, "")
        current.setPadding(0, dp(6), 0, 0)
        box.addView(current)
        val cancel = AtomicBoolean(false)
        val dlg = AlertDialog.Builder(act)
            .setTitle(I18n.tr("Moving media"))
            .setView(box)
            .setCancelable(false)
            .setNegativeButton(I18n.tr("Stop"), null)
            .create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE)?.let { stop ->
            stop.setOnClickListener {
                cancel.set(true)
                stop.isEnabled = false
                status.text = I18n.tr("Stopping after the current file…")
            }
        }

        var lastUi = 0L
        Thread({
            val r = MediaMover.move(File(src.path), File(dest), { fd, ft, bd, bt, name ->
                val now = System.currentTimeMillis()
                if (now - lastUi < 250 && fd < ft) return@move
                lastUi = now
                val pm = if (bt > 0) (1000 * bd / bt).toInt() else if (ft > 0) (1000 * fd / ft).toInt() else 0
                val line = "$fd / $ft · ${fmt(bd)} / ${fmt(bt)}"
                act.runOnUiThread {
                    if (dead() || cancel.get()) return@runOnUiThread
                    bar.progress = pm
                    status.text = line
                    current.text = name ?: ""
                }
            }, cancel)

            val report = StringBuilder()
            report.append(tf("{0} files moved ({1}).", r.filesMoved, fmt(r.bytesMoved)))
            if (r.filesSkippedIdentical > 0) report.append('\n').append(tf("{0} were already there.", r.filesSkippedIdentical))
            if (r.filesRenamed > 0) report.append('\n').append(tf("{0} kept with a new name to avoid overwriting.", r.filesRenamed))
            if (r.cancelled) {
                report.append("\n\n").append(I18n.tr("Stopped. Start the move again to finish; files already moved are skipped. Jellyfin, Radarr and Sonarr were not changed."))
            } else if (r.errors.isNotEmpty()) {
                report.append("\n\n").append(I18n.tr("Some files could not be moved. Jellyfin, Radarr and Sonarr were not changed; fix the problem and move again:"))
                for (i in 0 until minOf(5, r.errors.size)) report.append("\n• ").append(r.errors[i])
            } else if (updateRefs) {
                report.append("\n\n").append(updateReferences(src, dest))
            }
            act.runOnUiThread {
                if (dead()) return@runOnUiThread
                try { dlg.dismiss() } catch (ignored: Throwable) {}
                AlertDialog.Builder(act)
                    .setTitle(I18n.tr(if (r.ok()) "Move finished" else "Move incomplete"))
                    .setMessage(report.toString())
                    .setPositiveButton(I18n.tr("OK"), null)
                    .show()
                refresh(true)
            }
        }, "jellyarr-media-move").start()
    }

    /** Points Jellyfin, Radarr and Sonarr at [dest]. Runs on the move thread. Returns a readable summary. */
    private fun updateReferences(src: Loc, dest: String): String {
        val sb = StringBuilder()
        // Jellyfin: the library keeps its content, now from the new folder.
        try {
            val alreadyShown = snap?.libs?.any { lib -> lib.type == src.type && lib.locs.any { it.path == dest } } == true
            if (!alreadyShown) JellyfinLibraryClient.addLibraryPath(act, src.library, dest)
            JellyfinLibraryClient.removeLibraryPath(act, src.library, src.path)
            JellyfinLibraryClient.refreshLibraries(act)
            sb.append(I18n.tr("Jellyfin: library updated, scan started."))
        } catch (t: Throwable) {
            sb.append(I18n.tr("Jellyfin: not updated")).append(" (").append(t.message).append(')')
        }
        // Radarr / Sonarr: re-point the items stored under the old folder (files are already in place).
        if (MOVIES == src.type) {
            try {
                if (RadarrApi.isPortOpen()) {
                    val api = RadarrApi.get(act)
                    val n = api.repointRoot(src.path, dest)
                    api.simpleCommand("RescanMovie")
                    sb.append('\n').append(tf("Radarr: {0} movies updated.", n))
                }
            } catch (t: Throwable) {
                sb.append('\n').append(I18n.tr("Radarr: not updated")).append(" (").append(t.message).append(')')
            }
        } else {
            try {
                val api = SonarrApi.get(act)
                val n = api.repointRoot(src.path, dest)
                api.simpleCommand("RescanSeries")
                sb.append('\n').append(tf("Sonarr: {0} series updated.", n))
            } catch (t: Throwable) {
                if (!SonarrApi.isNotRunning(t)) {
                    sb.append('\n').append(I18n.tr("Sonarr: not updated")).append(" (").append(t.message).append(')')
                }
            }
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ helpers

    private fun dialogBox(): LinearLayout = UiKit.column(act).apply { setPadding(dp(20), dp(8), dp(20), 0) }

    private fun topMargin(dpv: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(dpv) }

    private fun toast(s: String?) {
        if (s == null || dead()) return
        Toast.makeText(act, s, Toast.LENGTH_LONG).show()
    }

    private fun copy(s: String) {
        try {
            val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            cm.setPrimaryClip(ClipData.newPlainText("path", s))
            toast(I18n.tr("Path copied"))
        } catch (ignored: Throwable) {
            // clipboard unavailable
        }
    }

    private fun tf(template: String, vararg args: Any?): String {
        var s = I18n.tr(template)
        for (i in args.indices) s = s.replace("{$i}", args[i].toString())
        return s
    }

    private fun dp(v: Int): Int = UiKit.dp(act, v.toFloat())

    private fun fmt(b: Long): String = Fmt.bytes(b)

    companion object {
        const val MOVIES = "movies"
        const val TV = "tvshows"
        private const val MAX_COUNT = 200000L

        fun trim(p: String?): String {
            if (p == null) return ""
            var t = p.trim()
            while (t.length > 1 && t.endsWith("/")) t = t.substring(0, t.length - 1)
            return t
        }
    }
}
