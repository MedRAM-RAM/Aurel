package com.jellyarr.app

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jellyarr.app.ui.design.Caption
import com.jellyarr.app.ui.design.Jx
import com.jellyarr.app.ui.design.JxCard
import com.jellyarr.app.ui.design.JxDivider
import com.jellyarr.app.ui.design.PillButton
import com.jellyarr.app.ui.design.PillStyle
import com.jellyarr.app.ui.design.ltr
import com.jellyarr.app.ui.design.tr
import com.jellyarr.app.ui.page.Block
import com.jellyarr.app.services.AutoImport
import com.jellyarr.app.services.MediaNameParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Media tab card (under the sync buttons), always shown: CHECK looks for finished downloads that are not in the
 * library and imports them; files that could not be imported by themselves are listed, and each one can be moved
 * into what it was identified as, matched by hand (search TMDb / TVDB), or ignored.
 */
class ImportNoticeView(private val act: Activity) {

    private val bg = Executors.newSingleThreadExecutor()
    @Volatile private var busy = false

    private var items by mutableStateOf<List<AutoImport.Pending>>(emptyList())
    private var running by mutableStateOf("")
    private var isBusy by mutableStateOf(false)
    private var lastRun by mutableLongStateOf(0L)

    init {
        AutoImport.setListener { act.runOnUiThread { refresh() } }
    }

    /** The card for the Media tab. */
    val block: Block get() = Block.Custom { Card() }

    fun refresh() {
        if (act.isFinishing || act.isDestroyed) return
        items = AutoImport.pending(act)
        running = AutoImport.status()
        isBusy = busy
        lastRun = AutoImport.lastRun(act)
    }

    @Composable
    private fun Card() {
        val idle = running.isEmpty() && !isBusy
        val (stateText, stateColor) = when {
            running.isNotEmpty() -> tr(running) to Jx.accent
            items.isNotEmpty() ->
                (tr("Not moved to the library") + " (" + items.size + "). " + tr("Confirm what each one is to move it.")) to Jx.warn
            lastRun <= 0 -> tr("Finished downloads that Radarr / Sonarr leave in Downloads are found here. Tap CHECK.") to Jx.text2
            else -> (tr("Every finished download is in the library.") + " " + tr("Last check:") + " " +
                DateUtils.getRelativeTimeSpanString(lastRun, System.currentTimeMillis(), 60_000L)) to Jx.text2
        }
        JxCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Downloads to the library"), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f))
                PillButton(tr(if (idle) "Check" else "Checking…"), { checkNow() }, style = PillStyle.PRIMARY,
                    enabled = idle, compact = true)
            }
            Text(stateText, color = stateColor, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
            PillButton(tr("Organize files…"), { OrganizeScreen(act).show() }, Modifier.fillMaxWidth(), compact = true)
            items.take(MAX_SHOWN).forEachIndexed { i, p ->
                if (i > 0) JxDivider()
                ItemRow(p)
            }
            if (items.size > MAX_SHOWN) {
                Caption(tr("More files are waiting:") + " " + (items.size - MAX_SHOWN), modifier = Modifier.padding(top = 6.dp))
            }
        }
    }

    @Composable
    private fun ItemRow(p: AutoImport.Pending) {
        val svc = if ("sonarr" == p.service) "Sonarr" else "Radarr"
        val what = if (p.guessLabel.isEmpty()) tr("Not identified") else tr("Looks like:") + " " + p.guessLabel
        Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp)) {
            Text(ltr(p.name), color = Jx.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Caption("$svc · $what")
            if (p.reason.isNotEmpty()) Caption(tr(p.reason))
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (p.hasGuess()) PillButton(tr("Move"), { confirmMove(p) }, style = PillStyle.PRIMARY, compact = true)
                PillButton(tr("Choose…"), { chooseDialog(p) }, style = PillStyle.OUTLINE, compact = true)
                PillButton(tr("Ignore"), {
                    AutoImport.ignore(act, p.path)
                    refresh()
                }, style = PillStyle.OUTLINE, compact = true)
            }
        }
    }

    private fun confirmMove(p: AutoImport.Pending) {
        AlertDialog.Builder(act)
            .setTitle(I18n.tr("Move to the library"))
            .setMessage(p.name + "\n\n→ " + p.guessLabel)
            .setPositiveButton(I18n.tr("Move")) { _, _ -> runAction { AutoImport.confirm(act, p.path) } }
            .setNegativeButton(I18n.tr("Cancel"), null)
            .show()
    }

    /** Search by title (prefilled from the file name) and pick the right movie / series. */
    private fun chooseDialog(p: AutoImport.Pending) {
        val sonarr = "sonarr" == p.service
        val parsed = MediaNameParser.parse(p.name, parentName(p.path))
        val box = UiKit.column(act)
        val pad = UiKit.dp(act, 20f)
        box.setPadding(pad, UiKit.dp(act, 8f), pad, 0)
        val term = UiKit.input(act, I18n.tr(if (sonarr) "Series title" else "Movie title"))
        term.setText(parsed.title + if (!sonarr && parsed.year > 0) " ${parsed.year}" else "")
        box.addView(term, LinearLayout.LayoutParams(-1, -2))
        val season = UiKit.input(act, I18n.tr("Season"))
        val episode = UiKit.input(act, I18n.tr("Episode"))
        if (sonarr) {
            season.inputType = InputType.TYPE_CLASS_NUMBER
            episode.inputType = InputType.TYPE_CLASS_NUMBER
            if (parsed.season >= 0) season.setText(parsed.season.toString())
            if (parsed.episodeNum > 0) episode.setText(parsed.episodeNum.toString())
            val nums = UiKit.row(act)
            nums.addView(season, LinearLayout.LayoutParams(0, -2, 1.0f).also { it.marginEnd = UiKit.dp(act, 8f) })
            nums.addView(episode, LinearLayout.LayoutParams(0, -2, 1.0f))
            box.addView(nums, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = UiKit.dp(act, 8f) })
        }
        AlertDialog.Builder(act)
            .setTitle(I18n.tr("What is this file?"))
            .setView(box)
            .setPositiveButton(I18n.tr("Search")) { _, _ ->
                val t = term.text.toString().trim()
                val s = parseInt(season.text.toString(), -1)
                val e = parseInt(episode.text.toString(), -1)
                if (t.isEmpty()) return@setPositiveButton
                if (sonarr && (s < 0 || e <= 0)) {
                    toast(I18n.tr("Enter the season and episode numbers."))
                    return@setPositiveButton
                }
                search(p, t, s, e)
            }
            .setNegativeButton(I18n.tr("Cancel"), null)
            .show()
    }

    private fun search(p: AutoImport.Pending, term: String, season: Int, episode: Int) {
        toast(I18n.tr("Searching…"))
        try {
            bg.execute {
                var res: JSONArray? = null
                var err: String? = null
                try {
                    res = AutoImport.search(act, p.service, term)
                } catch (t: Throwable) {
                    err = t.message ?: t.javaClass.simpleName
                }
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    if (err != null) {
                        toast(err)
                        return@runOnUiThread
                    }
                    if (res == null || res.length() == 0) {
                        toast(I18n.tr("Nothing found"))
                        return@runOnUiThread
                    }
                    pickResult(p, res, season, episode)
                }
            }
        } catch (_: RejectedExecutionException) {
            // shutting down
        }
    }

    private fun pickResult(p: AutoImport.Pending, results: JSONArray, season: Int, episode: Int) {
        val n = minOf(results.length(), 15)
        val items = arrayOfNulls<JSONObject>(n)
        val labels = Array(n) { i ->
            val r = results.optJSONObject(i)
            items[i] = r
            if (r == null) "?"
            else {
                val y = r.optInt("year", 0)
                r.optString("title") + (if (y > 0) " ($y)" else "") + if (r.optInt("id", 0) > 0) "  · " + I18n.tr("in library") else ""
            }
        }
        AlertDialog.Builder(act)
            .setTitle(I18n.tr("Pick the right one"))
            .setItems(labels) { _, which ->
                val chosen = items[which] ?: return@setItems
                runAction { AutoImport.assign(act, p.path, chosen, season, episode) }
            }
            .setNegativeButton(I18n.tr("Cancel"), null)
            .show()
    }

    private fun checkNow() {
        busy = true
        refresh()
        try {
            bg.execute {
                try {
                    AutoImport.run(act)
                } finally {
                    busy = false
                }
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    refresh()
                    val n = AutoImport.pendingCount(act)
                    toast(if (n == 0) I18n.tr("Checked. Nothing is waiting.") else I18n.tr("Checked. Waiting for you:") + " " + n)
                }
            }
        } catch (_: RejectedExecutionException) {
            // shutting down
        }
    }

    /** Runs an import off the UI thread (it can take minutes: the file is copied); null means it is in the library. */
    private fun runAction(a: () -> String?) {
        busy = true
        toast(I18n.tr("Moving to the library…"))
        refresh()
        try {
            bg.execute {
                val err: String? = try {
                    a()
                } finally {
                    busy = false
                }
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    toast(if (err == null) I18n.tr("Moved to the library.") else I18n.tr(err))
                    refresh()
                }
            }
        } catch (_: RejectedExecutionException) {
            // shutting down
        }
    }

    private fun parentName(path: String): String? {
        val parent = File(path).parentFile ?: return null
        val n = parent.name
        // the download folder itself says nothing
        return if (n.equals("radarr", true) || n.equals("sonarr", true)) null else n
    }

    private fun parseInt(s: String, def: Int): Int = s.trim().toIntOrNull() ?: def

    private fun toast(s: String?) {
        if (s.isNullOrEmpty() || act.isFinishing || act.isDestroyed) return
        Toast.makeText(act, s, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val MAX_SHOWN = 5
    }
}
