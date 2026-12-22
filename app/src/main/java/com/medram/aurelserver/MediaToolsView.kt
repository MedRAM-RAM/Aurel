package com.medram.aurelserver

import android.app.Activity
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
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.EmptyCard
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.services.SonarrApi
import com.termux.R
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Media tab "File management": the file handling options of Radarr and Sonarr in one place.
 *
 *  - how imported files are named / renamed / hard-linked / cleaned up (Radarr and Sonarr media management
 *    and naming settings, edited through their own APIs),
 *  - Rename files: rename every existing file to the current naming format (Radarr / Sonarr's own rename),
 *  - Rescan: let them look at their folders again.
 *
 * Importing files is the Import section of the Media tab ([com.medram.aurelserver.ui.media.MediaTab]).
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
        if (panels.all { it.phase == Phase.HIDDEN }) {
            EmptyCard(tr("Nothing to set up yet"), tr("Once Movies or Series is installed, this is where you choose how its files are named."), R.drawable.ic_movie)
            return@Custom
        }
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
        fun fields(): List<Field>
        fun mediaManagement(): JSONObject
        fun saveMediaManagement(o: JSONObject)
        fun naming(): JSONObject
        fun saveNaming(o: JSONObject)
        fun organize(): Int
        fun rescanAll()
    }

    private inner class RadarrArr : Arr {
        override fun id() = "radarr"
        override fun fields() = listOf(
            Field(true, "renameMovies", "Rename movies on import", "Use the naming format below", true),
            Field(true, "replaceIllegalCharacters", "Replace illegal characters", "Needed for memory cards and USB drives", true),
            Field(false, "deleteEmptyFolders", "Delete empty folders", "After a movie is moved out", true),
            Field(false, "importExtraFiles", "Import extra files", "Subtitles and other files next to the movie", true),
            Field(true, "standardMovieFormat", "File name format", "{Movie Title} ({Release Year})", false),
            Field(true, "movieFolderFormat", "Folder name format", "{Movie Title} ({Release Year})", false),
        )
        override fun mediaManagement(): JSONObject = RadarrApi.get(act).mediaManagementConfig()
        override fun saveMediaManagement(o: JSONObject) = RadarrApi.get(act).saveMediaManagementConfig(o)
        override fun naming(): JSONObject = RadarrApi.get(act).namingConfig()
        override fun saveNaming(o: JSONObject) = RadarrApi.get(act).saveNamingConfig(o)
        override fun organize(): Int = RadarrApi.get(act).renameAllMovies()
        override fun rescanAll() { RadarrApi.get(act).simpleCommand("RescanMovie") }
    }

    private inner class SonarrArr : Arr {
        override fun id() = "sonarr"
        override fun fields() = listOf(
            Field(true, "renameEpisodes", "Rename episodes on import", "Use the naming format below", true),
            Field(true, "replaceIllegalCharacters", "Replace illegal characters", "Needed for memory cards and USB drives", true),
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
        override fun organize(): Int = SonarrApi.get(act).renameAllSeries()
        override fun rescanAll() { SonarrApi.get(act).simpleCommand("RescanSeries") }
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

        /** Starts the service and shows its settings once it runs. */
        private fun start() {
            phase = Phase.LOADING
            try { MediaServiceManager.getInstance(act).startService(arr.id()) } catch (_: Throwable) { }
            val my = ++gen
            fun look(left: Int) {
                if (act.isFinishing || act.isDestroyed || my != gen) return
                if (running() || left == 0) reload() else act.window.decorView.postDelayed({ look(left - 1) }, 2000)
            }
            look(45)
        }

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
                    Text(ServiceLooks.fullName(arr.id()), color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Caption(tr(if (running) "Running" else "Off"), if (running) Jx.ok else Jx.muted)
                }
                when (phase) {
                    Phase.STOPPED -> Column(Modifier.padding(top = 4.dp)) {
                        Caption(tr("Start it to choose how its files are named."))
                        PillButton(tr("Start"), { start() }, Modifier.padding(top = 12.dp), style = PillStyle.PRIMARY, compact = true)
                    }
                    Phase.LOADING -> Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Jx.accent)
                        Spacer(Modifier.width(10.dp))
                        Caption(tr("Loading settings…"))
                    }
                    Phase.FAILED -> Column(Modifier.padding(top = 8.dp)) {
                        Text(tr("Could not load settings"), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        if (error.isNotEmpty()) Caption(tr(error.lineSequence().first()))
                        PillButton(tr("Retry"), { reload() }, Modifier.padding(top = 8.dp), compact = true)
                    }
                    else -> Body()
                }
            }
        }

        @Composable
        private fun Body() {
            Caption(tr("How new files are named and tidied"), modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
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
                PillButton(tr("Rename files"), { confirmOrganize() }, Modifier.weight(1f), style = PillStyle.OUTLINE)
            }
            PillButton(tr("Rescan folders"), { runAction(I18n.tr("Rescan started")) { arr.rescanAll() } },
                Modifier.fillMaxWidth().padding(top = 8.dp), style = PillStyle.OUTLINE)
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
            com.medram.aurelserver.ui.ThemedAlert(act)
                .setTitle(I18n.tr("Rename files"))
                .setMessage(I18n.tr("Rename every existing file and folder to the current naming format? Files stay where they are; only their names change."))
                .setPositiveButton(I18n.tr("Rename")) { _, _ ->
                    runAction(null) {
                        val n = arr.organize()
                        act.runOnUiThread { toast(if (n == 0) I18n.tr("No files to rename") else F.tf("Renaming the files of {0} titles.", n)) }
                    }
                }
                .setNegativeButton(I18n.tr("Cancel"), null)
                .show()
        }

        // ---- manual import (Move / Copy)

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
                        if (err != null) toast(I18n.tr(err.lineSequence().first())) else if (okMessage != null) toast(okMessage)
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
