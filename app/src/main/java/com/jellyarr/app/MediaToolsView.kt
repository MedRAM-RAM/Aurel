package com.jellyarr.app

import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.services.RadarrApi
import com.jellyarr.app.services.SonarrApi
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Media tab "File management": the file handling options of Radarr and Sonarr in one place.
 *
 *  - how imported files are named / renamed / hard-linked / cleaned up (Radarr and Sonarr media management
 *    and naming settings, edited through their own APIs),
 *  - Organize: rename every existing file to the current naming format,
 *  - Import files from a folder with Move or Copy (Radarr / Sonarr "Manual Import").
 *
 * Everything is delegated to the two services, so the result is exactly what their own web UIs would do.
 * Network calls run off the UI thread; a service that is not installed is hidden and one that is not running
 * shows a hint instead of failing.
 */
class MediaToolsView(private val act: Activity) {

    private val root: LinearLayout = UiKit.column(act)
    private val bg = Executors.newSingleThreadExecutor()
    private val panels = ArrayList<Panel>()
    private var lastLoad = 0L

    init {
        root.setPadding(0, dp(12f), 0, 0)
        panels.add(Panel(RadarrArr()))
        panels.add(Panel(SonarrArr()))
        for (p in panels) root.addView(p.card)
    }

    val view: View get() = root

    /** Reloads the settings of every installed service (at most every 20 s unless forced). */
    fun refresh(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastLoad < 20000) return
        lastLoad = now
        for (p in panels) p.reload()
    }

    // ------------------------------------------------------------------ service adapters

    private class Field(val naming: Boolean, val key: String, val label: String, val hint: String, val bool: Boolean)

    /** What the panel needs from Radarr / Sonarr. All methods block: call them off the UI thread. */
    private interface Arr {
        fun id(): String
        fun title(): String
        fun defaultImportFolder(): String
        fun fields(): List<Field>
        fun mediaManagement(): JSONObject
        fun saveMediaManagement(o: JSONObject)
        fun naming(): JSONObject
        fun saveNaming(o: JSONObject)
        fun candidates(folder: String): JSONArray
        fun doImport(files: JSONArray, mode: String)
        fun organize(): Int
        fun rescanAll()

        /** Turns one manual-import candidate into the command's file entry, or null when it cannot be imported. */
        fun toFile(candidate: JSONObject): JSONObject?
    }

    private fun hasPermanentRejection(c: JSONObject): Boolean {
        val rej = c.optJSONArray("rejections") ?: return false
        for (i in 0 until rej.length()) {
            val r = rej.optJSONObject(i)
            if (r != null && "permanent".equals(r.optString("type", "permanent"), ignoreCase = true)) return true
        }
        return false
    }

    private fun copyKey(from: JSONObject, to: JSONObject, key: String) {
        if (from.has(key) && !from.isNull(key)) to.put(key, from.get(key))
    }

    private fun downloadsDir(): String = MediaStorageManager.getInstance(act).downloadsDir.absolutePath

    private inner class RadarrArr : Arr {
        override fun id() = "radarr"
        override fun title() = "Radarr · Movies"
        override fun defaultImportFolder() = downloadsDir()
        override fun fields() = listOf(
            Field(true, "renameMovies", "Rename movies on import", "Use the naming format below", true),
            Field(true, "replaceIllegalCharacters", "Replace illegal characters", "Needed for FAT / exFAT storage", true),
            Field(false, "copyUsingHardlinks", "Hardlink instead of copy", "Not supported on shared phone storage", true),
            Field(false, "deleteEmptyFolders", "Delete empty folders", "After a movie is moved out", true),
            Field(false, "importExtraFiles", "Import extra files", "Subtitles and other files next to the movie", true),
            Field(true, "standardMovieFormat", "File name format", "{Movie Title} ({Release Year})", false),
            Field(true, "movieFolderFormat", "Folder name format", "{Movie Title} ({Release Year})", false),
        )
        override fun mediaManagement(): JSONObject = RadarrApi.get(act).mediaManagementConfig()
        override fun saveMediaManagement(o: JSONObject) = RadarrApi.get(act).saveMediaManagementConfig(o)
        override fun naming(): JSONObject = RadarrApi.get(act).namingConfig()
        override fun saveNaming(o: JSONObject) = RadarrApi.get(act).saveNamingConfig(o)
        override fun candidates(folder: String): JSONArray = RadarrApi.get(act).manualImportCandidates(folder)
        override fun doImport(files: JSONArray, mode: String) { RadarrApi.get(act).manualImport(files, mode) }
        override fun organize(): Int = RadarrApi.get(act).renameAllMovies()
        override fun rescanAll() { RadarrApi.get(act).simpleCommand("RescanMovie") }
        override fun toFile(candidate: JSONObject): JSONObject? = try {
            val movie = candidate.optJSONObject("movie")
            val path = candidate.optString("path", "")
            if (movie == null || path.isEmpty() || hasPermanentRejection(candidate)) null
            else JSONObject().also { f ->
                f.put("path", path)
                f.put("movieId", movie.optInt("id"))
                for (k in arrayOf("quality", "languages", "releaseGroup", "indexerFlags", "downloadId")) copyKey(candidate, f, k)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private inner class SonarrArr : Arr {
        override fun id() = "sonarr"
        override fun title() = "Sonarr · TV Shows"
        override fun defaultImportFolder() = downloadsDir()
        override fun fields() = listOf(
            Field(true, "renameEpisodes", "Rename episodes on import", "Use the naming format below", true),
            Field(true, "replaceIllegalCharacters", "Replace illegal characters", "Needed for FAT / exFAT storage", true),
            Field(false, "copyUsingHardlinks", "Hardlink instead of copy", "Not supported on shared phone storage", true),
            Field(false, "deleteEmptyFolders", "Delete empty folders", "After an episode is moved out", true),
            Field(false, "importExtraFiles", "Import extra files", "Subtitles and other files next to the episode", true),
            Field(true, "standardEpisodeFormat", "Episode file format", "{Series Title} - S{season:00}E{episode:00}", false),
            Field(true, "seasonFolderFormat", "Season folder format", "Season {season}", false),
            Field(true, "seriesFolderFormat", "Series folder format", "{Series Title}", false),
        )
        override fun mediaManagement(): JSONObject = SonarrApi.get(act).mediaManagementConfig()
        override fun saveMediaManagement(o: JSONObject) = SonarrApi.get(act).saveMediaManagementConfig(o)
        override fun naming(): JSONObject = SonarrApi.get(act).namingConfig()
        override fun saveNaming(o: JSONObject) = SonarrApi.get(act).saveNamingConfig(o)
        override fun candidates(folder: String): JSONArray = SonarrApi.get(act).manualImportCandidates(folder)
        override fun doImport(files: JSONArray, mode: String) { SonarrApi.get(act).manualImport(files, mode) }
        override fun organize(): Int = SonarrApi.get(act).renameAllSeries()
        override fun rescanAll() { SonarrApi.get(act).simpleCommand("RescanSeries") }
        override fun toFile(candidate: JSONObject): JSONObject? = try {
            val series = candidate.optJSONObject("series")
            val eps = candidate.optJSONArray("episodes")
            val path = candidate.optString("path", "")
            if (series == null || eps == null || eps.length() == 0 || path.isEmpty() || hasPermanentRejection(candidate)) null
            else {
                val epIds = JSONArray()
                for (i in 0 until eps.length()) eps.optJSONObject(i)?.let { epIds.put(it.optInt("id")) }
                JSONObject().also { f ->
                    f.put("path", path)
                    f.put("seriesId", series.optInt("id"))
                    f.put("episodeIds", epIds)
                    for (k in arrayOf("quality", "languages", "releaseGroup", "releaseType", "downloadId")) copyKey(candidate, f, k)
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    // ------------------------------------------------------------------ one service card

    private inner class Panel(val arr: Arr) {
        val card: LinearLayout = UiKit.card(act)
        val body: LinearLayout = UiKit.column(act)
        val stateBadge: TextView
        val inputs = LinkedHashMap<Field, View>()
        var mmCfg: JSONObject? = null
        var namingCfg: JSONObject? = null
        var saveBtn: Button? = null
        var gen = 0

        init {
            val head = UiKit.row(act)
            head.addView(UiKit.overline(act, I18n.tr(arr.title())), LinearLayout.LayoutParams(0, -2, 1.0f))
            stateBadge = UiKit.caption(act, "")
            head.addView(stateBadge)
            card.addView(head)
            card.addView(body, LinearLayout.LayoutParams(-1, -2))
            card.visibility = View.GONE
            reload()
        }

        private fun service() = try { MediaServiceManager.getInstance(act).getService(arr.id()) } catch (_: Throwable) { null }
        private fun installed(): Boolean = try { service()?.isInstalled() == true } catch (_: Throwable) { false }
        private fun running(): Boolean = try { service()?.isRunning() == true } catch (_: Throwable) { false }

        fun reload() {
            if (!installed()) {
                card.visibility = View.GONE
                return
            }
            card.visibility = View.VISIBLE
            val my = ++gen
            body.removeAllViews()
            if (!running()) {
                stateBadge.text = I18n.tr("Stopped")
                stateBadge.setTextColor(AppTheme.textMuted())
                body.addView(UiKit.caption(act, I18n.tr("Start the service from Home to manage its files.")))
                return
            }
            stateBadge.text = I18n.tr("Running")
            stateBadge.setTextColor(AppTheme.success())
            body.addView(UiKit.loading(act, I18n.tr("Loading settings…")))
            try {
                bg.execute {
                    var mm: JSONObject? = null
                    var nm: JSONObject? = null
                    var err: String? = null
                    try {
                        mm = arr.mediaManagement()
                        nm = arr.naming()
                    } catch (t: Throwable) {
                        err = t.message ?: t.javaClass.simpleName
                    }
                    act.runOnUiThread {
                        if (act.isFinishing || act.isDestroyed || my != gen) return@runOnUiThread
                        render(mm, nm, err)
                    }
                }
            } catch (_: RejectedExecutionException) {
                // shutting down
            }
        }

        private fun render(mm: JSONObject?, nm: JSONObject?, err: String?) {
            body.removeAllViews()
            inputs.clear()
            if (err != null || mm == null || nm == null) {
                body.addView(UiKit.error(act, I18n.tr("Could not load settings"), err ?: "", I18n.tr("Retry")) { reload() })
                return
            }
            mmCfg = mm
            namingCfg = nm

            val sec = UiKit.caption(act, I18n.tr("How files are handled"))
            sec.setPadding(0, dp(8f), 0, dp(2f))
            body.addView(sec)
            for (f in arr.fields()) {
                val src = if (f.naming) nm else mm
                if (!src.has(f.key)) continue
                body.addView(if (f.bool) boolRow(f, src.optBoolean(f.key)) else textRow(f, src.optString(f.key, "")))
            }

            val save = UiKit.primary(act, I18n.tr("Save")) { save() }
            saveBtn = save
            val organize = UiKit.outline(act, I18n.tr("Organize files")) { confirmOrganize() }
            body.addView(UiKit.buttonRow(act, save, organize))
            val importBtn = UiKit.tonal(act, I18n.tr("Import files…")) { showImportDialog() }
            val rescan = UiKit.outline(act, I18n.tr("Rescan folders")) { runAction(I18n.tr("Rescan started")) { arr.rescanAll() } }
            body.addView(UiKit.buttonRow(act, importBtn, rescan))
        }

        private fun boolRow(f: Field, value: Boolean): View {
            val row = UiKit.row(act)
            row.setPadding(0, dp(8f), 0, dp(8f))
            val col = UiKit.column(act)
            col.addView(UiKit.text(act, I18n.tr(f.label), 14f, AppTheme.text(), UiKit.MEDIUM))
            col.addView(UiKit.caption(act, I18n.tr(f.hint)))
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1.0f))
            val sw = UiStyle.newSwitch(act)
            sw.isChecked = value
            row.addView(sw)
            inputs[f] = sw
            return row
        }

        private fun textRow(f: Field, value: String): View {
            val col = UiKit.column(act)
            col.setPadding(0, dp(8f), 0, dp(4f))
            col.addView(UiKit.text(act, I18n.tr(f.label), 14f, AppTheme.text(), UiKit.MEDIUM))
            val e = UiKit.input(act, f.hint)
            e.setText(value)
            col.addView(e, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(4f) })
            inputs[f] = e
            return col
        }

        private fun save() {
            val mm = mmCfg ?: return
            val nm = namingCfg ?: return
            val mmBefore = mm.toString()
            val nmBefore = nm.toString()
            try {
                for ((f, v) in inputs) {
                    val dst = if (f.naming) nm else mm
                    if (f.bool) dst.put(f.key, (v as Switch).isChecked)
                    else dst.put(f.key, (v as EditText).text.toString().trim())
                }
            } catch (t: Throwable) {
                toast(t.message.toString())
                return
            }
            val mmChanged = mm.toString() != mmBefore
            val nmChanged = nm.toString() != nmBefore
            if (!mmChanged && !nmChanged) {
                toast(I18n.tr("Nothing changed"))
                return
            }
            runAction(I18n.tr("Saved")) {
                if (mmChanged) arr.saveMediaManagement(mm)
                if (nmChanged) arr.saveNaming(nm)
            }
        }

        private fun confirmOrganize() {
            AlertDialog.Builder(act)
                .setTitle(I18n.tr("Organize files"))
                .setMessage(I18n.tr("Rename every existing file and folder to the current naming format? Files stay where they are; only their names change."))
                .setPositiveButton(I18n.tr("Organize")) { _, _ ->
                    runAction(null) {
                        val n = arr.organize()
                        act.runOnUiThread { toast(if (n == 0) I18n.tr("No files to rename") else I18n.tr("Renaming started for ") + n) }
                    }
                }
                .setNegativeButton(I18n.tr("Cancel"), null)
                .show()
        }

        // ---- manual import (Move / Copy)

        private fun showImportDialog() {
            val box = UiKit.column(act)
            box.setPadding(dp(20f), dp(8f), dp(20f), 0)
            box.addView(UiKit.caption(act, I18n.tr("Folder to import from (video files are matched to your library)")))
            val path = UiKit.input(act, arr.defaultImportFolder())
            path.setText(arr.defaultImportFolder())
            box.addView(path, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(6f) })
            val mode = RadioGroup(act)
            val move = RadioButton(act)
            move.text = I18n.tr("Move (the original is removed)")
            move.setTextColor(AppTheme.text())
            move.id = View.generateViewId()
            val copy = RadioButton(act)
            copy.text = I18n.tr("Copy (the original stays)")
            copy.setTextColor(AppTheme.text())
            copy.id = View.generateViewId()
            mode.addView(move)
            mode.addView(copy)
            mode.check(move.id)
            box.addView(mode, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(10f) })
            AlertDialog.Builder(act)
                .setTitle(I18n.tr("Import files"))
                .setView(box)
                .setPositiveButton(I18n.tr("Scan")) { _, _ -> scan(path.text.toString().trim(), if (copy.isChecked) "copy" else "move") }
                .setNegativeButton(I18n.tr("Cancel"), null)
                .show()
        }

        private fun scan(folder: String, mode: String) {
            if (folder.isEmpty()) return
            toast(I18n.tr("Scanning…"))
            try {
                bg.execute {
                    val files = JSONArray()
                    var total = 0
                    var err: String? = null
                    try {
                        val cands = arr.candidates(folder)
                        total = cands.length()
                        for (i in 0 until cands.length()) {
                            val f = cands.optJSONObject(i)?.let { arr.toFile(it) }
                            if (f != null) files.put(f)
                        }
                    } catch (t: Throwable) {
                        err = t.message ?: t.javaClass.simpleName
                    }
                    val ft = total
                    act.runOnUiThread {
                        if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                        if (err != null) {
                            toast(err)
                            return@runOnUiThread
                        }
                        if (files.length() == 0) {
                            toast(if (ft == 0) I18n.tr("No video files found in that folder") else I18n.tr("Nothing could be matched to your library"))
                            return@runOnUiThread
                        }
                        confirmImport(files, ft, mode)
                    }
                }
            } catch (_: RejectedExecutionException) {
                // shutting down
            }
        }

        private fun confirmImport(files: JSONArray, total: Int, mode: String) {
            val move = "move" == mode
            val msg = files.length().toString() + " / " + total + " " + I18n.tr("files matched your library.") +
                if (total > files.length()) "\n" + I18n.tr("The rest are skipped.") else ""
            AlertDialog.Builder(act)
                .setTitle(I18n.tr(if (move) "Move files" else "Copy files"))
                .setMessage(msg)
                .setPositiveButton(I18n.tr(if (move) "Move" else "Copy")) { _, _ -> runAction(I18n.tr("Import started")) { arr.doImport(files, mode) } }
                .setNegativeButton(I18n.tr("Cancel"), null)
                .show()
        }

        private fun runAction(okMessage: String?, call: () -> Unit) {
            try {
                bg.execute {
                    var err: String? = null
                    try {
                        call()
                    } catch (t: Throwable) {
                        err = t.message ?: t.javaClass.simpleName
                    }
                    act.runOnUiThread {
                        if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                        if (err != null) toast(err) else if (okMessage != null) toast(okMessage)
                    }
                }
            } catch (_: RejectedExecutionException) {
                // shutting down
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun toast(s: String?) {
        if (s == null || act.isFinishing || act.isDestroyed) return
        Toast.makeText(act, s, Toast.LENGTH_LONG).show()
    }

    private fun dp(v: Float): Int = UiKit.dp(act, v)
}
