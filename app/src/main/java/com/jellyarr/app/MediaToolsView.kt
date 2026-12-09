package com.jellyarr.app

import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jellyarr.app.ui.design.Caption
import com.jellyarr.app.ui.design.Jx
import com.jellyarr.app.ui.design.JxCard
import com.jellyarr.app.ui.design.PillButton
import com.jellyarr.app.ui.design.PillStyle
import com.jellyarr.app.ui.design.tr
import com.jellyarr.app.ui.page.Block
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

    private val bg = Executors.newSingleThreadExecutor()
    private val panels = ArrayList<Panel>()
    private var lastLoad = 0L

    init {
        panels.add(Panel(RadarrArr()))
        panels.add(Panel(SonarrArr()))
    }

    /** The cards for the Media tab: one per installed service. */
    val block: Block get() = Block.Custom {
        Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            panels.forEach { it.Card() }
        }
    }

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

    private enum class Phase { HIDDEN, STOPPED, LOADING, FAILED, READY }

    private inner class Panel(val arr: Arr) {
        var phase by mutableStateOf(Phase.HIDDEN)
        var error by mutableStateOf("")
        val switches = LinkedHashMap<Field, MutableState<Boolean>>()
        val texts = LinkedHashMap<Field, MutableState<String>>()
        var shownFields by mutableStateOf<List<Field>>(emptyList())
        var mmCfg: JSONObject? = null
        var namingCfg: JSONObject? = null
        var gen = 0

        init {
            reload()
        }

        private fun service() = try { MediaServiceManager.getInstance(act).getService(arr.id()) } catch (_: Throwable) { null }
        private fun installed(): Boolean = try { service()?.isInstalled == true } catch (_: Throwable) { false }
        private fun running(): Boolean = try { service()?.isRunning == true } catch (_: Throwable) { false }

        fun reload() {
            if (!installed()) {
                phase = Phase.HIDDEN
                return
            }
            val my = ++gen
            if (!running()) {
                phase = Phase.STOPPED
                return
            }
            phase = Phase.LOADING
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
                        load(mm, nm, err)
                    }
                }
            } catch (_: RejectedExecutionException) {
                // shutting down
            }
        }

        private fun load(mm: JSONObject?, nm: JSONObject?, err: String?) {
            if (err != null || mm == null || nm == null) {
                error = err ?: ""
                phase = Phase.FAILED
                return
            }
            mmCfg = mm
            namingCfg = nm
            switches.clear()
            texts.clear()
            val fields = arr.fields().filter { (if (it.naming) nm else mm).has(it.key) }
            for (f in fields) {
                val src = if (f.naming) nm else mm
                if (f.bool) switches[f] = mutableStateOf(src.optBoolean(f.key)) else texts[f] = mutableStateOf(src.optString(f.key, ""))
            }
            shownFields = fields
            phase = Phase.READY
        }

        @Composable
        fun Card() {
            if (phase == Phase.HIDDEN) return
            val running = phase != Phase.STOPPED
            JxCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr(arr.title()), color = Jx.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Caption(tr(if (running) "Running" else "Stopped"), if (running) Jx.ok else Jx.muted)
                }
                when (phase) {
                    Phase.STOPPED -> Caption(tr("Start the service from Home to manage its files."), modifier = Modifier.padding(top = 6.dp))
                    Phase.LOADING -> Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Jx.accent)
                        Spacer(Modifier.width(10.dp))
                        Caption(tr("Loading settings…"))
                    }
                    Phase.FAILED -> Column(Modifier.padding(top = 8.dp)) {
                        Text(tr("Could not load settings"), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        if (error.isNotEmpty()) Caption(error)
                        PillButton(tr("Retry"), { reload() }, Modifier.padding(top = 8.dp), compact = true)
                    }
                    else -> Body()
                }
            }
        }

        @Composable
        private fun Body() {
            Caption(tr("How files are handled"), modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
            for (f in shownFields) {
                val sw = switches[f]
                val tx = texts[f]
                if (sw != null) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr(f.label), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Caption(tr(f.hint))
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = sw.value, onCheckedChange = { sw.value = it },
                            colors = SwitchDefaults.colors(checkedTrackColor = Jx.accent, checkedThumbColor = Jx.onAccent),
                        )
                    }
                } else if (tx != null) {
                    OutlinedTextField(
                        value = tx.value, onValueChange = { tx.value = it }, label = { Text(tr(f.label)) },
                        placeholder = { Text(f.hint, maxLines = 1) }, singleLine = true,
                        textStyle = TextStyle(fontSize = 14.sp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(tr("Save"), { save() }, Modifier.weight(1f), style = PillStyle.PRIMARY)
                PillButton(tr("Organize files"), { confirmOrganize() }, Modifier.weight(1f), style = PillStyle.OUTLINE)
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(tr("Import files…"), { showImportDialog() }, Modifier.weight(1f))
                PillButton(tr("Rescan folders"), { runAction(I18n.tr("Rescan started")) { arr.rescanAll() } }, Modifier.weight(1f),
                    style = PillStyle.OUTLINE)
            }
        }

        private fun save() {
            val mm = mmCfg ?: return
            val nm = namingCfg ?: return
            val mmBefore = mm.toString()
            val nmBefore = nm.toString()
            try {
                for ((f, v) in switches) (if (f.naming) nm else mm).put(f.key, v.value)
                for ((f, v) in texts) (if (f.naming) nm else mm).put(f.key, v.value.trim())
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
